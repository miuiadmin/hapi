import { randomUUID } from 'node:crypto'
import { chmod, mkdir, readFile, rename, unlink, writeFile } from 'node:fs/promises'
import { dirname, join } from 'node:path'
import {
    CLAUDE_LAUNCH_ENV_KEY_SET,
    SessionLaunchPlanSchema,
    type SessionLaunchPlan,
} from '@hapi/protocol/modelCatalog'
import { configuration } from '@/configuration'
import { logger } from '@/ui/logger'
import type { DshModelEntry } from '@hapi/protocol/agentModelConfig'
import { DSH_PLUGIN_IDS, serializeDshOverlay } from './dshConfig'

export const HAPI_MODEL_LAUNCH_ENV = 'HAPI_MODEL_LAUNCH'

export type CatalogDshRoute = NonNullable<SessionLaunchPlan['dsh']>['routes'][number]

/**
 * Read the hub's session launch plan from the wrapper's environment, validate
 * it, and immediately delete the variable so child processes never inherit the
 * serialized secret payload.
 */
export function readSessionLaunchFromEnv(env: NodeJS.ProcessEnv = process.env): SessionLaunchPlan | null {
    const raw = env[HAPI_MODEL_LAUNCH_ENV]
    delete env[HAPI_MODEL_LAUNCH_ENV]
    if (typeof raw !== 'string' || raw.trim().length === 0) {
        return null
    }
    let parsedJson: unknown
    try {
        parsedJson = JSON.parse(raw)
    } catch {
        logger.debug('[model-launch] Ignoring unparseable HAPI_MODEL_LAUNCH payload')
        return null
    }
    const parsed = SessionLaunchPlanSchema.safeParse(parsedJson)
    if (!parsed.success) {
        logger.debug('[model-launch] Ignoring invalid HAPI_MODEL_LAUNCH payload')
        return null
    }
    return parsed.data
}

/**
 * Keep only whitelisted Claude launch environment keys from a launch plan so
 * an unexpected key can never overwrite unrelated wrapper/agent settings.
 * Empty strings are kept intentionally: they blank conflicting keys from
 * `~/.claude/settings.json` when merged via `--settings`.
 */
export function filterClaudeLaunchEnv(env: Record<string, string>): Record<string, string> {
    const filtered: Record<string, string> = {}
    for (const [key, value] of Object.entries(env)) {
        if (CLAUDE_LAUNCH_ENV_KEY_SET.has(key) && typeof value === 'string') {
            filtered[key] = value
        }
    }
    return filtered
}

/** What the hub says the machine's own dsh route lists: its configuration as the machine has it, with every model of the catalog. */
export type CatalogDshOwn = NonNullable<SessionLaunchPlan['dsh']>['own']

/** Where the shared model catalog DSH route overlay lives under the runner state dir. */
export function catalogDshOverlayPath(baseDir: string = join(configuration.happyHomeDir, 'agent-model-config')): string {
    return join(baseDir, 'catalog-dsh-overlay.yml')
}

/** Per-session private 0600 DSH overlay path (deleted on wrapper exit so concurrent sessions never collide). */
export function perSessionCatalogDshOverlayPath(
    tmpBaseDir: string = join(configuration.happyHomeDir, 'tmp', 'dsh-overlays')
): string {
    return join(tmpBaseDir, `dsh-catalog-${process.pid}-${randomUUID().slice(0, 8)}.yml`)
}

/** Best-effort removal of a per-session catalog DSH overlay file on wrapper exit. */
export async function cleanupCatalogDshOverlay(overlayPath: string | null | undefined): Promise<void> {
    if (!overlayPath) return
    await unlink(overlayPath).catch(() => undefined)
}

/** Modalities accepted by DSH's `llm-pi-ai` plugin (passing e.g. `pdf` invalidates the entire block). */
const DSH_PI_AI_INPUT_MODALITIES: ReadonlySet<string> = new Set(['text', 'image'])

function dshOwnEntryOf(entry: DshModelEntry): Record<string, unknown> {
    const copy: Record<string, unknown> = { id: entry.id }
    if (entry.name !== undefined) copy.name = entry.name
    if (entry.description !== undefined) copy.description = entry.description
    if (entry.contextWindow !== undefined) copy.contextWindow = entry.contextWindow
    if (entry.maxTokens !== undefined) copy.maxTokens = entry.maxTokens
    if (entry.imagePixelBudget !== undefined) copy.imagePixelBudget = entry.imagePixelBudget
    if (entry.imageMaxBytes !== undefined) copy.imageMaxBytes = entry.imageMaxBytes
    if (entry.systemPromptUpdate !== undefined) copy.systemPromptUpdate = entry.systemPromptUpdate
    if (entry.toolUpdate !== undefined) copy.toolUpdate = entry.toolUpdate
    if (entry.inputModalities && entry.inputModalities.length > 0) {
        copy.inputModalities = entry.inputModalities
    }
    return copy
}

function dshPiAiEntryOf(entry: DshModelEntry): Record<string, unknown> {
    const copy: Record<string, unknown> = { id: entry.id }
    if (entry.name !== undefined) copy.name = entry.name
    if (entry.contextWindow !== undefined) copy.contextWindow = entry.contextWindow
    if (entry.maxTokens !== undefined) copy.maxTokens = entry.maxTokens
    if (entry.inputModalities && entry.inputModalities.length > 0) {
        const sanitized = entry.inputModalities.filter(
            (modality): modality is string => typeof modality === 'string' && DSH_PI_AI_INPUT_MODALITIES.has(modality)
        )
        if (sanitized.length > 0) {
            copy.input = sanitized
        }
    }
    return copy
}

/**
 * Serialize the catalog's DSH overlay: the machine's own route with the
 * catalog's models (its configuration repeated, since a patch replaces it
 * whole) and the extra gateways as one `llm-pi-ai` entry. Only environment
 * variable names (`apiKeyEnv`) appear in the file; secret key values are
 * never written to disk.
 */
export function buildCatalogDshOverlayYaml(routes: readonly CatalogDshRoute[], own?: CatalogDshOwn): string {
    const providers: Record<string, Record<string, unknown>> = {}
    for (const route of routes) {
        providers[route.route] = {
            displayName: route.displayName,
            api: 'anthropic-messages',
            baseURL: route.baseUrl,
            apiKeyEnv: route.apiKeyEnv,
            models: route.models.map(dshPiAiEntryOf),
        }
    }
    const entries: Parameters<typeof serializeDshOverlay>[0] = []
    // Own route first: the machine's overlays are applied before this file, so
    // this row is the last word on the machine's own route.
    if (own) {
        entries.push({ id: DSH_PLUGIN_IDS.llm, config: { ...own.config, models: own.models.map(dshOwnEntryOf) } })
    }
    if (routes.length > 0 || !own) {
        entries.push({ id: DSH_PLUGIN_IDS.piAi, config: { providers } })
    }
    return serializeDshOverlay(entries) + '\n'
}

/** An error that names only the operation and the OS error code, never file contents. */
function overlayWriteError(what: 'read' | 'write', error: unknown): Error {
    const code = (error as NodeJS.ErrnoException | null)?.code
    return new Error(`Could not ${what} DSH catalog overlay${typeof code === 'string' ? ` (${code})` : ''}`)
}

/**
 * Atomically write the non-secret DSH catalog route overlay (0600, skipping
 * the write when the content is already identical).
 */
export async function writeCatalogDshOverlay(
    routes: readonly CatalogDshRoute[],
    options: { overlayPath?: string; baseDir?: string; own?: CatalogDshOwn } = {}
): Promise<{ path: string; changed: boolean }> {
    const targetPath = options.overlayPath ?? catalogDshOverlayPath(options.baseDir)
    const nextText = buildCatalogDshOverlayYaml(routes, options.own)

    try {
        const existingText = await readFile(targetPath, 'utf8')
        if (existingText === nextText) {
            return { path: targetPath, changed: false }
        }
    } catch (error) {
        if ((error as NodeJS.ErrnoException)?.code !== 'ENOENT') {
            throw overlayWriteError('read', error)
        }
    }

    const dir = dirname(targetPath)
    const tmpPath = `${targetPath}.tmp-${randomUUID()}`
    try {
        await mkdir(dir, { recursive: true, mode: 0o700 })
        await writeFile(tmpPath, nextText, { encoding: 'utf8', mode: 0o600 })
        await chmod(tmpPath, 0o600)
        await rename(tmpPath, targetPath)
    } catch (error) {
        await unlink(tmpPath).catch(() => undefined)
        throw overlayWriteError('write', error)
    }

    return { path: targetPath, changed: true }
}

/** Populate each catalog DSH route's dedicated key environment variable. */
export function applyCatalogRouteKeysToEnv(
    routes: readonly CatalogDshRoute[],
    env: NodeJS.ProcessEnv = process.env
): void {
    for (const route of routes) {
        env[route.apiKeyEnv] = route.apiKey
    }
}
