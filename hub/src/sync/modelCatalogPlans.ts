import {
    CLAUDE_LAUNCH_BLANK_ENV_KEYS,
    DSH_OWN_ROUTE,
    catalogKeyEnvName,
    catalogRouteName,
    claudeCatalogValue,
    claudeModelString,
    dshModelValue,
    normalizeClaude1mSuffix,
    parseClaudeCatalogValue,
    parseDshModelValue,
    sourceIdOfCatalogRoute,
    stripClaude1mSuffix,
    type ModelCatalog,
    type ModelCatalogAgent,
    type ModelCatalogModel,
    type ModelCatalogSource,
    type ProbeModelSourceResult,
    type SessionLaunchPlan,
} from '@hapi/protocol/modelCatalog'
import type { ClaudeModelSummary, DshModelSummary } from '@hapi/protocol/apiTypes'
import type { DshModelEntry } from '@hapi/protocol/agentModelConfig'

/**
 * Pure decisions about the model catalog: which gateways a machine can use,
 * what a session on it is started with, and what its pickers list. Nothing
 * here reads or writes; the hub's caches and stores are passed in. Keys are
 * copied into launch plans and nowhere else.
 */

export type CatalogAgent = ModelCatalogAgent

/** What the last probe from one machine said about one gateway, per agent. */
export interface GatewayProbe {
    claude: ProbeModelSourceResult
    dsh: ProbeModelSourceResult
    checkedAt: number
}

export type ReachabilityLookup = (machineId: string, sourceId: string) => GatewayProbe | undefined

export interface GatewayAccess {
    available: boolean
    /** Why not, in the probe's words (`http-401`, `network`, `no-key`, …); absent when available. */
    reasonCode?: string
}

const CLAUDE_ALIASES: ReadonlySet<string> = new Set(['default', 'auto', 'opus', 'sonnet', 'haiku', 'fable', 'opusplan'])
const ALIAS_SEAT_KEYS: ReadonlyArray<[string, string]> = [
    ['opus', 'ANTHROPIC_DEFAULT_OPUS_MODEL'],
    ['sonnet', 'ANTHROPIC_DEFAULT_SONNET_MODEL'],
    ['haiku', 'ANTHROPIC_DEFAULT_HAIKU_MODEL'],
    ['fable', 'ANTHROPIC_DEFAULT_FABLE_MODEL'],
]

/** True when the hub answers for this machine's agent from the catalog: it was read, and what it uses is something the catalog can hand out. */
export function isActiveFor(catalog: ModelCatalog | null, machineId: string, agent: CatalogAgent): boolean {
    const machine = catalog?.machines[machineId]
    const status = machine?.[agent]?.status
    return status === 'managed' || status === 'unconfigured'
}

function ownSourceId(catalog: ModelCatalog, machineId: string, agent: CatalogAgent): string | undefined {
    const machineAgent = catalog.machines[machineId]?.[agent]
    return machineAgent?.status === 'managed' ? machineAgent.ownSourceId : undefined
}

/**
 * Whether a machine can use a gateway for an agent. The machine's own
 * gateway always works (it is what the machine already runs on); anything
 * else is what the last probe from this machine found. Not probed yet
 * counts as available: the answer comes within seconds of connecting.
 */
export function accessTo(
    catalog: ModelCatalog,
    machineId: string,
    sourceId: string,
    agent: CatalogAgent,
    reachability: ReachabilityLookup
): GatewayAccess {
    const source = catalog.sources.find((candidate) => candidate.id === sourceId)
    if (!source || !source[agent]) return { available: false, reasonCode: 'no-key' }
    if (ownSourceId(catalog, machineId, agent) === sourceId) return { available: true }
    const probe = reachability(machineId, sourceId)?.[agent]
    if (!probe || probe.state === 'reachable' || probe.state === 'skipped') return { available: true }
    return { available: false, reasonCode: probe.reasonCode }
}

/** The gateways that hold a key for the agent, the machine's own one first. */
export function orderedSources(catalog: ModelCatalog, machineId: string, agent: CatalogAgent): ModelCatalogSource[] {
    const own = ownSourceId(catalog, machineId, agent)
    return catalog.sources
        .filter((source) => Boolean(source[agent]))
        .sort((a, b) => (a.id === own ? -1 : 0) - (b.id === own ? -1 : 0))
}

function modelsOf(catalog: ModelCatalog, sourceId: string, agent: CatalogAgent): ModelCatalogModel[] {
    return catalog.models.filter((model) => model.sourceId === sourceId && model.agents.includes(agent))
}

function rowForClaudeModel(catalog: ModelCatalog, source: ModelCatalogSource, claudeModel: string): ModelCatalogModel | undefined {
    const bare = stripClaude1mSuffix(claudeModel)
    return modelsOf(catalog, source.id, 'claude').find((model) => claudeModelString(source, model) === claudeModel)
        ?? modelsOf(catalog, source.id, 'claude').find((model) => model.model === bare || model.claudeModel === bare)
}

function shownName(claudeModel: string): string {
    return stripClaude1mSuffix(claudeModel)
}

/** The row a gateway starts a session on: the one already picked when it exists, else the first shown, else the first. */
function defaultRow(catalog: ModelCatalog, source: ModelCatalogSource, agent: CatalogAgent, prefer?: string | null): ModelCatalogModel | undefined {
    const rows = modelsOf(catalog, source.id, agent)
    if (prefer) {
        const bare = stripClaude1mSuffix(prefer)
        const preferred = agent === 'claude'
            ? rows.find((model) => claudeModelString(source, model) === prefer)
            : rows.find((model) => model.model === prefer)
        if (preferred) return preferred
        const byName = rows.find((model) => model.model === bare)
        if (byName) return byName
    }
    return rows.find((model) => model.shownInPicker) ?? rows[0]
}

function defaultSource(catalog: ModelCatalog, machineId: string, agent: CatalogAgent, reachability: ReachabilityLookup): ModelCatalogSource | undefined {
    return orderedSources(catalog, machineId, agent)
        .find((source) => accessTo(catalog, machineId, source.id, agent, reachability).available)
}

// ---------------------------------------------------------------------------
// Launch plans
// ---------------------------------------------------------------------------

export interface CatalogPlanInput {
    catalog: ModelCatalog
    machineId: string
    agent: CatalogAgent
    /** The session's model as stored: a catalog value (`src_…:model`, or dsh's `["route","model"]`), an alias, or a bare model id. */
    model?: string | null
    /** The gateway the session last ran on. */
    modelSourceId?: string | null
    reachability: ReachabilityLookup
    /**
     * `switch` when the owner picked the model just now: a model this machine
     * cannot use is then refused. `spawn` (the default) when a session is being
     * started on the model it already has: that model is replaced by one that
     * can be used, and the plan says so.
     */
    purpose?: 'spawn' | 'switch'
}

export interface CatalogPlan {
    launch?: SessionLaunchPlan
    /** The model string the runner gets (native to the agent). Undefined = keep what the caller has. */
    model?: string | null
    /** The gateway the session will run on; null when it is not one of the catalog's. */
    sourceId: string | null
    /** The asked-for model cannot be used on this machine (the pick was explicit). */
    unavailable?: { model: string; reasonCode: string }
    /** The asked-for model could not be used and another was chosen instead (no explicit pick to refuse). */
    fallback?: { from: string; to: string }
    /** The model is on the gateway the machine itself uses for this agent, so an agent process started before the catalog can run it as it is. */
    ownGateway: boolean
}

interface ClaudeTarget {
    source: ModelCatalogSource
    row: ModelCatalogModel | null
    claudeModel: string
}

function claudeTarget(source: ModelCatalogSource, row: ModelCatalogModel | null, claudeModel: string): ClaudeTarget {
    return { source, row, claudeModel }
}

function resolveClaudeTarget(
    catalog: ModelCatalog,
    machineId: string,
    model: string | null | undefined,
    modelSourceId: string | null | undefined,
    reachability: ReachabilityLookup
): { target: ClaudeTarget | null; unavailable?: { model: string; reasonCode: string }; fallback?: string } {
    const machine = catalog.machines[machineId]
    const ownId = ownSourceId(catalog, machineId, 'claude')
    const usable = (sourceId: string | undefined): ModelCatalogSource | undefined => {
        const source = catalog.sources.find((candidate) => candidate.id === sourceId)
        return source && accessTo(catalog, machineId, source.id, 'claude', reachability).available ? source : undefined
    }
    const gatewayDefault = (source: ModelCatalogSource): ClaudeTarget => {
        if (source.id === ownId && machine?.claude) {
            const seat = machine.claude.seats.ANTHROPIC_MODEL
            const row = (seat && !CLAUDE_ALIASES.has(seat) ? rowForClaudeModel(catalog, source, seat) : undefined) ?? defaultRow(catalog, source, 'claude')
            return claudeTarget(source, row ?? null, row ? claudeModelString(source, row) : (seat && !CLAUDE_ALIASES.has(seat) ? seat : ''))
        }
        const row = defaultRow(catalog, source, 'claude')
        return claudeTarget(source, row ?? null, row ? claudeModelString(source, row) : '')
    }

    let askedSourceId: string | undefined
    let askedModel: string | undefined
    let askedAlias: string | undefined
    if (typeof model === 'string' && model.trim().length > 0) {
        const parsed = parseClaudeCatalogValue(model)
        if (parsed) {
            askedSourceId = parsed.sourceId
            askedModel = parsed.model
        } else if (CLAUDE_ALIASES.has(model)) {
            askedAlias = model
        } else {
            askedModel = model
        }
    }

    // An explicit pick names the gateway: refuse it when this machine cannot use that gateway.
    if (askedSourceId) {
        const source = usable(askedSourceId)
        if (!source) {
            const access = accessTo(catalog, machineId, askedSourceId, 'claude', reachability)
            return {
                target: null,
                unavailable: { model: askedModel ?? '', reasonCode: access.available ? 'no-key' : (access.reasonCode ?? 'unreachable') },
            }
        }
        const row = askedModel ? rowForClaudeModel(catalog, source, askedModel) : undefined
        const claudeModel = row ? claudeModelString(source, row) : (askedModel ?? '')
        if (!claudeModel) return { target: gatewayDefault(source) }
        return { target: claudeTarget(source, row ?? null, claudeModel) }
    }

    const lastSource = usable(modelSourceId ?? undefined)

    // A bare model id: the gateway that has it, the session's own first.
    if (askedModel) {
        const preferred = lastSource?.id ?? ownId
        const ordered = orderedSources(catalog, machineId, 'claude').sort((a, b) => (a.id === preferred ? -1 : 0) - (b.id === preferred ? -1 : 0))
        for (const source of ordered) {
            if (!accessTo(catalog, machineId, source.id, 'claude', reachability).available) continue
            const row = rowForClaudeModel(catalog, source, askedModel)
            if (row) return { target: claudeTarget(source, row, claudeModelString(source, row)) }
        }
        // Known to Claude Code on this machine but not in the catalog: hand it over as it is.
        const own = usable(ownId)
        if (own) return { target: claudeTarget(own, null, askedModel) }
        const source = defaultSource(catalog, machineId, 'claude', reachability)
        if (!source) return { target: null }
        const target = gatewayDefault(source)
        return { target, fallback: target.claudeModel }
    }

    // "Default", an alias, or nothing said: the session's gateway, else the machine's own.
    const source = lastSource ?? defaultSource(catalog, machineId, 'claude', reachability)
    if (!source) return { target: null }
    if (askedAlias && askedAlias !== 'default' && askedAlias !== 'auto' && source.id === ownId && machine?.claude) {
        const seatKey = ALIAS_SEAT_KEYS.find(([alias]) => alias === askedAlias)?.[1]
        const seat = seatKey ? machine.claude.seats[seatKey] : undefined
        const row = seat ? rowForClaudeModel(catalog, source, seat) : undefined
        if (row) return { target: claudeTarget(source, row, claudeModelString(source, row)) }
        if (seat && !CLAUDE_ALIASES.has(seat)) return { target: claudeTarget(source, null, seat) }
    }
    const target = gatewayDefault(source)
    if (askedAlias && target.claudeModel) return { target, fallback: target.claudeModel }
    return { target }
}

/**
 * The environment Claude Code is started with: the gateway and its key, the
 * model, and every seat Claude Code names (Opus, Sonnet, Haiku, Fable) on
 * that model — the small-work seat on the gateway's fast model when one is
 * set. Claude Code offers no other way to name a model.
 */
export function claudeLaunchEnv(source: ModelCatalogSource, claudeModel: string): Record<string, string> {
    const key = source.claude
    if (!key) return {}
    const normalizedModel = normalizeClaude1mSuffix(claudeModel)
    const withSuffix = (gatewayModel: string): string => (key.context1m ? `${gatewayModel}[1m]` : gatewayModel)
    const fast = key.fastModel ? withSuffix(stripClaude1mSuffix(key.fastModel)) : normalizedModel
    const oppositeAuthEnv = key.authEnvName === 'ANTHROPIC_AUTH_TOKEN' ? 'ANTHROPIC_API_KEY' : 'ANTHROPIC_AUTH_TOKEN'
    const env: Record<string, string> = {
        ANTHROPIC_BASE_URL: source.baseUrl,
        [key.authEnvName]: key.apiKey,
        // Blank the opposite auth var and cloud protocol selectors so keys in ~/.claude/settings.json cannot leak across gateways.
        [oppositeAuthEnv]: '',
        ANTHROPIC_MODEL: normalizedModel,
        CLAUDE_CODE_SUBAGENT_MODEL: normalizedModel,
    }
    for (const blankKey of CLAUDE_LAUNCH_BLANK_ENV_KEYS) {
        env[blankKey] = ''
    }
    for (const [family, model] of [['OPUS', normalizedModel], ['SONNET', normalizedModel], ['FABLE', normalizedModel], ['HAIKU', fast]] as const) {
        if (!model) continue
        env[`ANTHROPIC_DEFAULT_${family}_MODEL`] = model
        env[`ANTHROPIC_DEFAULT_${family}_MODEL_NAME`] = shownName(model)
    }
    return env
}

function dshRouteEntries(catalog: ModelCatalog, source: ModelCatalogSource): DshModelEntry[] {
    return modelsOf(catalog, source.id, 'dsh').map((model) => ({ id: model.model, ...(model.name ? { name: model.name } : {}) }))
}

type CatalogDshLaunch = NonNullable<SessionLaunchPlan['dsh']>

/**
 * What the machine's own dsh route lists: every model the catalog holds for
 * its gateway, each with what the machine's own configuration says about it.
 */
function dshOwnRoute(catalog: ModelCatalog, machineId: string): CatalogDshLaunch['own'] {
    const ownId = ownSourceId(catalog, machineId, 'dsh')
    const machine = catalog.machines[machineId]?.dsh
    if (!ownId || !machine?.ownLlmConfig) return undefined
    const own = new Map((machine.ownModels ?? []).map((entry) => [entry.id, entry]))
    return {
        config: machine.ownLlmConfig,
        models: modelsOf(catalog, ownId, 'dsh').map((model) => own.get(model.model) ?? { id: model.model, ...(model.name ? { name: model.name } : {}) }),
    }
}

function dshDefaultRowForUnconfiguredMachine(
    catalog: ModelCatalog,
    machineId: string,
    reachability: ReachabilityLookup
): { source: ModelCatalogSource; row: ModelCatalogModel } | undefined {
    for (const source of orderedSources(catalog, machineId, 'dsh')) {
        if (!accessTo(catalog, machineId, source.id, 'dsh', reachability).available) continue
        const row = defaultRow(catalog, source, 'dsh')
        if (row) return { source, row }
    }
    return undefined
}

/**
 * What a session on this machine starts with, and the model string the
 * runner gets for it. No launch plan means: nothing changes for this session.
 */
export function buildSessionLaunchPlan(input: CatalogPlanInput): CatalogPlan {
    const { catalog, machineId, agent, reachability } = input
    if (!isActiveFor(catalog, machineId, agent)) {
        return { sourceId: null, ownGateway: false }
    }

    if (agent === 'claude') {
        const resolved = resolveClaudeTarget(catalog, machineId, input.model, input.modelSourceId, reachability)
        if (resolved.unavailable) {
            return { sourceId: null, ownGateway: false, unavailable: resolved.unavailable }
        }
        const target = resolved.target
        if (!target) return { sourceId: null, ownGateway: false }
        const env = claudeLaunchEnv(target.source, target.claudeModel)
        if (Object.keys(env).length === 0 || !target.claudeModel) return { sourceId: target.source.id, ownGateway: target.source.id === ownSourceId(catalog, machineId, 'claude'), model: input.model === null ? null : undefined }
        const plan: CatalogPlan = {
            sourceId: target.source.id,
            ownGateway: target.source.id === ownSourceId(catalog, machineId, 'claude'),
            model: target.claudeModel,
            launch: { catalogRevision: catalog.revision, claude: { sourceId: target.source.id, env } },
        }
        if (resolved.fallback) plan.fallback = { from: input.model ?? '', to: target.claudeModel }
        // "Default" stays default: Claude Code takes the model from the environment block.
        if (input.model === null || input.model === undefined || input.model === '' || input.model === 'default' || input.model === 'auto') plan.model = input.model
        return plan
    }

    // dsh: every other usable gateway becomes a route of the same process, so
    // switching to its models needs no restart. The machine's own gateway stays
    // on dsh's fixed route, with the machine's own configuration.
    const ownId = ownSourceId(catalog, machineId, 'dsh')
    const own = dshOwnRoute(catalog, machineId)
    const routes: CatalogDshLaunch['routes'] = []
    for (const source of catalog.sources) {
        if (source.id === ownId || !source.dsh) continue
        if (!accessTo(catalog, machineId, source.id, 'dsh', reachability).available) continue
        routes.push({
            route: catalogRouteName(source.id),
            displayName: source.name,
            baseUrl: source.baseUrl,
            apiKeyEnv: catalogKeyEnvName(source.id),
            apiKey: source.dsh.apiKey,
            models: dshRouteEntries(catalog, source),
        })
    }
    const dshLaunch: CatalogDshLaunch | undefined = own || routes.length > 0
        ? { ...(own ? { own } : {}), routes }
        : undefined
    const plan: CatalogPlan = {
        sourceId: null,
        ownGateway: false,
        ...(dshLaunch ? { launch: { catalogRevision: catalog.revision, dsh: dshLaunch } } : {}),
    }

    const parsed = typeof input.model === 'string' ? parseDshModelValue(input.model) : null
    if (parsed && sourceIdOfCatalogRoute(parsed.route)) {
        const sourceId = sourceIdOfCatalogRoute(parsed.route) as string
        if (routes.some((route) => route.route === parsed.route)) {
            plan.sourceId = sourceId
        } else if (input.purpose === 'switch') {
            // Picked just now, and the gateway is not mounted on this machine: refuse the pick, never run something else.
            const access = accessTo(catalog, machineId, sourceId, 'dsh', reachability)
            return { sourceId: null, ownGateway: false, unavailable: { model: parsed.modelId, reasonCode: access.available ? 'not-mounted' : (access.reasonCode ?? 'unreachable') } }
        } else {
            // The gateway is not mounted on this machine (or not any more): back to a default.
            if (ownId) {
                plan.sourceId = ownId
                plan.model = null
            } else {
                const fallback = dshDefaultRowForUnconfiguredMachine(catalog, machineId, reachability)
                plan.model = fallback ? dshModelValue(catalogRouteName(fallback.source.id), fallback.row.model) : undefined
                plan.sourceId = fallback?.source.id ?? null
            }
            plan.fallback = { from: input.model ?? '', to: plan.model ?? '' }
            plan.ownGateway = Boolean(ownId)
        }
        return plan
    }
    if (parsed && parsed.route === DSH_OWN_ROUTE) {
        plan.sourceId = ownId ?? null
        plan.ownGateway = Boolean(ownId)
        // On a machine with no dsh of its own the fixed route has no key: the
        // same model on a catalog gateway is used instead.
        if (!ownId) {
            for (const route of routes) {
                if (route.models.some((model) => model.id === parsed.modelId)) {
                    plan.model = dshModelValue(route.route, parsed.modelId)
                    plan.sourceId = sourceIdOfCatalogRoute(route.route) ?? null
                    plan.fallback = { from: input.model ?? '', to: plan.model }
                    break
                }
            }
        }
        return plan
    }
    // No model yet on a machine that has no dsh setup of its own: start on a gateway of the catalog.
    if (!parsed && !ownId) {
        const fallback = dshDefaultRowForUnconfiguredMachine(catalog, machineId, reachability)
        if (fallback) {
            plan.model = dshModelValue(catalogRouteName(fallback.source.id), fallback.row.model)
            plan.sourceId = fallback.source.id
        }
    }
    if (ownId && !parsed) plan.sourceId = ownId
    if (ownId && !parsed) plan.ownGateway = true
    return plan
}

// ---------------------------------------------------------------------------
// Picker rows
// ---------------------------------------------------------------------------

export interface CurrentModel {
    model?: string | null
    modelSourceId?: string | null
}

function reasonWords(access: GatewayAccess): string | undefined {
    return access.available ? undefined : (access.reasonCode ?? 'unreachable')
}

function withAccess(access: GatewayAccess): Pick<ClaudeModelSummary, 'available' | 'unavailableReason'> {
    return access.available ? { available: true } : { available: false, unavailableReason: reasonWords(access) }
}

/** Claude Code's picker on one machine: "Default", then the ticked models of each gateway it can use, its own gateway first. */
export function claudePickerRows(
    catalog: ModelCatalog,
    machineId: string,
    reachability: ReachabilityLookup,
    current?: CurrentModel
): ClaudeModelSummary[] {
    const currentTarget = resolveClaudeTarget(catalog, machineId, current?.model, current?.modelSourceId, reachability).target
    // A session is on a named model only when one was picked by name; "Default" and the aliases are the machine's own choice.
    const explicit = typeof current?.model === 'string' && current.model.trim() !== '' && !CLAUDE_ALIASES.has(current.model)
    const isCurrent = (sourceId: string, claudeModel: string): boolean =>
        explicit && currentTarget !== null && currentTarget !== undefined && currentTarget.source.id === sourceId && currentTarget.claudeModel === claudeModel

    // "Default" is the model the machine's own gateway starts on.
    const ownId = ownSourceId(catalog, machineId, 'claude')
    const machineDefault = catalog.sources.some((source) => source.id === ownId)
        ? resolveClaudeTarget(catalog, machineId, 'default', undefined, reachability).target
        : null
    const defaultRow: ClaudeModelSummary = { value: 'default' }
    if (machineDefault?.claudeModel) {
        defaultRow.displayName = shownName(machineDefault.claudeModel)
        defaultRow.isCurrent = !explicit && currentTarget !== null && currentTarget !== undefined
            && currentTarget.source.id === machineDefault.source.id && currentTarget.claudeModel === machineDefault.claudeModel
    }
    const rows: ClaudeModelSummary[] = [defaultRow]

    for (const source of orderedSources(catalog, machineId, 'claude')) {
        const access = accessTo(catalog, machineId, source.id, 'claude', reachability)
        const rowOf = (model: ModelCatalogModel): ClaudeModelSummary => {
            const claudeModel = claudeModelString(source, model)
            return {
                value: claudeCatalogValue(source.id, claudeModel),
                displayName: model.name ?? shownName(claudeModel),
                sourceId: source.id,
                sourceName: source.name,
                ...withAccess(access),
                ...(isCurrent(source.id, claudeModel) ? { isCurrent: true } : {}),
            }
        }
        let currentListed = false
        for (const model of modelsOf(catalog, source.id, 'claude')) {
            if (!model.shownInPicker) continue
            const row = rowOf(model)
            if (row.isCurrent) currentListed = true
            rows.push(row)
        }
        // The model the session is on stays listed even after it was unticked.
        if (explicit && !currentListed && currentTarget?.row && currentTarget.source.id === source.id) {
            rows.push(rowOf(currentTarget.row))
        }
    }
    return rows
}

/** dsh's picker on one machine: the ticked models of each gateway it can use, its own gateway first. */
export function dshPickerRows(
    catalog: ModelCatalog,
    machineId: string,
    reachability: ReachabilityLookup,
    current?: CurrentModel
): DshModelSummary[] {
    const rows: DshModelSummary[] = []
    const parsed = typeof current?.model === 'string' ? parseDshModelValue(current.model) : null
    const plan = buildSessionLaunchPlan({
        catalog,
        machineId,
        agent: 'dsh',
        model: current?.model ?? null,
        modelSourceId: current?.modelSourceId ?? null,
        reachability,
    })
    const currentSourceId = plan.sourceId
    const currentModelId = parsed?.modelId
    const ownId = ownSourceId(catalog, machineId, 'dsh')

    for (const source of orderedSources(catalog, machineId, 'dsh')) {
        const route = source.id === ownId ? DSH_OWN_ROUTE : catalogRouteName(source.id)
        const access = accessTo(catalog, machineId, source.id, 'dsh', reachability)
        const rowOf = (modelId: string, name: string): DshModelSummary => ({
            modelId: dshModelValue(route, modelId),
            name,
            sourceId: source.id,
            sourceName: source.name,
            ...withAccess(access),
            ...(source.id === currentSourceId && modelId === currentModelId ? { isCurrent: true } : {}),
        })
        let currentListed = false
        for (const model of modelsOf(catalog, source.id, 'dsh')) {
            if (!model.shownInPicker) continue
            const row = rowOf(model.model, model.name ?? model.model)
            if (row.isCurrent) currentListed = true
            rows.push(row)
        }
        if (!currentListed && source.id === currentSourceId && currentModelId) {
            rows.push(rowOf(currentModelId, currentModelId))
        }
    }
    return rows
}
