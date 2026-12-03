import { stat } from 'node:fs/promises'
import { join } from 'node:path'
import {
    ApplyAgentModelConfigRequestSchema,
    type AgentModelConfigFlavor,
    type AgentModelFlavorApplyResult,
    type ApplyAgentModelConfigRequest,
    type ApplyAgentModelConfigResponse,
    type MachineAgentModelConfigFlavorReport,
    type MachineAgentModelConfigReport,
} from '@hapi/protocol/agentModelConfig'
import { getClaudeSettingsPath } from '@/claude/utils/claudeSettings'
import { applyClaudeModelConfig, checkClaudeDrift } from './claudeWriter'
import { AgentModelConfigStateStore, type AgentModelConfigLocalState } from './state'

type StatStamp = {
    mtimeMs: number
    size: number
    ctimeMs: number
}

export type AgentModelConfigServiceOptions = {
    baseDir: string
    claudeSettingsPath?: string
    runnerEnv?: NodeJS.ProcessEnv
    now?: () => number
    onCacheInvalidate?: () => void
}

async function readStatStamp(filePath: string): Promise<StatStamp | null> {
    try {
        const st = await stat(filePath)
        return { mtimeMs: st.mtimeMs, size: st.size, ctimeMs: st.ctimeMs }
    } catch {
        return null
    }
}

function sameStamp(a: StatStamp | null, b: StatStamp | null): boolean {
    if (a === null || b === null) return a === b
    return a.mtimeMs === b.mtimeMs && a.size === b.size && a.ctimeMs === b.ctimeMs
}

function buildReport(
    state: AgentModelConfigLocalState,
    claude: MachineAgentModelConfigFlavorReport | undefined
): MachineAgentModelConfigReport {
    return {
        revision: state.revision,
        appliedAt: state.appliedAt,
        flavors: claude ? { claude } : {},
    }
}

/**
 * Where the Claude writer may write. Resolved when first needed (not at
 * construction, so merely building a client never touches a path): a vitest
 * worker has HAPI_HOME in a temp directory but the real HOME, so there the
 * default would be the developer's own settings.json. A test must name its
 * target explicitly; the default is refused there.
 */
function resolveClaudeSettingsTarget(explicit: string | undefined): string {
    if (explicit) return explicit
    if (process.env.VITEST) {
        throw new Error('AgentModelConfigService needs an explicit claudeSettingsPath inside a test')
    }
    return getClaudeSettingsPath()
}

export class AgentModelConfigService {
    private readonly stateStore: AgentModelConfigStateStore
    private readonly backupBaseDir: string
    private readonly claudeSettingsPath: string | undefined
    private readonly now: () => number
    private applyQueue: Promise<void> = Promise.resolve()

    // undefined = not read yet; null = nothing ever applied on this machine.
    private cachedState: AgentModelConfigLocalState | null | undefined = undefined
    /** What the last heartbeat carried (or undefined before anything was applied). */
    private lastReport: MachineAgentModelConfigReport | undefined = undefined
    // Drift answers are cached per file stat stamp so a 20s heartbeat does no
    // JSON parsing while nothing on disk changed.
    private claudeDriftCache: {
        filePath: string
        stamp: StatStamp | null
        report: MachineAgentModelConfigFlavorReport
    } | null = null

    constructor(private readonly options: AgentModelConfigServiceOptions) {
        this.stateStore = new AgentModelConfigStateStore(join(options.baseDir, 'state.json'))
        this.backupBaseDir = join(options.baseDir, 'backups')
        this.claudeSettingsPath = options.claudeSettingsPath
        this.now = options.now ?? Date.now
        // Warm the in-memory copy so the first heartbeat after a runner start
        // can already say which revision this machine is on.
        void this.loadState().catch(() => undefined)
    }

    private withApplyQueue<T>(fn: () => Promise<T>): Promise<T> {
        const run = this.applyQueue.then(fn, fn)
        this.applyQueue = run.then(() => undefined, () => undefined)
        return run
    }

    private async loadState(): Promise<AgentModelConfigLocalState | null> {
        if (this.cachedState !== undefined) {
            return this.cachedState
        }
        const loaded = await this.stateStore.read()
        this.cachedState = loaded
        return loaded
    }

    private async getClaudeDriftReport(
        state: AgentModelConfigLocalState
    ): Promise<MachineAgentModelConfigFlavorReport> {
        const claude = state.claude!
        const stamp = await readStatStamp(claude.filePath)
        if (
            this.claudeDriftCache
            && this.claudeDriftCache.filePath === claude.filePath
            && sameStamp(this.claudeDriftCache.stamp, stamp)
        ) {
            return this.claudeDriftCache.report
        }

        const report = await checkClaudeDrift({
            settingsPath: claude.filePath,
            appliedManagedEnv: claude.managedEnv,
            appliedCredentialHash: claude.credentialHash,
            runnerEnv: this.options.runnerEnv,
        })
        this.claudeDriftCache = { filePath: claude.filePath, stamp, report }
        return report
    }

    /** The report the last heartbeat carried, from memory. Synchronous; undefined before anything was applied. */
    currentReport(): MachineAgentModelConfigReport | undefined {
        return this.lastReport
    }

    /**
     * Re-reads the applied files for drift and returns the fresh report.
     * Cheap while no watched file changed (stat stamp compare only).
     */
    async refreshReport(): Promise<MachineAgentModelConfigReport | undefined> {
        const state = await this.loadState()
        if (!state) {
            this.lastReport = undefined
            return undefined
        }
        const report = buildReport(state, state.claude ? await this.getClaudeDriftReport(state) : undefined)
        this.lastReport = report
        return report
    }

    /** Fresh report for the heartbeat; see {@link refreshReport}. */
    getHeartbeatReport(): Promise<MachineAgentModelConfigReport | undefined> {
        return this.refreshReport()
    }

    async apply(rawRequest: unknown): Promise<ApplyAgentModelConfigResponse> {
        const request: ApplyAgentModelConfigRequest = ApplyAgentModelConfigRequestSchema.parse(rawRequest)
        return await this.withApplyQueue(async () => {
            const appliedAt = this.now()
            const flavors: Partial<Record<AgentModelConfigFlavor, AgentModelFlavorApplyResult>> = {}
            let ok = true
            let topError: string | undefined

            const previousState = await this.loadState()
            let nextClaudeState = previousState?.claude

            // Stage 1: the Claude Code writer. DSH follows in stage 2.
            if (request.profile.claude !== undefined || previousState?.claude !== undefined) {
                try {
                    const outcome = await applyClaudeModelConfig({
                        config: request.profile.claude,
                        backupBaseDir: this.backupBaseDir,
                        settingsPath: resolveClaudeSettingsTarget(this.claudeSettingsPath),
                        runnerEnv: this.options.runnerEnv,
                        dryRun: request.dryRun,
                        onCacheInvalidate: this.options.onCacheInvalidate,
                    })
                    flavors.claude = outcome.result
                    if (!request.dryRun) {
                        nextClaudeState = {
                            filePath: outcome.filePath,
                            managedEnv: outcome.managedEnv,
                            fileHash: outcome.fileHash,
                            credentialHash: outcome.credentialHash,
                        }
                    }
                } catch (error) {
                    ok = false
                    const message = error instanceof Error ? error.message.slice(0, 500) : 'Failed to apply Claude model configuration'
                    topError = message
                    flavors.claude = {
                        flavor: 'claude',
                        state: 'error',
                        changedKeys: [],
                        files: this.claudeSettingsPath ? [this.claudeSettingsPath] : [],
                        error: message,
                    }
                }
            }

            if (request.dryRun) {
                return {
                    ok,
                    revision: request.revision,
                    dryRun: true,
                    appliedAt,
                    flavors,
                    ...(topError ? { error: topError } : {}),
                }
            }
            if (!ok) {
                return {
                    ok: false,
                    revision: request.revision,
                    appliedAt,
                    flavors,
                    error: topError,
                }
            }

            const nextState: AgentModelConfigLocalState = {
                version: 1,
                revision: request.revision,
                appliedAt,
                ...(nextClaudeState ? { claude: nextClaudeState } : {}),
                ...(previousState?.dsh ? { dsh: previousState.dsh } : {}),
            }
            await this.stateStore.write(nextState)
            this.cachedState = nextState
            this.claudeDriftCache = null
            // So the very next heartbeat already carries the new revision.
            try {
                await this.refreshReport()
            } catch {
                // The next heartbeat's re-check fills it in.
            }

            return {
                ok: true,
                revision: request.revision,
                appliedAt,
                flavors,
            }
        })
    }
}
