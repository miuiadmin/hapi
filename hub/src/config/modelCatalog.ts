import { randomBytes } from 'node:crypto'
import {
    ModelCatalogSchema,
    stripClaude1mSuffix,
    type CollectModelSetupResponse,
    type ModelCatalog,
    type ModelCatalogAgent,
    type ModelCatalogMachine,
    type ModelCatalogModel,
    type ModelCatalogSource,
} from '@hapi/protocol/modelCatalog'
import { getSettingsFile, readSettingsOrThrowCached, updateSettings, type Settings } from './settings'

/**
 * The model catalog on disk: `modelCatalog` in the hub's settings file. It
 * holds the gateways with a key per agent, so it lives where the hub's other
 * secrets do (the settings file is written 0600 under a lock). Nothing here
 * logs; callers pass ids around, never keys.
 */

export function newSourceId(): string {
    return `src_${randomBytes(4).toString('hex')}`
}

export function newCatalogModelId(): string {
    return `m_${randomBytes(4).toString('hex')}`
}

export function readModelCatalogFromSettings(settings: Settings): ModelCatalog | null {
    if (settings.modelCatalog === undefined) return null
    const parsed = ModelCatalogSchema.safeParse(settings.modelCatalog)
    return parsed.success ? parsed.data : null
}

/** Cached read for hot paths (every spawn and every model list). The cache is refreshed on write. */
export async function readModelCatalog(dataDir: string): Promise<ModelCatalog | null> {
    const settings = await readSettingsOrThrowCached(getSettingsFile(dataDir))
    return readModelCatalogFromSettings(settings)
}

/** Whether the owner switched the catalog off. */
export async function readModelCatalogDisabled(dataDir: string): Promise<boolean> {
    const settings = await readSettingsOrThrowCached(getSettingsFile(dataDir))
    return settings.modelCatalogDisabled === true
}

/**
 * Switch the catalog off for good: the catalog is removed and the fact is
 * remembered, so a runner that registers later does not bring it back.
 */
export async function disableModelCatalog(dataDir: string): Promise<void> {
    await updateSettings<null>(getSettingsFile(dataDir), (current) => {
        if (current.modelCatalog === undefined && current.modelCatalogDisabled === true) {
            return { settings: current, result: null, write: false }
        }
        const settings: Settings = { ...current, modelCatalogDisabled: true }
        delete settings.modelCatalog
        return { settings, result: null, write: true }
    })
}

function stableStringify(value: unknown): string {
    return JSON.stringify(value, (_key, inner) => {
        if (inner && typeof inner === 'object' && !Array.isArray(inner)) {
            const record = inner as Record<string, unknown>
            return Object.fromEntries(Object.keys(record).sort().map((key) => [key, record[key]]))
        }
        return inner
    })
}

/** A catalog without the stamps nobody switches on: the revision, and when a machine was last read. */
function body(catalog: ModelCatalog | null): unknown {
    if (!catalog) return null
    return {
        sources: catalog.sources,
        models: catalog.models,
        machines: Object.fromEntries(Object.entries(catalog.machines).map(([machineId, machine]) => [machineId, { ...machine, collectedAt: 0 }])),
    }
}

/** Same gateways, models and per-machine records: the pickers and the launch plans would not differ. */
function sameBody(a: ModelCatalog | null, b: ModelCatalog | null): boolean {
    return stableStringify(body(a)) === stableStringify(body(b))
}

export interface ModelCatalogMutation<T> {
    catalog: ModelCatalog | null
    result: T
    /** The owner asked for this read on the page: it switches a switched-off catalog back on. */
    switchedOnByOwner?: boolean
}

/**
 * Read, change and write the catalog under the settings lock. `mutate` gets
 * the stored catalog (`null` before the first machine was read) and returns
 * the next one, or `null` to leave it as it is. The revision moves only when
 * the content changed, so a re-read that finds everything as before does not
 * make every picker refetch.
 */
export async function updateModelCatalog<T>(
    dataDir: string,
    mutate: (current: ModelCatalog | null) => ModelCatalogMutation<T> | null,
    now: () => number = Date.now
): Promise<{ catalog: ModelCatalog | null; result: T | null; changed: boolean }> {
    type Outcome = { catalog: ModelCatalog | null; result: T | null; changed: boolean }
    return await updateSettings<Outcome>(getSettingsFile(dataDir), (currentSettings) => {
        const current = readModelCatalogFromSettings(currentSettings)
        const mutation = mutate(current)
        // Switched off by the owner: nothing but the owner's own read (from the page) may bring the catalog back.
        if (mutation && currentSettings.modelCatalogDisabled === true && mutation.switchedOnByOwner !== true) {
            return { settings: currentSettings, result: { catalog: current, result: mutation.result, changed: false }, write: false }
        }
        if (!mutation) {
            return { settings: currentSettings, result: { catalog: current, result: null, changed: false }, write: false }
        }
        const same = sameBody(current, mutation.catalog)
        const settings: Settings = { ...currentSettings }
        const switchedOn = mutation.switchedOnByOwner === true && currentSettings.modelCatalogDisabled === true
        if (switchedOn) delete settings.modelCatalogDisabled
        if (mutation.catalog) {
            settings.modelCatalog = same
                ? { ...mutation.catalog, revision: current!.revision, updatedAt: current!.updatedAt }
                : { ...mutation.catalog, revision: (current?.revision ?? 0) + 1, updatedAt: now() }
        } else {
            delete settings.modelCatalog
        }
        const next = settings.modelCatalog ?? null
        // Reading a machine again and finding everything as before only moves its "read at" stamp: written, revision kept.
        const needsWrite = switchedOn || !same || stableStringify(current) !== stableStringify(next)
        return { settings, result: { catalog: next, result: mutation.result, changed: !same }, write: needsWrite }
    })
}

// ---------------------------------------------------------------------------
// Reading a machine into the catalog
// ---------------------------------------------------------------------------

/** Gateways everyone knows, named the way people do. Anything else keeps its host name. */
const KNOWN_GATEWAY_NAMES: ReadonlyArray<[RegExp, string]> = [
    [/^api\.deepseek\.com$/i, 'DeepSeek'],
    [/^api\.anthropic\.com$/i, 'Anthropic'],
    [/^api\.openai\.com$/i, 'OpenAI'],
    [/^generativelanguage\.googleapis\.com$/i, 'Gemini'],
    [/^open\.bigmodel\.cn$/i, '智谱'],
    [/^dashscope\.aliyuncs\.com$/i, '通义'],
]

export function normalizeGatewayUrl(baseUrl: string): string {
    return baseUrl.trim().replace(/\/+$/, '')
}

/** A name for a gateway nobody has named yet: "<machine>'s gateway" while that is unambiguous, then its host name. */
function nameForNewGateway(catalog: ModelCatalog, baseUrl: string, machineName: string): string {
    const hostname = (() => {
        try {
            return new URL(baseUrl).hostname.replace(/^www\./, '')
        } catch {
            return baseUrl
        }
    })()
    const known = KNOWN_GATEWAY_NAMES.find(([pattern]) => pattern.test(hostname))?.[1]
    if (known && !catalog.sources.some((source) => source.name === known)) return known
    const byMachine = `${machineName}的网关`
    if (machineName && !catalog.sources.some((source) => source.name === byMachine)) return byMachine
    return hostname
}

export interface UpsertSourceOptions {
    machineName: string
    authEnvName?: 'ANTHROPIC_AUTH_TOKEN' | 'ANTHROPIC_API_KEY'
    context1m?: boolean
    /** The model Claude Code's small background work runs on, as the machine has it. */
    fastModel?: string
}

/**
 * The catalog source for a gateway address, created when this is the first
 * machine seen on it. A key is filled in when the source has none for the
 * agent; a key the owner replaced on the hub (`keyEdited`) is left alone,
 * while one that was merely read from a machine follows the machine.
 */
export function upsertSource(
    catalog: ModelCatalog,
    baseUrl: string,
    agent: ModelCatalogAgent,
    apiKey: string,
    options: UpsertSourceOptions
): ModelCatalogSource {
    const normalized = normalizeGatewayUrl(baseUrl)
    let source = catalog.sources.find((candidate) => normalizeGatewayUrl(candidate.baseUrl) === normalized)
    if (!source) {
        source = {
            id: newSourceId(),
            name: nameForNewGateway(catalog, normalized, options.machineName),
            baseUrl: normalized,
            discoveredAt: null,
        }
        catalog.sources.push(source)
    }
    const existing = source[agent]
    if (!existing) {
        if (agent === 'claude') {
            source.claude = {
                apiKey,
                keyEdited: false,
                authEnvName: options.authEnvName ?? 'ANTHROPIC_AUTH_TOKEN',
                context1m: options.context1m === true,
                ...(options.fastModel ? { fastModel: options.fastModel } : {}),
            }
        } else {
            source.dsh = { apiKey, keyEdited: false }
        }
    } else if (!existing.keyEdited && existing.apiKey !== apiKey) {
        if (agent === 'claude' && source.claude) source.claude = { ...source.claude, apiKey }
        if (agent === 'dsh' && source.dsh) source.dsh = { ...source.dsh, apiKey }
    }
    if (agent === 'claude' && options.fastModel && source.claude && !source.claude.fastModel) {
        source.claude = { ...source.claude, fastModel: options.fastModel }
    }
    return source
}

export interface UpsertModelOptions {
    shownInPicker: boolean
    origin: ModelCatalogModel['origin']
    claudeModel?: string
}

/**
 * The catalog row of one gateway model. A row is shown in the pickers once
 * anything has marked it shown; reading a machine again never unticks.
 */
export function upsertModel(
    catalog: ModelCatalog,
    sourceId: string,
    model: string,
    agent: ModelCatalogAgent,
    options: UpsertModelOptions
): ModelCatalogModel {
    let row = catalog.models.find((candidate) => candidate.sourceId === sourceId && candidate.model === model)
    if (!row) {
        row = {
            id: newCatalogModelId(),
            sourceId,
            model,
            agents: [agent],
            shownInPicker: options.shownInPicker,
            origin: options.origin,
            ...(options.claudeModel ? { claudeModel: options.claudeModel } : {}),
        }
        catalog.models.push(row)
        return row
    }
    if (!row.agents.includes(agent)) {
        row.agents = [...row.agents, agent].sort()
    }
    if (options.shownInPicker) row.shownInPicker = true
    if (options.claudeModel && !row.claudeModel) row.claudeModel = options.claudeModel
    return row
}

const CLAUDE_ALIAS_VALUES: ReadonlySet<string> = new Set(['default', 'auto', 'opus', 'sonnet', 'haiku', 'fable', 'opusplan'])
const CLAUDE_SEAT_KEYS = [
    'ANTHROPIC_MODEL',
    'CLAUDE_CODE_SUBAGENT_MODEL',
    'ANTHROPIC_DEFAULT_OPUS_MODEL',
    'ANTHROPIC_DEFAULT_SONNET_MODEL',
    'ANTHROPIC_DEFAULT_HAIKU_MODEL',
    'ANTHROPIC_DEFAULT_FABLE_MODEL',
] as const

/** The gateway models a machine's Claude Code is set to, without Claude Code's `[1m]` marker. */
export function claudeModelsInUse(seats: Record<string, string>): string[] {
    const out: string[] = []
    for (const key of CLAUDE_SEAT_KEYS) {
        const value = seats[key]
        if (!value || CLAUDE_ALIAS_VALUES.has(value)) continue
        const gatewayModel = stripClaude1mSuffix(value)
        if (gatewayModel && !out.includes(gatewayModel)) out.push(gatewayModel)
    }
    return out
}

/** Whether the machine's Claude Code models carry the `[1m]` marker (they all do, or none). */
function inferContext1m(seats: Record<string, string>): boolean {
    let marked = 0
    let plain = 0
    for (const key of CLAUDE_SEAT_KEYS) {
        const value = seats[key]
        if (!value || CLAUDE_ALIAS_VALUES.has(value)) continue
        if (/\[1m\]$/i.test(value)) marked += 1
        else plain += 1
    }
    return marked > 0 && plain === 0
}

/**
 * Fold what a machine reported into the catalog: its gateways (matched by
 * address, keys kept per agent), the models it uses, and the record of what
 * it uses itself. The models a machine runs on today are shown in the
 * pickers from the start; nothing else is until the owner ticks it.
 */
export function mergeCollectedSetup(
    current: ModelCatalog | null,
    machineId: string,
    machineName: string,
    report: CollectModelSetupResponse,
    now: number
): ModelCatalog {
    const catalog: ModelCatalog = current
        ? { ...current, sources: current.sources.map((source) => ({ ...source })), models: current.models.map((model) => ({ ...model })), machines: { ...current.machines } }
        : { revision: 1, updatedAt: now, sources: [], models: [], machines: {} }
    const previous = catalog.machines[machineId]
    const machine = { name: machineName || previous?.name || machineId, collectedAt: now }

    if (report.claude) {
        const claude = report.claude
        const entry: NonNullable<ModelCatalogMachine['claude']> = { status: claude.status, seats: claude.seats }
        if (claude.note) entry.note = claude.note
        if (claude.status === 'managed' && claude.baseUrl && claude.apiKey && claude.authEnvName) {
            const context1m = inferContext1m(claude.seats)
            const haikuSeat = claude.seats.ANTHROPIC_DEFAULT_HAIKU_MODEL
            const fastModel = haikuSeat && !CLAUDE_ALIAS_VALUES.has(haikuSeat) ? stripClaude1mSuffix(haikuSeat) : undefined
            const source = upsertSource(catalog, claude.baseUrl, 'claude', claude.apiKey, {
                machineName: machine.name,
                authEnvName: claude.authEnvName,
                context1m,
                ...(fastModel ? { fastModel } : {}),
            })
            for (const gatewayModel of claudeModelsInUse(claude.seats)) {
                upsertModel(catalog, source.id, gatewayModel, 'claude', { shownInPicker: true, origin: 'machine' })
            }
            entry.ownSourceId = source.id
        }
        Object.assign(machine, { claude: entry })
    }

    if (report.dsh) {
        const dsh = report.dsh
        const entry: NonNullable<ModelCatalogMachine['dsh']> = { status: dsh.status, defaultModelId: dsh.defaultModelId }
        if (dsh.note) entry.note = dsh.note
        if (dsh.status === 'managed' && dsh.baseUrl && dsh.apiKey) {
            const source = upsertSource(catalog, dsh.baseUrl, 'dsh', dsh.apiKey, { machineName: machine.name })
            for (const model of dsh.models) {
                upsertModel(catalog, source.id, model.id, 'dsh', { shownInPicker: model.id === dsh.defaultModelId, origin: 'machine' })
            }
            if (dsh.defaultModelId && !dsh.models.some((model) => model.id === dsh.defaultModelId)) {
                upsertModel(catalog, source.id, dsh.defaultModelId, 'dsh', { shownInPicker: true, origin: 'machine' })
            }
            entry.ownSourceId = source.id
        }
        // What dsh was told about the machine's own route: repeated whole when the
        // catalog adds models to that route, since a patch replaces its config.
        if (dsh.status === 'managed' && dsh.ownLlmConfig) entry.ownLlmConfig = dsh.ownLlmConfig
        if (dsh.status === 'managed') entry.ownModels = dsh.models
        Object.assign(machine, { dsh: entry })
    }

    catalog.machines = { ...catalog.machines, [machineId]: machine as ModelCatalog['machines'][string] }
    return catalog
}

/**
 * Fold a gateway's model list into the catalog. Models nobody uses yet are
 * kept unticked; a model that was already there only gains the agent whose
 * key could see it.
 */
export function mergeProbedModels(
    current: ModelCatalog,
    sourceId: string,
    agent: ModelCatalogAgent,
    listedModelIds: readonly string[],
    now: number
): { catalog: ModelCatalog; added: number } {
    let added = 0
    const catalog: ModelCatalog = { ...current, sources: current.sources.map((source) => ({ ...source })), models: current.models.map((model) => ({ ...model })) }
    for (const model of listedModelIds) {
        const existed = catalog.models.some((row) => row.sourceId === sourceId && row.model === model)
        upsertModel(catalog, sourceId, model, agent, { shownInPicker: false, origin: 'discovered' })
        if (!existed) added += 1
    }
    const source = catalog.sources.find((candidate) => candidate.id === sourceId)
    if (source) source.discoveredAt = now
    return { catalog, added }
}

