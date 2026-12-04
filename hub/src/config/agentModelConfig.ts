import {
    HubAgentModelConfigSchema,
    UpdateAgentModelConfigRequestSchema,
    normalizeAgentModelProfile,
    normalizeAgentModelProfileOverride,
    type AgentModelProfile,
    type HubAgentModelConfig,
    type UpdateAgentModelConfigRequest,
} from '@hapi/protocol/agentModelConfig'
import {
    getSettingsFile,
    readSettingsOrThrow,
    readSettingsOrThrowCached,
    updateSettings,
    type Settings,
} from './settings'

export function readAgentModelConfigFromSettings(settings: Settings): HubAgentModelConfig | null {
    if (settings.agentModelConfig === undefined) {
        return null
    }
    const parsed = HubAgentModelConfigSchema.safeParse(settings.agentModelConfig)
    return parsed.success ? parsed.data : null
}

/**
 * Cached read for hot paths (heartbeat / ready-hook / GET). Returns null when
 * never configured or when the stored blob fails schema validation.
 */
export async function readAgentModelConfig(dataDir: string): Promise<HubAgentModelConfig | null> {
    const settings = await readSettingsOrThrowCached(getSettingsFile(dataDir))
    return readAgentModelConfigFromSettings(settings)
}

/** Authoritative disk read (bypasses the read cache). */
export async function readAgentModelConfigStrict(dataDir: string): Promise<HubAgentModelConfig | null> {
    const settings = await readSettingsOrThrow(getSettingsFile(dataDir))
    return readAgentModelConfigFromSettings(settings)
}

/**
 * The stored form of what the owner sent: trimmed, empty fields dropped,
 * overrides that name no flavor dropped, a flavor an override does name kept
 * even when every field in it is blank (blank means "not set on this
 * machine"). Saving and previewing both go through it, so a preview shows
 * what the save would do.
 */
export function normalizeAgentModelConfigInput(input: UpdateAgentModelConfigRequest): {
    defaults: AgentModelProfile
    machineOverrides: Record<string, AgentModelProfile> | undefined
} {
    const parsed = UpdateAgentModelConfigRequestSchema.parse(input)
    return {
        defaults: normalizeAgentModelProfile(parsed.defaults),
        machineOverrides: normalizeOverrides(parsed.machineOverrides),
    }
}

function normalizeOverrides(
    raw: Record<string, AgentModelProfile> | undefined
): Record<string, AgentModelProfile> | undefined {
    if (!raw) return undefined
    const next: Record<string, AgentModelProfile> = {}
    for (const [machineId, profile] of Object.entries(raw)) {
        const trimmedId = machineId.trim()
        if (!trimmedId) continue
        const normalized = normalizeAgentModelProfileOverride(profile)
        if (normalized.claude !== undefined || normalized.dsh !== undefined) {
            next[trimmedId] = normalized
        }
    }
    return Object.keys(next).length > 0 ? next : undefined
}

/**
 * Persist a new hub-centralized agent model configuration, monotonically
 * bumping `revision` under `updateSettings`'s cross-process file lock.
 */
export async function writeAgentModelConfig(
    dataDir: string,
    input: UpdateAgentModelConfigRequest,
    now: () => number = Date.now
): Promise<HubAgentModelConfig> {
    const { defaults, machineOverrides } = normalizeAgentModelConfigInput(input)

    return updateSettings(getSettingsFile(dataDir), (current) => {
        const existing = readAgentModelConfigFromSettings(current)
        const nextConfig: HubAgentModelConfig = HubAgentModelConfigSchema.parse({
            revision: (existing?.revision ?? 0) + 1,
            updatedAt: now(),
            defaults,
            ...(machineOverrides ? { machineOverrides } : {}),
        })
        const settings: Settings = {
            ...current,
            agentModelConfig: nextConfig,
        }
        return {
            settings,
            result: nextConfig,
        }
    })
}
