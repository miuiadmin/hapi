import { z } from 'zod'

/**
 * Exact whitelist of Claude Code `settings.json` `env` keys managed by
 * hub-centralized agent model configuration.
 *
 * Security invariant: credential keys such as `ANTHROPIC_AUTH_TOKEN`,
 * `ANTHROPIC_API_KEY`, and `DEEPSEEK_API_KEY` are NEVER in this list and must
 * never be read, stored, transmitted, or modified by the model-config writer.
 */
export const CLAUDE_MANAGED_ENV_KEYS = [
    'ANTHROPIC_BASE_URL',
    'ANTHROPIC_MODEL',
    'CLAUDE_CODE_SUBAGENT_MODEL',
    'ANTHROPIC_DEFAULT_OPUS_MODEL',
    'ANTHROPIC_DEFAULT_OPUS_MODEL_NAME',
    'ANTHROPIC_DEFAULT_SONNET_MODEL',
    'ANTHROPIC_DEFAULT_SONNET_MODEL_NAME',
    'ANTHROPIC_DEFAULT_HAIKU_MODEL',
    'ANTHROPIC_DEFAULT_HAIKU_MODEL_NAME',
    'ANTHROPIC_DEFAULT_FABLE_MODEL',
    'ANTHROPIC_DEFAULT_FABLE_MODEL_NAME',
] as const

export type ClaudeManagedEnvKey = (typeof CLAUDE_MANAGED_ENV_KEYS)[number]

export const CLAUDE_MANAGED_ENV_KEY_SET: ReadonlySet<string> = new Set(CLAUDE_MANAGED_ENV_KEYS)

export const CLAUDE_ALIAS_FAMILIES = ['opus', 'sonnet', 'haiku', 'fable'] as const
export type ClaudeAliasFamily = (typeof CLAUDE_ALIAS_FAMILIES)[number]

export const CLAUDE_ALIAS_ENV_KEYS: Record<ClaudeAliasFamily, { model: ClaudeManagedEnvKey; name: ClaudeManagedEnvKey }> = {
    opus: {
        model: 'ANTHROPIC_DEFAULT_OPUS_MODEL',
        name: 'ANTHROPIC_DEFAULT_OPUS_MODEL_NAME',
    },
    sonnet: {
        model: 'ANTHROPIC_DEFAULT_SONNET_MODEL',
        name: 'ANTHROPIC_DEFAULT_SONNET_MODEL_NAME',
    },
    haiku: {
        model: 'ANTHROPIC_DEFAULT_HAIKU_MODEL',
        name: 'ANTHROPIC_DEFAULT_HAIKU_MODEL_NAME',
    },
    fable: {
        model: 'ANTHROPIC_DEFAULT_FABLE_MODEL',
        name: 'ANTHROPIC_DEFAULT_FABLE_MODEL_NAME',
    },
}

const optionalTrimmedString = (maxLength = 256) =>
    z.preprocess(
        (value) => {
            if (typeof value !== 'string') return value
            const trimmed = value.trim()
            return trimmed.length === 0 ? undefined : trimmed
        },
        z.string().min(1).max(maxLength).optional()
    )

const optionalHttpUrlString = z.preprocess(
    (value) => {
        if (typeof value !== 'string') return value
        const trimmed = value.trim()
        return trimmed.length === 0 ? undefined : trimmed
    },
    z.string()
        .max(2048)
        .refine((raw) => {
            try {
                const parsed = new URL(raw)
                if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return false
                // Never allow embedded userinfo credentials in hub-stored endpoints.
                if (parsed.username || parsed.password) return false
                return true
            } catch {
                return false
            }
        }, 'Must be a valid http(s) URL without embedded credentials')
        .optional()
)

export const ClaudeModelAliasConfigSchema = z.object({
    model: optionalTrimmedString(256),
    name: optionalTrimmedString(256),
})

export type ClaudeModelAliasConfig = z.infer<typeof ClaudeModelAliasConfigSchema>

export const ClaudeModelAliasesSchema = z.object({
    opus: ClaudeModelAliasConfigSchema.optional(),
    sonnet: ClaudeModelAliasConfigSchema.optional(),
    haiku: ClaudeModelAliasConfigSchema.optional(),
    fable: ClaudeModelAliasConfigSchema.optional(),
})

export type ClaudeModelAliases = z.infer<typeof ClaudeModelAliasesSchema>

export const ClaudeModelConfigSchema = z.object({
    baseUrl: optionalHttpUrlString,
    model: optionalTrimmedString(256),
    subagentModel: optionalTrimmedString(256),
    aliases: ClaudeModelAliasesSchema.optional(),
})

export type ClaudeModelConfig = z.infer<typeof ClaudeModelConfigSchema>

export const DshModelEntrySchema = z.object({
    id: z.string().trim().min(1).max(256),
    name: optionalTrimmedString(256),
    contextWindow: z.number().int().positive().max(100_000_000).optional(),
    maxTokens: z.number().int().positive().max(10_000_000).optional(),
    description: optionalTrimmedString(512),
})

export type DshModelEntry = z.infer<typeof DshModelEntrySchema>

export const DshModelConfigSchema = z.object({
    baseUrl: optionalHttpUrlString,
    defaultModel: optionalTrimmedString(256),
    models: z.array(DshModelEntrySchema).max(128).optional(),
})

export type DshModelConfig = z.infer<typeof DshModelConfigSchema>

export const AgentModelProfileSchema = z.object({
    claude: ClaudeModelConfigSchema.optional(),
    dsh: DshModelConfigSchema.optional(),
})

export type AgentModelProfile = z.infer<typeof AgentModelProfileSchema>

export const HubAgentModelConfigSchema = z.object({
    revision: z.number().int().min(1),
    updatedAt: z.number().int().min(0),
    defaults: AgentModelProfileSchema,
    machineOverrides: z.record(z.string().min(1).max(128), AgentModelProfileSchema).optional(),
})

export type HubAgentModelConfig = z.infer<typeof HubAgentModelConfigSchema>

export const UpdateAgentModelConfigRequestSchema = z.object({
    defaults: AgentModelProfileSchema,
    machineOverrides: z.record(z.string().min(1).max(128), AgentModelProfileSchema).optional(),
})

export type UpdateAgentModelConfigRequest = z.infer<typeof UpdateAgentModelConfigRequestSchema>

export const AgentModelConfigFlavorSchema = z.enum(['claude', 'dsh'])
export type AgentModelConfigFlavor = z.infer<typeof AgentModelConfigFlavorSchema>

export const AgentModelFlavorStateSchema = z.enum(['inert', 'synced', 'drifted', 'conflict', 'error'])
export type AgentModelFlavorState = z.infer<typeof AgentModelFlavorStateSchema>

export const AgentModelFlavorApplyResultSchema = z.object({
    flavor: AgentModelConfigFlavorSchema,
    state: AgentModelFlavorStateSchema,
    changedKeys: z.array(z.string().max(128)).max(64),
    files: z.array(z.string().max(1024)).max(16),
    backupPath: z.string().max(1024).optional(),
    envConflicts: z.array(z.string().max(128)).max(32).optional(),
    driftedKeys: z.array(z.string().max(128)).max(32).optional(),
    credentialChanged: z.boolean().optional(),
    error: z.string().max(500).optional(),
})

export type AgentModelFlavorApplyResult = z.infer<typeof AgentModelFlavorApplyResultSchema>

export const ApplyAgentModelConfigRequestSchema = z.object({
    revision: z.number().int().min(1),
    profile: AgentModelProfileSchema,
    dryRun: z.boolean().optional(),
    force: z.boolean().optional(),
})

export type ApplyAgentModelConfigRequest = z.infer<typeof ApplyAgentModelConfigRequestSchema>

export const ApplyAgentModelConfigResponseSchema = z.object({
    ok: z.boolean(),
    revision: z.number().int().min(1),
    dryRun: z.boolean().optional(),
    appliedAt: z.number().int().min(0),
    flavors: z.partialRecord(AgentModelConfigFlavorSchema, AgentModelFlavorApplyResultSchema),
    error: z.string().max(500).optional(),
})

export type ApplyAgentModelConfigResponse = z.infer<typeof ApplyAgentModelConfigResponseSchema>

export const MachineAgentModelConfigFlavorReportSchema = z.object({
    state: AgentModelFlavorStateSchema,
    driftedKeys: z.array(z.string().max(128)).max(32).optional(),
    envConflicts: z.array(z.string().max(128)).max(32).optional(),
    credentialChanged: z.boolean().optional(),
    error: z.string().max(500).optional(),
})

export type MachineAgentModelConfigFlavorReport = z.infer<typeof MachineAgentModelConfigFlavorReportSchema>

export const MachineAgentModelConfigReportSchema = z.object({
    revision: z.number().int().min(0),
    appliedAt: z.number().int().min(0).optional(),
    flavors: z.partialRecord(AgentModelConfigFlavorSchema, MachineAgentModelConfigFlavorReportSchema),
})

export type MachineAgentModelConfigReport = z.infer<typeof MachineAgentModelConfigReportSchema>

export const MachineModelConfigSyncStateSchema = z.enum([
    'inert',
    'synced',
    'drifted',
    'conflict',
    'error',
    'pending',
    'offline',
    'needs-upgrade',
])

export type MachineModelConfigSyncState = z.infer<typeof MachineModelConfigSyncStateSchema>

export const AgentModelConfigMachineStatusSchema = z.object({
    machineId: z.string(),
    name: z.string(),
    host: z.string().optional(),
    platform: z.string().optional(),
    online: z.boolean(),
    capable: z.boolean(),
    state: MachineModelConfigSyncStateSchema,
    appliedRevision: z.number().int().min(0).nullable(),
    targetRevision: z.number().int().min(1).nullable(),
    lastSyncAt: z.number().int().min(0).nullable(),
    lastError: z.string().max(500).nullable(),
    flavors: z.partialRecord(AgentModelConfigFlavorSchema, MachineAgentModelConfigFlavorReportSchema),
})

export type AgentModelConfigMachineStatus = z.infer<typeof AgentModelConfigMachineStatusSchema>

export const AgentModelConfigStatusResponseSchema = z.object({
    config: HubAgentModelConfigSchema.nullable(),
    machines: z.array(AgentModelConfigMachineStatusSchema),
})

export type AgentModelConfigStatusResponse = z.infer<typeof AgentModelConfigStatusResponseSchema>

export const ReapplyAgentModelConfigResponseSchema = z.object({
    machine: AgentModelConfigMachineStatusSchema,
    applyResult: ApplyAgentModelConfigResponseSchema,
})

export type ReapplyAgentModelConfigResponse = z.infer<typeof ReapplyAgentModelConfigResponseSchema>

function normalizeClaudeAlias(alias: ClaudeModelAliasConfig | undefined): ClaudeModelAliasConfig | undefined {
    if (!alias) return undefined
    const next: ClaudeModelAliasConfig = {}
    if (alias.model) next.model = alias.model
    if (alias.name) next.name = alias.name
    return Object.keys(next).length > 0 ? next : undefined
}

export function normalizeClaudeModelConfig(config: ClaudeModelConfig | undefined): ClaudeModelConfig | undefined {
    if (!config) return undefined
    const next: ClaudeModelConfig = {}
    if (config.baseUrl) next.baseUrl = config.baseUrl
    if (config.model) next.model = config.model
    if (config.subagentModel) next.subagentModel = config.subagentModel
    if (config.aliases) {
        const aliases: ClaudeModelAliases = {}
        for (const family of CLAUDE_ALIAS_FAMILIES) {
            const normalized = normalizeClaudeAlias(config.aliases[family])
            if (normalized) {
                aliases[family] = normalized
            }
        }
        if (Object.keys(aliases).length > 0) {
            next.aliases = aliases
        }
    }
    return Object.keys(next).length > 0 ? next : undefined
}

export function normalizeDshModelConfig(config: DshModelConfig | undefined): DshModelConfig | undefined {
    if (!config) return undefined
    const next: DshModelConfig = {}
    if (config.baseUrl) next.baseUrl = config.baseUrl
    if (config.defaultModel) next.defaultModel = config.defaultModel
    if (config.models && config.models.length > 0) {
        next.models = config.models.map((entry) => ({
            id: entry.id,
            ...(entry.name ? { name: entry.name } : {}),
            ...(entry.contextWindow !== undefined ? { contextWindow: entry.contextWindow } : {}),
            ...(entry.maxTokens !== undefined ? { maxTokens: entry.maxTokens } : {}),
            ...(entry.description ? { description: entry.description } : {}),
        }))
    }
    return Object.keys(next).length > 0 ? next : undefined
}

export function normalizeAgentModelProfile(profile: AgentModelProfile | undefined): AgentModelProfile {
    if (!profile) return {}
    const claude = normalizeClaudeModelConfig(profile.claude)
    const dsh = normalizeDshModelConfig(profile.dsh)
    return {
        ...(claude ? { claude } : {}),
        ...(dsh ? { dsh } : {}),
    }
}

function mergeClaudeConfig(
    base: ClaudeModelConfig | undefined,
    override: ClaudeModelConfig | undefined
): ClaudeModelConfig | undefined {
    if (!base && !override) return undefined
    if (!override) return normalizeClaudeModelConfig(base)
    if (!base) return normalizeClaudeModelConfig(override)

    const mergedAliases: ClaudeModelAliases = {}
    for (const family of CLAUDE_ALIAS_FAMILIES) {
        const baseAlias = base.aliases?.[family]
        const overrideAlias = override.aliases?.[family]
        const merged = normalizeClaudeAlias({
            model: overrideAlias?.model ?? baseAlias?.model,
            name: overrideAlias?.name ?? baseAlias?.name,
        })
        if (merged) {
            mergedAliases[family] = merged
        }
    }

    return normalizeClaudeModelConfig({
        baseUrl: override.baseUrl ?? base.baseUrl,
        model: override.model ?? base.model,
        subagentModel: override.subagentModel ?? base.subagentModel,
        aliases: Object.keys(mergedAliases).length > 0 ? mergedAliases : undefined,
    })
}

function mergeDshConfig(
    base: DshModelConfig | undefined,
    override: DshModelConfig | undefined
): DshModelConfig | undefined {
    if (!base && !override) return undefined
    if (!override) return normalizeDshModelConfig(base)
    if (!base) return normalizeDshModelConfig(override)
    return normalizeDshModelConfig({
        baseUrl: override.baseUrl ?? base.baseUrl,
        defaultModel: override.defaultModel ?? base.defaultModel,
        models: override.models ?? base.models,
    })
}

/**
 * Resolve the effective model configuration profile for a specific machine by
 * merging `config.defaults` with `config.machineOverrides?.[machineId]`.
 */
export function resolveEffectiveProfile(
    config: Pick<HubAgentModelConfig, 'defaults' | 'machineOverrides'>,
    machineId: string
): AgentModelProfile {
    const override = config.machineOverrides?.[machineId]
    const claude = mergeClaudeConfig(config.defaults.claude, override?.claude)
    const dsh = mergeDshConfig(config.defaults.dsh, override?.dsh)
    return {
        ...(claude ? { claude } : {}),
        ...(dsh ? { dsh } : {}),
    }
}

/**
 * Project a ClaudeModelConfig onto the managed subset of `~/.claude/settings.json`'s
 * `env` object. Unset fields are omitted (never emitted as `null` or empty string).
 */
export function claudeConfigToManagedEnv(
    config: ClaudeModelConfig | undefined
): Partial<Record<ClaudeManagedEnvKey, string>> {
    const normalized = normalizeClaudeModelConfig(config)
    if (!normalized) return {}
    const env: Partial<Record<ClaudeManagedEnvKey, string>> = {}
    if (normalized.baseUrl) env.ANTHROPIC_BASE_URL = normalized.baseUrl
    if (normalized.model) env.ANTHROPIC_MODEL = normalized.model
    if (normalized.subagentModel) env.CLAUDE_CODE_SUBAGENT_MODEL = normalized.subagentModel
    if (normalized.aliases) {
        for (const family of CLAUDE_ALIAS_FAMILIES) {
            const alias = normalized.aliases[family]
            if (!alias) continue
            const keys = CLAUDE_ALIAS_ENV_KEYS[family]
            if (alias.model) env[keys.model] = alias.model
            if (alias.name) env[keys.name] = alias.name
        }
    }
    return env
}
