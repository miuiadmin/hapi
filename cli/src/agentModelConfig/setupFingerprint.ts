import { createHash } from 'node:crypto'
import { stat } from 'node:fs/promises'
import { join } from 'node:path'
import { getClaudeSettingsPath } from '@/claude/utils/claudeSettings'
import { envWithoutSecrets, resolveDshHome, resolveDshLaunch } from './dshConfig'

/**
 * Of the files that hold what a machine uses for Claude Code and dsh, as they
 * are: a fingerprint the runner sends with what it reports about itself and
 * then with every heartbeat. When it changes (another tool such as cc-switch
 * rewrote the dsh profile, or the owner edited Claude Code's settings), the hub
 * reads the machine again. Only sizes and modification times are read here,
 * never a file's contents.
 */

export type SetupFingerprintDeps = {
    claudeSettingsPath?: string
    dshHome?: string
    env?: NodeJS.ProcessEnv
}

/** The files that hold the machine's own setup. Paths that cannot be named are left out. */
export function setupFiles(deps: SetupFingerprintDeps = {}): string[] {
    const env = deps.env ?? process.env
    const files: string[] = []
    try {
        const claude = deps.claudeSettingsPath
            ?? (deps.env?.CLAUDE_CONFIG_DIR
                ? getClaudeSettingsPath(deps.env)
                : (process.env.VITEST ? undefined : getClaudeSettingsPath(env)))
        if (claude) files.push(claude)
    } catch {
        // no Claude Code settings can be named here: nothing to watch
    }
    try {
        const dshHome = deps.dshHome ?? (process.env.VITEST ? undefined : resolveDshHome(env))
        if (dshHome) {
            let profile = 'acp'
            try {
                const launch = resolveDshLaunch(envWithoutSecrets(env))
                if (launch.supported) profile = launch.profile
            } catch {
                // dsh's launch cannot be resolved here: the default profile's files are watched
            }
            const home = join(dshHome, 'profiles', profile)
            files.push(join(home, 'cordis.patch.yml'), join(dshHome, 'cordis.patch.yml'), join(dshHome, '.credentials.yaml'), join(home, 'cordis.yml'))
        }
    } catch {
        // no dsh home can be named here: nothing to watch
    }
    return files
}

/** sha256 over each file's size and modification time (or its absence). */
export async function computeSetupFingerprint(files: readonly string[]): Promise<string> {
    const parts: string[] = []
    for (const file of files) {
        try {
            const info = await stat(file)
            parts.push(`${file}|${info.size}|${Math.floor(info.mtimeMs)}`)
        } catch {
            parts.push(`${file}|absent`)
        }
    }
    return createHash('sha256').update(parts.join('\n')).digest('hex')
}

let current: string | undefined

/** The fingerprint as computed most recently in the background; `undefined` until the first computation finished. */
export function currentSetupFingerprint(): string | undefined {
    return current
}

/**
 * Recompute the fingerprint in the background every `intervalMs` and keep the
 * last value for the heartbeat, which must not wait on the disk. Returns a stop function.
 */
export function startSetupFingerprintWatcher(files: readonly string[], intervalMs = 30_000): () => void {
    const tick = async (): Promise<void> => {
        try {
            current = await computeSetupFingerprint(files)
        } catch {
            // kept as it was: the next tick tries again
        }
    }
    void tick()
    const timer = setInterval(() => void tick(), intervalMs)
    timer.unref()
    return () => clearInterval(timer)
}

/** For tests: forget the value the watcher computed. */
export function resetSetupFingerprintForTests(): void {
    current = undefined
}
