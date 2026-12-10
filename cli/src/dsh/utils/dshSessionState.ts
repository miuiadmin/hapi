import { readFile } from 'node:fs/promises'
import { join } from 'node:path'
import { resolveDshHome } from './dshSessionLog'

/** The provider and the model a dsh session was last run on, as dsh keeps them. */
export type DshLastUsedModel = { provider: string; model: string }

/**
 * Read dsh's own record of what a session last ran on. Its project cache
 * (`storages/session_projcache/sessions/<id>.json`) keeps
 * `modelSelection.lastUsed` (`{ provider, model }`), and `session/resume`
 * opens the session on that provider, by name: one the route table does not
 * define, and the session does not open at all ("no adapter registered for
 * provider …" — 2026-12-09, live; and 2026-12-10 for two sessions the hub
 * had just opened again). dsh's files are read here, never written; one that
 * is not there, or not as expected, says nothing.
 */
export async function readDshLastUsedModel(
    dshSessionId: string,
    env: NodeJS.ProcessEnv = process.env,
    home?: string
): Promise<DshLastUsedModel | null> {
    if (!/^[A-Za-z0-9_-]+$/.test(dshSessionId)) return null
    const path = join(resolveDshHome(env, home), 'storages', 'session_projcache', 'sessions', `${dshSessionId}.json`)
    try {
        const parsed: unknown = JSON.parse(await readFile(path, 'utf8'))
        const lastUsed = (parsed as { record?: { rows?: { modelSelection?: { val?: { lastUsed?: unknown } } } } } | null)
            ?.record?.rows?.modelSelection?.val?.lastUsed
        if (typeof lastUsed !== 'object' || lastUsed === null) return null
        const { provider, model } = lastUsed as { provider?: unknown; model?: unknown }
        if (typeof provider !== 'string' || provider.length === 0 || typeof model !== 'string' || model.length === 0) return null
        return { provider, model }
    } catch {
        return null
    }
}
