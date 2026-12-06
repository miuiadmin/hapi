import type { AgentMessage } from '@/agent/types'
import { DshPluginToolTracker } from './dshPluginTools'
import { readDshLaunchFingerprint } from './dshProfileFingerprint'

export type DshReloadGateOptions = {
    /** Profile directory to fingerprint (default: resolveDshProfileDir()). */
    profileDir?: string
    /** Home-level overlay to fingerprint (default: resolveDshHomePatchPath()). */
    homePatchPath?: string
    /** Resolve the effective child environment (including composed --patch arguments). */
    resolveEnv?: () => NodeJS.ProcessEnv
    /** Injectable fingerprint reader for tests. Null means an installation is in progress. */
    readFingerprint?: () => Promise<string | null>
    /** Injectable wait for tests (default: setTimeout). */
    wait?: (ms: number) => Promise<void>
}

/** How long a changed profile has to hold still before it counts as changed
 * (see DshReloadGate.needsReload). */
export const PROFILE_SETTLE_MS = 250
export const PROFILE_SETTLE_ROUNDS = 4

/**
 * Answers one question for the DSH launcher: must the dsh child be replaced
 * before the next message runs?
 *
 * The `dsh --profile acp` child reads its profile once, at startup: live
 * reload is disabled for ACP, so an edited model table or gateway route, a
 * newly installed plugin, a changed lockfile — none of it reaches a running
 * session until the process starts again. Rather than restarting every
 * session the moment a file changes (which interrupted idle sessions, fired
 * per edit instead of per use, and could land under a message the launcher
 * was already holding), the launcher asks this gate right before it
 * dispatches each message, with the batch in hand and inside its own loop:
 *
 *   1. the tracked files' content differs from what they held when the
 *      current child was started, or
 *   2. dsh itself said the child needs a restart — a completed
 *      plugin_manager change whose result is marked "restart-required" (see
 *      DshPluginToolTracker).
 *
 * So a reload only happens for a session that is about to be used, covers
 * every change made since that session's last start, and cannot race the
 * loop: nothing outside the loop restarts the child.
 */
export class DshReloadGate {
    private readonly read: () => Promise<string | null>
    private readonly wait: (ms: number) => Promise<void>
    private readonly tools = new DshPluginToolTracker()
    /** undefined before the first spawn; null for a spawn during a write. */
    private spawnedWith: string | null | undefined
    private restartRequested = false

    constructor(options: DshReloadGateOptions = {}) {
        this.read = options.readFingerprint ?? (() => readDshLaunchFingerprint(options.resolveEnv?.() ?? process.env, options))
        this.wait = options.wait ?? ((ms) => new Promise((resolve) => { setTimeout(resolve, ms) }))
    }

    /**
     * Call right before a dsh child is spawned: what is on disk at this
     * moment is what that child will load. Taken before the spawn rather
     * than after the handshake, so a change that lands while the child is
     * starting still counts as a change.
     */
    capture(): Promise<string | null> {
        return this.read()
    }

    async armBeforeSpawn(): Promise<void> {
        this.spawnedWith = await this.capture()
    }

    /**
     * Call once the newly spawned child is established: whatever the
     * previous child still had in flight must not count as a new change.
     */
    noteSpawned(fingerprint = this.spawnedWith): void {
        this.spawnedWith = fingerprint
        this.tools.reset()
        this.restartRequested = false
    }

    /** Feed every agent message from the backend stream; a completed
     * plugin_manager change that dsh marks "restart-required" asks for the
     * child to be replaced before the next message. */
    observeAgentMessage(message: AgentMessage): void {
        if (this.tools.observe(message)) {
            this.restartRequested = true
        }
    }

    /** True when the child must be replaced before the next message runs. */
    async needsReload(): Promise<boolean> {
        if (this.spawnedWith === undefined) return false
        let current = await this.capture()
        if (current === null) return false
        if (current === this.spawnedWith && !this.restartRequested) return false
        // Follow the actual package-manager lock, plus a stability check for
        // editors, file sync and installers that do not use that lock. If the
        // update is still going, keep serving turns on the existing process.
        for (let round = 0; round < PROFILE_SETTLE_ROUNDS; round++) {
            await this.wait(PROFILE_SETTLE_MS)
            const again = await this.capture()
            if (again === null) return false
            if (again === current) return again !== this.spawnedWith || this.restartRequested
            current = again
        }
        return false
    }
}
