import { MACHINE_CAPABILITIES, type AgentFlavor } from '@hapi/protocol'
import {
    claudeModelString,
    maskKey,
    type AddModelCatalogModelRequest,
    type CollectModelSetupResponse,
    type ModelCatalog,
    type ModelCatalogAgent,
    type ModelCatalogMachineStatus,
    type ModelCatalogModel,
    type ModelCatalogSource,
    type ModelCatalogStatusResponse,
    type ProbeModelSourcesRequest,
    type ProbeModelSourcesResponse,
    type SetModelCatalogModelsShownRequest,
    type UpdateModelCatalogModelRequest,
    type UpdateModelCatalogSourceRequest,
} from '@hapi/protocol/modelCatalog'
import type { ClaudeModelsResponse, DshModelsResponse } from '@hapi/protocol/apiTypes'
import {
    disableModelCatalog,
    mergeCollectedSetup,
    mergeProbedModels,
    readModelCatalog,
    readModelCatalogDisabled,
    updateModelCatalog,
    upsertModel,
    type ModelCatalogMutation,
} from '../config/modelCatalog'
import type { RpcRegisterEvent } from '../socket/handlers/cli'
import type { Machine } from './machineCache'
import { ModelReachabilityCache } from './modelReachability'
import {
    buildSessionLaunchPlan,
    claudePickerRows,
    dshPickerRows,
    isActiveFor,
    type CatalogPlan,
    type CurrentModel,
} from './modelCatalogPlans'

/**
 * One model list for every machine.
 *
 * When a runner that can be read connects, the hub reads which gateways,
 * keys and models that machine uses and folds them into the catalog, then
 * tries every gateway from that machine. From then on the hub answers that
 * machine's model pickers itself, and every session it starts (or switches)
 * carries a launch plan: the gateway, the key and the models the session's
 * agent process needs. Runners that cannot be read are left exactly as they
 * were.
 *
 * Keys appear here only on their way from a collect answer into the catalog,
 * and from the catalog into a probe request or a launch plan. Log lines name
 * machines, sources and revisions, nothing else.
 */

const RECOLLECT_AFTER_MS = 7 * 24 * 60 * 60 * 1000
const REPROBE_EVERY_MS = 10 * 60 * 1000

export interface ModelCatalogServiceDeps {
    dataDir: () => string | null
    collect: (machineId: string) => Promise<CollectModelSetupResponse>
    probe: (machineId: string, request: ProbeModelSourcesRequest) => Promise<ProbeModelSourcesResponse>
    listMachines: () => Machine[]
    getMachine: (machineId: string) => Machine | undefined
    getSession: (sessionId: string) => { metadata?: { modelSourceId?: string } | null } | undefined
    /** The catalog changed on disk, so what the pickers show changed with it. */
    onCatalogChanged: (change: { catalog: ModelCatalog | null }) => void
    now?: () => number
}

export interface SpawnPlanContext {
    machineId: string
    agent: AgentFlavor
    model?: string | null
    /** The hub's id of the session being started or resumed. */
    sessionId?: string
    /** `switch` when the model was picked just now (see `CatalogPlanInput.purpose`). */
    purpose?: 'spawn' | 'switch'
}

type CatalogMutation = (current: ModelCatalog | null) => ModelCatalogMutation<null> | null

/**
 * A model was picked that cannot be used where the session runs: the gateway
 * is out of reach from the machine, its key was refused, or the session's
 * agent process was started before the catalog existed and cannot be moved.
 */
export class ModelUnavailableError extends Error {
    readonly reasonCode: string
    constructor(unavailable: { model: string; reasonCode: string }, place = 'on this machine') {
        super(`This model cannot be used ${place} (${unavailable.reasonCode})`)
        this.name = 'ModelUnavailableError'
        this.reasonCode = unavailable.reasonCode
    }
}

const describe = (error: unknown): string => (error instanceof Error ? error.message : String(error)).slice(0, 200)

function machineName(machine: Machine): string {
    const metadata = machine.metadata as { displayName?: unknown; host?: unknown } | undefined
    if (typeof metadata?.displayName === 'string' && metadata.displayName.trim()) return metadata.displayName.trim()
    if (typeof metadata?.host === 'string' && metadata.host.trim()) return metadata.host.trim()
    return machine.id
}

/** A copy of the catalog whose sources and models can be changed in place. */
function copyOf(catalog: ModelCatalog): ModelCatalog {
    return {
        ...catalog,
        sources: catalog.sources.map((source) => ({
            ...source,
            ...(source.claude ? { claude: { ...source.claude } } : {}),
            ...(source.dsh ? { dsh: { ...source.dsh } } : {}),
        })),
        models: catalog.models.map((model) => ({ ...model })),
        machines: { ...catalog.machines },
    }
}

/** The first shown model of a gateway: what a probe names when the gateway lists nothing. */
function probeModelOf(catalog: ModelCatalog, sourceId: string): string | undefined {
    const source = catalog.sources.find((candidate) => candidate.id === sourceId)
    const rows = catalog.models.filter((model) => model.sourceId === sourceId)
    const model: ModelCatalogModel | undefined = rows.find((row) => row.shownInPicker) ?? rows[0]
    if (!model) return undefined
    return source?.claude && model.agents.includes('claude') ? claudeModelString(source, model) : model.model
}

export class ModelCatalogService {
    private readonly deps: ModelCatalogServiceDeps
    /** `undefined` until first read; `null` when no catalog exists. */
    private catalog: ModelCatalog | null | undefined
    private readonly reachability = new ModelReachabilityCache()
    private readonly inFlight = new Set<string>()
    private readonly probedAt = new Map<string, number>()
    private readonly now: () => number

    constructor(deps: ModelCatalogServiceDeps) {
        this.deps = deps
        this.now = deps.now ?? Date.now
        // Read once now, so that `present` is right from the first heartbeat on.
        void this.load().catch(() => undefined)
    }

    /** Whether a catalog exists. Synchronous: the older per-machine configuration steps aside while the catalog is in charge. */
    get present(): boolean {
        return this.catalog !== undefined && this.catalog !== null
    }

    private warn(message: string): void {
        console.warn(`[MODEL CATALOG] ${message}`)
    }

    private async load(): Promise<ModelCatalog | null> {
        if (this.catalog !== undefined) return this.catalog
        const dataDir = this.deps.dataDir()
        this.catalog = dataDir ? await readModelCatalog(dataDir) : null
        return this.catalog
    }

    /**
     * Whether the owner switched the catalog off. It stays off until a machine
     * is read from the page. Read from the settings file (cached, refreshed on
     * every write) rather than kept here, so it can never disagree with what
     * a restart of the hub would find.
     */
    private async isSwitchedOff(): Promise<boolean> {
        const dataDir = this.deps.dataDir()
        return dataDir ? await readModelCatalogDisabled(dataDir) : false
    }

    private async commit(mutate: CatalogMutation): Promise<ModelCatalog | null> {
        const dataDir = this.deps.dataDir()
        if (!dataDir) return await this.load()
        const outcome = await updateModelCatalog<null>(dataDir, mutate, this.now)
        this.catalog = outcome.catalog
        if (outcome.changed) this.deps.onCatalogChanged({ catalog: outcome.catalog })
        return outcome.catalog
    }

    /** The runner of the hub's own namespace can read its setup and start sessions from a launch plan. */
    private capable(machine: Machine | undefined): machine is Machine {
        return machine?.namespace === 'default' && machine.metadata?.capabilities?.includes(MACHINE_CAPABILITIES.ModelCatalog) === true
    }

    private isActive(catalog: ModelCatalog, machineId: string, agent: ModelCatalogAgent): boolean {
        return this.capable(this.deps.getMachine(machineId)) && isActiveFor(catalog, machineId, agent)
    }

    private lookup = (machineId: string, sourceId: string) => this.reachability.get(machineId, sourceId)

    // -----------------------------------------------------------------------
    // Reading machines
    // -----------------------------------------------------------------------

    handleRpcRegister(event: RpcRegisterEvent): void {
        if (event.namespace !== 'default' || event.method !== 'collect-model-setup') return
        void this.ensureCollected(event.machineId).catch(() => undefined)
    }

    /**
     * On every heartbeat: forget machines that went away, and try the gateways
     * again from the ones that are up when their last answer is ten minutes
     * old or a gateway has been added since.
     */
    handleMachineAlive(machineId: string, online: boolean): void {
        this.reachability.notePresence(machineId, online, this.now())
        if (!online) return
        void this.probeMachine(machineId).catch(() => undefined)
    }

    /** A gateway the machine has not been asked about yet (added after it was last probed, or while it was away). */
    private hasUnprobedSources(catalog: ModelCatalog, machineId: string): boolean {
        return catalog.sources.some((source) => !this.reachability.get(machineId, source.id))
    }

    /**
     * Read a machine the first time it is seen (and once a week after that),
     * then try the gateways from it. Not while the owner has the catalog
     * switched off: a runner that restarts does not bring it back.
     */
    async ensureCollected(machineId: string): Promise<void> {
        if (!this.capable(this.deps.getMachine(machineId))) return
        if (await this.isSwitchedOff()) return
        const catalog = await this.load()
        const record = catalog?.machines[machineId]
        if (record && this.now() - record.collectedAt < RECOLLECT_AFTER_MS) {
            await this.probeMachine(machineId)
            return
        }
        await this.collectMachine(machineId)
    }

    /**
     * Read which gateways, keys and models a machine uses now and fold them
     * into the catalog. Asked for by the owner (`byOwner`, the page's "read
     * again"), this is also what switches a switched-off catalog back on.
     */
    async collectMachine(machineId: string, options: { byOwner?: boolean } = {}): Promise<void> {
        const key = `collect:${machineId}`
        const machine = this.deps.getMachine(machineId)
        if (this.inFlight.has(key) || !this.capable(machine)) return
        this.inFlight.add(key)
        const switchedOn = options.byOwner === true && (await this.isSwitchedOff())
        try {
            const report = await this.deps.collect(machineId)
            const name = machineName(machine)
            await this.commit((current) => ({ catalog: mergeCollectedSetup(current, machineId, name, report, this.now()), result: null, ...(switchedOn ? { switchedOnByOwner: true } : {}) }))
        } catch (error) {
            this.warn(`could not read the gateways and models of machine ${machineId}: ${describe(error)}`)
        } finally {
            this.inFlight.delete(key)
        }
        // Switched back on by this read: the other machines that are up are read again too, so the list is whole at once.
        if (switchedOn) {
            for (const machine of this.deps.listMachines()) {
                if (machine.id !== machineId && machine.active === true && this.capable(machine)) {
                    void this.ensureCollected(machine.id).catch(() => undefined)
                }
            }
        }
        await this.probeMachine(machineId, true)
        // This machine may have brought a gateway the others have not tried yet.
        await this.reprobeAll(machineId)
    }

    /** Try every gateway of the catalog from one machine and read the models each lists. */
    async probeMachine(machineId: string, force = false): Promise<void> {
        const key = `probe:${machineId}`
        if (this.inFlight.has(key)) return
        const machine = this.deps.getMachine(machineId)
        const catalog = await this.load()
        if (!this.capable(machine) || !catalog) return
        if (!isActiveFor(catalog, machineId, 'claude') && !isActiveFor(catalog, machineId, 'dsh')) return
        const last = this.probedAt.get(machineId)
        if (!force && last !== undefined && this.now() - last < REPROBE_EVERY_MS && !this.hasUnprobedSources(catalog, machineId)) return
        const request: ProbeModelSourcesRequest = {
            sources: catalog.sources.map((source) => ({
                id: source.id,
                baseUrl: source.baseUrl,
                ...(source.claude ? { claudeKey: source.claude.apiKey } : {}),
                ...(source.dsh ? { dshKey: source.dsh.apiKey } : {}),
                ...(probeModelOf(catalog, source.id) ? { probeModel: probeModelOf(catalog, source.id) } : {}),
            })),
        }
        this.inFlight.add(key)
        try {
            const response = await this.deps.probe(machineId, request)
            this.reachability.record(machineId, response.results, this.now())
            this.probedAt.set(machineId, this.now())
            await this.commit((current) => {
                if (!current) return null
                let next = current
                for (const result of response.results) {
                    if (result.claude.state === 'reachable' && result.claude.listedModelIds?.length) {
                        next = mergeProbedModels(next, result.id, 'claude', result.claude.listedModelIds, this.now()).catalog
                    }
                    if (result.dsh.state === 'reachable' && result.dsh.listedModelIds?.length) {
                        next = mergeProbedModels(next, result.id, 'dsh', result.dsh.listedModelIds, this.now()).catalog
                    }
                }
                return { catalog: next, result: null }
            })
        } catch (error) {
            this.warn(`could not try the gateways from machine ${machineId}: ${describe(error)}`)
        } finally {
            this.inFlight.delete(key)
        }
    }

    /** Read one gateway's model list again: from the machine named, else from the first one that is up. */
    async discover(sourceId: string, machineId?: string): Promise<void> {
        const catalog = await this.load()
        if (!catalog || !catalog.sources.some((source) => source.id === sourceId)) return
        const target = machineId ?? this.deps.listMachines().find((machine) => machine.active && this.capable(machine) && catalog.machines[machine.id])?.id
        if (!target) return
        await this.probeMachine(target, true)
    }

    /**
     * Try the gateways again from every machine that is up and was read.
     * `skip` names a machine that was just probed (it is in flight or fresh).
     */
    private async reprobeAll(skip?: string): Promise<void> {
        const catalog = await this.load()
        if (!catalog) return
        const targets = this.deps.listMachines().filter((machine) =>
            machine.id !== skip && machine.active && this.capable(machine) && catalog.machines[machine.id]
        )
        await Promise.all(targets.map((machine) => this.probeMachine(machine.id, true)))
    }

    // -----------------------------------------------------------------------
    // Sessions
    // -----------------------------------------------------------------------

    async planFor(ctx: SpawnPlanContext): Promise<CatalogPlan | null> {
        if (ctx.agent !== 'claude' && ctx.agent !== 'dsh') return null
        const catalog = await this.load()
        if (!catalog || !this.isActive(catalog, ctx.machineId, ctx.agent)) return null
        const session = ctx.sessionId ? this.deps.getSession(ctx.sessionId) : undefined
        return buildSessionLaunchPlan({
            catalog,
            machineId: ctx.machineId,
            agent: ctx.agent,
            model: ctx.model ?? null,
            modelSourceId: session?.metadata?.modelSourceId ?? null,
            reachability: this.lookup,
            purpose: ctx.purpose ?? 'spawn',
        })
    }

    /** Claude Code's picker on a machine; null when the catalog does not answer for it. */
    async listClaudeModels(machineId: string, current?: CurrentModel): Promise<ClaudeModelsResponse | null> {
        const catalog = await this.load()
        if (!catalog || !this.isActive(catalog, machineId, 'claude')) return null
        return {
            success: true,
            catalogRevision: catalog.revision,
            availableModels: claudePickerRows(catalog, machineId, this.lookup, current),
        }
    }

    async listDshModels(machineId: string, current?: CurrentModel): Promise<DshModelsResponse | null> {
        const catalog = await this.load()
        if (!catalog || !this.isActive(catalog, machineId, 'dsh')) return null
        return {
            success: true,
            catalogRevision: catalog.revision,
            availableModels: dshPickerRows(catalog, machineId, this.lookup, current),
        }
    }

    // -----------------------------------------------------------------------
    // The settings page
    // -----------------------------------------------------------------------

    async status(): Promise<ModelCatalogStatusResponse> {
        const catalog = await this.load()
        const machines = new Map<string, Machine | undefined>()
        for (const machine of this.deps.listMachines()) machines.set(machine.id, machine)
        for (const machineId of Object.keys(catalog?.machines ?? {})) {
            if (!machines.has(machineId)) machines.set(machineId, undefined)
        }
        const sourceIds = catalog?.sources.map((source) => source.id) ?? []
        const rows: ModelCatalogMachineStatus[] = []
        for (const [machineId, machine] of machines) {
            const collected = catalog?.machines[machineId]
            const capable = this.capable(machine)
            const agentStatus = (agent: ModelCatalogAgent): ModelCatalogMachineStatus['claude'] => {
                const note = collected?.[agent]?.note
                return {
                    status: capable ? (collected?.[agent]?.status ?? 'not-collected') : 'old-runner',
                    ...(note ? { note } : {}),
                }
            }
            rows.push({
                machineId,
                name: collected?.name ?? (machine ? machineName(machine) : machineId),
                online: machine?.active === true,
                capable,
                collectedAt: collected?.collectedAt ?? null,
                claude: agentStatus('claude'),
                dsh: agentStatus('dsh'),
                reachability: this.reachability.view(machineId, sourceIds),
            })
        }
        return {
            catalog: catalog
                ? {
                    revision: catalog.revision,
                    updatedAt: catalog.updatedAt,
                    sources: catalog.sources.map((source) => ({
                        id: source.id,
                        name: source.name,
                        baseUrl: source.baseUrl,
                        discoveredAt: source.discoveredAt,
                        claudeKeyHint: source.claude ? maskKey(source.claude.apiKey) : null,
                        dshKeyHint: source.dsh ? maskKey(source.dsh.apiKey) : null,
                        ...(source.claude
                            ? { claude: { authEnvName: source.claude.authEnvName, fastModel: source.claude.fastModel, context1m: source.claude.context1m, keyEdited: source.claude.keyEdited } }
                            : {}),
                        ...(source.dsh ? { dsh: { keyEdited: source.dsh.keyEdited } } : {}),
                    })),
                    models: catalog.models.map((model) => ({ ...model })),
                }
                : null,
            machines: rows,
            disabled: await this.isSwitchedOff(),
        }
    }

    async updateSource(sourceId: string, patch: UpdateModelCatalogSourceRequest): Promise<ModelCatalogStatusResponse> {
        const touchesClaude = patch.claudeKey !== undefined || patch.fastModel !== undefined || patch.context1m !== undefined
        const keysChanged = patch.claudeKey !== undefined || patch.dshKey !== undefined
        await this.commit((current) => {
            if (!current) return null
            const next = copyOf(current)
            const source = next.sources.find((candidate) => candidate.id === sourceId)
            if (!source) throw new Error('Gateway not found')
            if (touchesClaude && !source.claude && !patch.claudeKey) {
                throw new Error('This gateway has no key for Claude Code')
            }
            if (patch.name) source.name = patch.name
            if (patch.claudeKey) {
                source.claude = { ...(source.claude ?? { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }), apiKey: patch.claudeKey, keyEdited: true }
            }
            if (patch.dshKey) source.dsh = { apiKey: patch.dshKey, keyEdited: true }
            if (source.claude) {
                if (patch.fastModel === null) source.claude = { ...source.claude, fastModel: undefined }
                else if (patch.fastModel) source.claude = { ...source.claude, fastModel: patch.fastModel }
                if (patch.context1m !== undefined) source.claude = { ...source.claude, context1m: patch.context1m }
            }
            return { catalog: next, result: null }
        })
        if (keysChanged) await this.reprobeAll()
        return await this.status()
    }

    async addModel(input: AddModelCatalogModelRequest): Promise<ModelCatalogStatusResponse> {
        let known = false
        await this.commit((current) => {
            if (!current) return null
            const next = copyOf(current)
            const source = next.sources.find((candidate) => candidate.id === input.sourceId)
            if (!source) throw new Error('Gateway not found')
            if (!source.claude && !source.dsh) throw new Error('This gateway has no key')
            known = true
            if (source.dsh) upsertModel(next, input.sourceId, input.model, 'dsh', { shownInPicker: true, origin: 'manual' })
            if (source.claude) upsertModel(next, input.sourceId, input.model, 'claude', { shownInPicker: true, origin: 'manual', claudeModel: input.claudeModel })
            if (input.name) {
                const row = next.models.find((model) => model.sourceId === input.sourceId && model.model === input.model)
                if (row) row.name = input.name
            }
            return { catalog: next, result: null }
        })
        if (!known) throw new Error('No model catalog yet')
        return await this.status()
    }

    async updateModel(id: string, patch: UpdateModelCatalogModelRequest): Promise<ModelCatalogStatusResponse> {
        let known = false
        await this.commit((current) => {
            if (!current) return null
            const next = copyOf(current)
            const model = next.models.find((candidate) => candidate.id === id)
            if (!model) throw new Error('Model not found')
            known = true
            if (patch.name === null) delete model.name
            else if (patch.name) model.name = patch.name
            if (patch.claudeModel === null) delete model.claudeModel
            else if (patch.claudeModel) model.claudeModel = patch.claudeModel
            if (patch.shownInPicker !== undefined) model.shownInPicker = patch.shownInPicker
            return { catalog: next, result: null }
        })
        if (!known) throw new Error('No model catalog yet')
        return await this.status()
    }

    async setShown(input: SetModelCatalogModelsShownRequest): Promise<ModelCatalogStatusResponse> {
        const ids = new Set(input.ids)
        let known = false
        await this.commit((current) => {
            if (!current) return null
            known = true
            const models = current.models.map((model) => (ids.has(model.id) ? { ...model, shownInPicker: input.shown } : model))
            return { catalog: { ...current, models }, result: null }
        })
        if (!known) throw new Error('No model catalog yet')
        return await this.status()
    }

    /**
     * Switch the whole thing off: the catalog is removed and every machine
     * goes back to what it had. It stays off — the hub remembers, and a runner
     * that registers later does not bring it back — until a machine is read
     * again from the page.
     */
    async disable(): Promise<ModelCatalogStatusResponse> {
        const dataDir = this.deps.dataDir()
        const had = await this.load()
        if (!dataDir) return await this.status()
        await disableModelCatalog(dataDir)
        this.catalog = null
        this.reachability.forgetAll()
        this.probedAt.clear()
        if (had) this.deps.onCatalogChanged({ catalog: null })
        return await this.status()
    }
}
