import {
    MACHINE_CAPABILITIES,
    RPC_METHODS,
    resolveEffectiveProfile,
    type AgentModelConfigFlavor,
    type AgentModelConfigMachineStatus,
    type ApplyAgentModelConfigRequest,
    type ApplyAgentModelConfigResponse,
    type HubAgentModelConfig,
    type MachineAgentModelConfigFlavorReport,
    type MachineAgentModelConfigReport,
    type MachineModelConfigSyncState,
} from '@hapi/protocol'
import type { Machine } from './machineCache'

const DEFAULT_BACKOFF_SCHEDULE_MS = [5_000, 15_000, 45_000, 120_000] as const
const DEFAULT_BACKOFF_CAP_MS = 300_000

export class AgentModelConfigNotConfiguredError extends Error {
    constructor() {
        super('Agent model configuration has not been saved on this hub yet')
        this.name = 'AgentModelConfigNotConfiguredError'
    }
}

type MachineSyncRecord = {
    lastReport: MachineAgentModelConfigReport | null
    lastSyncAt: number | null
    lastError: string | null
    failureCount: number
    nextRetryAt: number | null
    seenRpcRegister: boolean
    inFlight: Promise<ApplyAgentModelConfigResponse | null> | null
}

export type AgentModelConfigCoordinatorDeps = {
    readConfig: () => Promise<HubAgentModelConfig | null>
    listMachines: () => Machine[]
    getMachine: (machineId: string) => Machine | undefined
    applyToMachine: (
        machineId: string,
        request: ApplyAgentModelConfigRequest
    ) => Promise<ApplyAgentModelConfigResponse>
    now?: () => number
    backoffScheduleMs?: readonly number[]
    backoffCapMs?: number
}

function clampError(message: string): string {
    return message.length > 500 ? message.slice(0, 500) : message
}

function firstFlavorError(
    flavors: Partial<Record<AgentModelConfigFlavor, { state: string; error?: string }>>
): string | null {
    for (const entry of Object.values(flavors)) {
        if (entry?.error) return entry.error
    }
    return null
}

function responseToReport(response: ApplyAgentModelConfigResponse): MachineAgentModelConfigReport {
    const flavors: Partial<Record<AgentModelConfigFlavor, MachineAgentModelConfigFlavorReport>> = {}
    for (const [flavor, result] of Object.entries(response.flavors) as Array<[
        AgentModelConfigFlavor,
        ApplyAgentModelConfigResponse['flavors'][AgentModelConfigFlavor]
    ]>) {
        if (!result) continue
        flavors[flavor] = {
            state: result.state,
            ...(result.driftedKeys?.length ? { driftedKeys: result.driftedKeys } : {}),
            ...(result.envConflicts?.length ? { envConflicts: result.envConflicts } : {}),
            ...(result.credentialChanged !== undefined ? { credentialChanged: result.credentialChanged } : {}),
            ...(result.error ? { error: clampError(result.error) } : {}),
        }
    }
    return {
        revision: response.revision,
        appliedAt: response.appliedAt,
        flavors,
    }
}

function machineHasCapability(machine: Machine | undefined, record: MachineSyncRecord | undefined): boolean {
    if (machine?.metadata?.capabilities?.includes(MACHINE_CAPABILITIES.AgentModelConfig)) {
        return true
    }
    return record?.seenRpcRegister === true
}

function machineLabel(machine: Machine): string {
    return machine.metadata?.displayName?.trim()
        || machine.metadata?.host?.trim()
        || machine.id
}

function summarizeFlavorStates(
    flavors: Partial<Record<AgentModelConfigFlavor, MachineAgentModelConfigFlavorReport>>
): 'synced' | 'drifted' | 'conflict' | 'error' {
    let hasDrifted = false
    let hasConflict = false
    for (const entry of Object.values(flavors)) {
        if (!entry) continue
        if (entry.state === 'error') return 'error'
        if (entry.state === 'drifted') hasDrifted = true
        if (entry.state === 'conflict') hasConflict = true
    }
    if (hasDrifted) return 'drifted'
    if (hasConflict) return 'conflict'
    return 'synced'
}

export class AgentModelConfigCoordinator {
    private readonly records = new Map<string, MachineSyncRecord>()
    private readonly now: () => number
    private readonly backoffScheduleMs: readonly number[]
    private readonly backoffCapMs: number
    private saveTail: Promise<void> = Promise.resolve()

    constructor(private readonly deps: AgentModelConfigCoordinatorDeps) {
        this.now = deps.now ?? Date.now
        this.backoffScheduleMs = deps.backoffScheduleMs ?? DEFAULT_BACKOFF_SCHEDULE_MS
        this.backoffCapMs = deps.backoffCapMs ?? DEFAULT_BACKOFF_CAP_MS
    }

    private getOrCreateRecord(machineId: string): MachineSyncRecord {
        let record = this.records.get(machineId)
        if (!record) {
            record = {
                lastReport: null,
                lastSyncAt: null,
                lastError: null,
                failureCount: 0,
                nextRetryAt: null,
                seenRpcRegister: false,
                inFlight: null,
            }
            this.records.set(machineId, record)
        }
        return record
    }

    private computeBackoffMs(failureCount: number): number {
        const idx = Math.max(0, Math.min(failureCount - 1, this.backoffScheduleMs.length - 1))
        const base = this.backoffScheduleMs[idx] ?? this.backoffCapMs
        return Math.min(base, this.backoffCapMs)
    }

    private withSaveLock<T>(fn: () => Promise<T>): Promise<T> {
        const run = this.saveTail.then(fn, fn)
        this.saveTail = run.then(() => undefined, () => undefined)
        return run
    }

    /**
     * Called when an authenticated machine socket registers an RPC method.
     * Triggers an immediate push when the runner advertises ApplyAgentModelConfig
     * and the hub has a newer (or unacknowledged) configuration.
     */
    handleRpcRegister(event: { machineId: string; method: string; namespace: string }): void {
        if (event.namespace !== 'default') return
        if (event.method !== RPC_METHODS.ApplyAgentModelConfig) return

        const record = this.getOrCreateRecord(event.machineId)
        record.seenRpcRegister = true
        // Reconnect / fresh runner registration resets backoff so recovery is immediate.
        record.nextRetryAt = null

        void this.maybeAutoPush(event.machineId, 'rpc-register')
    }

    /**
     * Called on every `machine-alive` heartbeat. Records the runner's applied
     * revision/flavor status and reconciles if the runner is behind the hub.
     * Never auto-pushes when the runner is already at the current revision
     * (including when a flavor is reported as `drifted`).
     */
    handleMachineAlive(
        machineId: string,
        namespace: string,
        report?: MachineAgentModelConfigReport
    ): void {
        if (namespace !== 'default') return

        const record = this.getOrCreateRecord(machineId)
        if (report) {
            record.lastReport = report
            if (report.appliedAt !== undefined) {
                record.lastSyncAt = report.appliedAt
            }
        }

        void this.maybeAutoPush(machineId, 'heartbeat')
    }

    private async maybeAutoPush(
        machineId: string,
        trigger: 'rpc-register' | 'heartbeat'
    ): Promise<void> {
        let config: HubAgentModelConfig | null
        try {
            config = await this.deps.readConfig()
        } catch {
            return
        }
        if (!config) return

        const machine = this.deps.getMachine(machineId)
        if (!machine || machine.namespace !== 'default') return

        const record = this.getOrCreateRecord(machineId)
        if (trigger === 'heartbeat' && (!machine.active || !machineHasCapability(machine, record))) {
            return
        }

        const reportedRevision = record.lastReport?.revision ?? null
        if (reportedRevision !== null && reportedRevision >= config.revision) {
            // Runner is already at (or ahead of) hub revision. If healthy, clear
            // any stale transient push error. Never overwrite drift automatically.
            if (summarizeFlavorStates(record.lastReport?.flavors ?? {}) !== 'error') {
                record.lastError = null
                record.failureCount = 0
                record.nextRetryAt = null
            }
            return
        }

        if (record.inFlight) return
        if (trigger === 'heartbeat' && record.nextRetryAt !== null && this.now() < record.nextRetryAt) {
            return
        }

        await this.pushToMachine(machineId, config, { force: false, throwOnError: false })
    }

    private async pushToMachine(
        machineId: string,
        config: HubAgentModelConfig,
        options: { force: boolean; throwOnError: boolean }
    ): Promise<ApplyAgentModelConfigResponse | null> {
        const record = this.getOrCreateRecord(machineId)
        if (record.inFlight) {
            if (!options.force) {
                return await record.inFlight
            }
            await record.inFlight.catch(() => null)
        }

        const request: ApplyAgentModelConfigRequest = {
            revision: config.revision,
            profile: resolveEffectiveProfile(config, machineId),
            ...(options.force ? { force: true } : {}),
        }

        const run = (async (): Promise<ApplyAgentModelConfigResponse | null> => {
            try {
                const response = await this.deps.applyToMachine(machineId, request)
                const report = responseToReport(response)
                record.lastReport = report
                record.lastSyncAt = response.appliedAt || this.now()
                if (response.ok) {
                    record.lastError = null
                    record.failureCount = 0
                    record.nextRetryAt = null
                } else {
                    const errMsg = response.error
                        ?? firstFlavorError(response.flavors)
                        ?? 'Runner failed to apply model configuration'
                    record.lastError = clampError(errMsg)
                    record.failureCount += 1
                    record.nextRetryAt = this.now() + this.computeBackoffMs(record.failureCount)
                }
                return response
            } catch (error) {
                const message = error instanceof Error ? error.message : 'Failed to push model configuration'
                record.lastError = clampError(message)
                record.failureCount += 1
                record.nextRetryAt = this.now() + this.computeBackoffMs(record.failureCount)
                if (options.throwOnError) {
                    throw error
                }
                return null
            }
        })()

        // Track inFlight without causing unhandled rejections when throwOnError=true.
        const tracked = run.catch(() => null)
        record.inFlight = tracked
        try {
            return await run
        } finally {
            if (record.inFlight === tracked) {
                record.inFlight = null
            }
        }
    }

    /**
     * Save a new configuration under the coordinator lock and fan out to all
     * online capable machines in parallel.
     */
    async saveAndFanOut(
        saveFn: () => Promise<HubAgentModelConfig>
    ): Promise<{ config: HubAgentModelConfig; machines: AgentModelConfigMachineStatus[] }> {
        return await this.withSaveLock(async () => {
            const config = await saveFn()

            // Fresh revision resets backoff state across all machines.
            for (const record of this.records.values()) {
                record.failureCount = 0
                record.nextRetryAt = null
                record.lastError = null
            }

            const machines = this.deps.listMachines()
            const targets = machines.filter((machine) =>
                machine.active && machineHasCapability(machine, this.records.get(machine.id))
            )

            await Promise.allSettled(
                targets.map((machine) =>
                    this.pushToMachine(machine.id, config, { force: false, throwOnError: false })
                )
            )

            return {
                config,
                machines: this.buildStatuses(this.deps.listMachines(), config),
            }
        })
    }

    /**
     * Explicitly re-apply the current hub config to one machine (operator click).
     * Bypasses drift suppression and backoff; throws RPC errors to the route.
     */
    async reapplyMachine(machineId: string): Promise<{
        machine: AgentModelConfigMachineStatus
        applyResult: ApplyAgentModelConfigResponse
    }> {
        const config = await this.deps.readConfig()
        if (!config) {
            throw new AgentModelConfigNotConfiguredError()
        }
        const applyResult = await this.pushToMachine(machineId, config, {
            force: true,
            throwOnError: true,
        })
        if (!applyResult) {
            throw new Error('Failed to apply model configuration')
        }
        const machine = this.deps.getMachine(machineId)
        const status = machine
            ? this.buildMachineStatus(machine, config)
            : {
                machineId,
                name: machineId,
                online: false,
                capable: true,
                state: 'offline' as const,
                appliedRevision: applyResult.revision,
                targetRevision: config.revision,
                lastSyncAt: applyResult.appliedAt,
                lastError: applyResult.error ?? null,
                flavors: responseToReport(applyResult).flavors,
            }
        return { machine: status, applyResult }
    }

    async getStatus(): Promise<{
        config: HubAgentModelConfig | null
        machines: AgentModelConfigMachineStatus[]
    }> {
        const config = await this.deps.readConfig()
        return {
            config,
            machines: this.buildStatuses(this.deps.listMachines(), config),
        }
    }

    buildStatuses(
        machines: Machine[],
        config: HubAgentModelConfig | null
    ): AgentModelConfigMachineStatus[] {
        return machines
            .map((machine) => this.buildMachineStatus(machine, config))
            .sort((a, b) => a.name.localeCompare(b.name) || a.machineId.localeCompare(b.machineId))
    }

    buildMachineStatus(
        machine: Machine,
        config: HubAgentModelConfig | null
    ): AgentModelConfigMachineStatus {
        const record = this.records.get(machine.id)
        const online = machine.active === true
        const capable = machineHasCapability(machine, record)
        const report = record?.lastReport ?? null
        const appliedRevision = report ? report.revision : null
        const targetRevision = config ? config.revision : null
        const flavors = report?.flavors ?? {}

        let state: MachineModelConfigSyncState
        if (!config) {
            state = 'inert'
        } else if (!online) {
            state = 'offline'
        } else if (!capable) {
            state = 'needs-upgrade'
        } else if (record?.inFlight) {
            state = 'pending'
        } else if (appliedRevision === null || appliedRevision < config.revision) {
            state = record?.lastError ? 'error' : 'pending'
        } else {
            state = summarizeFlavorStates(flavors)
        }

        return {
            machineId: machine.id,
            name: machineLabel(machine),
            ...(machine.metadata?.host ? { host: machine.metadata.host } : {}),
            ...(machine.metadata?.platform ? { platform: machine.metadata.platform } : {}),
            online,
            capable,
            state,
            appliedRevision,
            targetRevision,
            lastSyncAt: record?.lastSyncAt ?? null,
            lastError: record?.lastError ?? firstFlavorError(flavors),
            flavors,
        }
    }
}
