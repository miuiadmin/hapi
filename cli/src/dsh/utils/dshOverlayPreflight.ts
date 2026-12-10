import { readFile } from 'node:fs/promises'
import { parse } from 'yaml'
import { parseDshModelValue, sourceIdOfCatalogRoute } from '@hapi/protocol/modelCatalog'
import { DSH_PLUGIN_IDS } from '@/agentModelConfig/dshConfig'

export interface CatalogOverlayInfo {
    hasPiAi: boolean
    hasLlm: boolean
    piAiProviders: Map<string, { apiKeyEnv?: string }>
}

function isPlainRecord(value: unknown): value is Record<string, unknown> {
    return value !== null && typeof value === 'object' && !Array.isArray(value)
}

/**
 * Parse a generated catalog DSH overlay (`--patch` YAML list) and summarize
 * which plugins and `llm-pi-ai` providers it replaces.
 */
export async function readCatalogOverlayInfo(overlayPath: string): Promise<CatalogOverlayInfo> {
    let raw: string
    try {
        raw = await readFile(overlayPath, 'utf8')
    } catch (error) {
        const message = error instanceof Error ? error.message : String(error)
        throw new Error(`Catalog DSH overlay is unreadable (${message})`)
    }
    let parsed: unknown
    try {
        parsed = parse(raw)
    } catch (error) {
        const message = error instanceof Error ? error.message : String(error)
        throw new Error(`Catalog DSH overlay is malformed YAML (${message})`)
    }
    if (!Array.isArray(parsed)) {
        throw new Error('Catalog DSH overlay must be a YAML plugin patch list')
    }
    let hasPiAi = false
    let hasLlm = false
    const piAiProviders = new Map<string, { apiKeyEnv?: string }>()
    for (const entry of parsed) {
        if (!isPlainRecord(entry) || typeof entry.id !== 'string' || !entry.id) {
            throw new Error('Catalog DSH overlay contains an invalid plugin patch entry')
        }
        if (entry.id === DSH_PLUGIN_IDS.llm) {
            hasLlm = true
            continue
        }
        if (entry.id === DSH_PLUGIN_IDS.piAi) {
            hasPiAi = true
            if (entry.config !== undefined) {
                if (!isPlainRecord(entry.config)) {
                    throw new Error('Catalog DSH overlay llm-pi-ai config must be a mapping')
                }
                const providers = entry.config.providers
                if (providers !== undefined) {
                    if (!isPlainRecord(providers)) {
                        throw new Error('Catalog DSH overlay llm-pi-ai providers must be a mapping')
                    }
                    for (const [routeName, providerConfig] of Object.entries(providers)) {
                        if (!isPlainRecord(providerConfig)) {
                            throw new Error(`Catalog DSH overlay provider "${routeName}" must be a mapping`)
                        }
                        const apiKeyEnv = typeof providerConfig.apiKeyEnv === 'string' && providerConfig.apiKeyEnv.trim()
                            ? providerConfig.apiKeyEnv.trim()
                            : undefined
                        piAiProviders.set(routeName, { apiKeyEnv })
                    }
                }
            }
        }
    }
    return { hasPiAi, hasLlm, piAiProviders }
}

/**
 * Validate a pending catalog DSH overlay BEFORE closing the running DSH child:
 * - ensures the overlay file exists and parses cleanly;
 * - if the overlay replaces `llm-pi-ai` and the live session is currently on a
 *   `llm-pi-ai` route (either a `hapi-*` catalog route or a route that was in
 *   the launched overlay's `llm-pi-ai` table), verifies that route is still
 *   present and its `apiKeyEnv` (when declared) is populated in `env`.
 *
 * Throwing here prevents tearing down a working session only for the replacement
 * `dsh` process to exit immediately with `no adapter registered for provider`.
 */
export async function preflightCatalogOverlayBeforeHandoff(params: {
    targetOverlayPath: string | null
    launchedPiAiRoutes: ReadonlySet<string>
    activeModel: string | null
    env: NodeJS.ProcessEnv
}): Promise<CatalogOverlayInfo | null> {
    if (!params.targetOverlayPath) return null
    const info = await readCatalogOverlayInfo(params.targetOverlayPath)
    if (!info.hasPiAi) return info

    const parsedModel = params.activeModel ? parseDshModelValue(params.activeModel) : null
    const activeRoute = parsedModel?.route ?? null
    if (!activeRoute) return info

    const isKnownPiAiRoute = sourceIdOfCatalogRoute(activeRoute) !== null || params.launchedPiAiRoutes.has(activeRoute)
    if (!isKnownPiAiRoute) return info

    const provider = info.piAiProviders.get(activeRoute)
    if (!provider) {
        throw new Error(`Updated DSH route table omits active provider "${activeRoute}"`)
    }
    if (provider.apiKeyEnv && !params.env[provider.apiKeyEnv]) {
        throw new Error(`Missing credential environment variable "${provider.apiKeyEnv}" for active provider "${activeRoute}"`)
    }
    return info
}
