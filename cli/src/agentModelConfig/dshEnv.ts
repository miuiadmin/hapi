import { existsSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { resolveDshLaunch } from './dshConfig'

/** Where the DSH overlay lives under the runner's state directory. */
export function managedDshOverlayPath(baseDir: string): string {
    return join(baseDir, 'dsh-overlay.yml')
}

/**
 * The environment dsh is started in. When the runner has written a hub
 * overlay, the launch arguments get `--patch <overlay>` appended; everything
 * else is the same. The overlay is looked up on disk at every start, so a
 * session's own process (which inherits the runner's environment, not its
 * memory) sees it too, and a removed overlay stops being used at once.
 *
 * The environment the runner itself runs in is never changed: no
 * `DEEPSEEK_*` variable is added, removed or replaced here.
 */
export function withDshManagedModelConfigEnv(
    baseEnv: NodeJS.ProcessEnv,
    overlayPath: string
): NodeJS.ProcessEnv {
    let overlayPresent = false
    try {
        overlayPresent = existsSync(overlayPath) && statSync(overlayPath).isFile()
    } catch {
        overlayPresent = false
    }
    if (!overlayPresent) return baseEnv
    const launch = resolveDshLaunch(baseEnv)
    if (!launch.supported) return baseEnv
    return {
        ...baseEnv,
        HAPI_DSH_ACP_ARGS_JSON: JSON.stringify([...launch.args, '--patch', overlayPath]),
    }
}
