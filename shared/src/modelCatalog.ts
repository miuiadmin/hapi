import { z } from 'zod'
import { DshModelEntrySchema } from './agentModelConfig'

/**
 * One model list for every machine.
 *
 * The hub keeps a catalog of gateways ("sources": an address and, per agent,
 * a key) and of the models each offers. Every session is provisioned from it
 * when it starts and when its model is switched: Claude Code through the
 * settings file it is started with, dsh through extra routes in its launch
 * arguments and one environment variable per route. The pickers in the
 * conversation then offer the same list on every machine, with the models a
 * machine cannot reach shown but greyed out.
 *
 * API keys live in the catalog and travel only inside the hub-to-runner
 * payloads marked SECRET below. Every other schema here never carries one.
 *
 * This module must stay importable from the web app: no Node built-ins here.
 */

export const MODEL_SOURCE_ID_PATTERN = /^src_[a-z0-9]{8}$/
export const MODEL_CATALOG_ID_PATTERN = /^m_[a-z0-9]{8}$/
/** A route of the dsh `llm-pi-ai` plugin that stands for one catalog source. */
export const CATALOG_DSH_ROUTE_PATTERN = /^hapi-[a-z0-9]{8}$/
export const CATALOG_DSH_KEY_ENV_PATTERN = /^HAPI_DSH_KEY_[a-z0-9]{8}$/

export type ModelCatalogAgent = 'claude' | 'dsh'
export const MODEL_CATALOG_AGENTS: readonly ModelCatalogAgent[] = ['claude', 'dsh']

/** The wire protocols dsh's `llm-pi-ai` plugin speaks: a route's `api`. */
export const DSH_PROTOCOLS = ['anthropic-messages', 'openai-responses', 'openai-completions', 'google-generative-ai'] as const
export const DshProtocolSchema = z.enum(DSH_PROTOCOLS)
export type DshProtocol = z.infer<typeof DshProtocolSchema>
export const DSH_DEFAULT_PROTOCOL: DshProtocol = 'anthropic-messages'

export const ModelCatalogAgentSchema = z.enum(['claude', 'dsh'])

/**
 * What a machine itself holds for an agent, as the runner reports it.
 * `routes`: dsh routes of the machine's own (`llm-pi-ai`) that the hub can repeat as they are.
 */
export const ModelCatalogAgentStatusSchema = z.enum(['managed', 'routes', 'legacy', 'unconfigured', 'unsupported'])
export type ModelCatalogAgentStatus = z.infer<typeof ModelCatalogAgentStatusSchema>

const trimmedString = (maxLength: number) => z.string().trim().min(1).max(maxLength)

const optionalTrimmedString = (maxLength = 256) =>
    z.preprocess(
        (value) => {
            if (typeof value !== 'string') return value
            const trimmed = value.trim()
            return trimmed.length === 0 ? undefined : trimmed
        },
        z.string().min(1).max(maxLength).optional()
    )

/** An http(s) URL without embedded credentials: the root the agent appends `/v1/...` to. */
export const gatewayUrl = z.string().trim().min(1).max(2048).refine((raw) => {
    try {
        const parsed = new URL(raw)
        if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return false
        if (parsed.username || parsed.password) return false
        return true
    } catch {
        return false
    }
}, 'Must be a valid http(s) URL without embedded credentials')

// ---------------------------------------------------------------------------
// Stored on the hub, under `modelCatalog` in its settings
// ---------------------------------------------------------------------------

/** One agent's key for a gateway. `keyEdited` is set once the owner replaced the key on the hub, so that reading the machine again leaves it alone. */
export const ModelCatalogSourceKeySchema = z.object({
    apiKey: z.string().min(1).max(4096),
    keyEdited: z.boolean(),
})

export const ModelCatalogSourceSchema = z.object({
    id: z.string().regex(MODEL_SOURCE_ID_PATTERN),
    name: z.string().trim().min(1).max(64),
    baseUrl: gatewayUrl,
    claude: ModelCatalogSourceKeySchema.extend({
        /** Which environment variable Claude Code reads the key from on the machines that use this gateway. */
        authEnvName: z.enum(['ANTHROPIC_AUTH_TOKEN', 'ANTHROPIC_API_KEY']),
        /** The model Claude Code's small background work runs on (its "haiku" seat). */
        fastModel: optionalTrimmedString(256),
        /** Append `[1m]` to the model names Claude Code is started with (Claude Code turns it into the 1M-context request header). */
        context1m: z.boolean(),
    }).optional(),
    dsh: ModelCatalogSourceKeySchema.extend({
        /** The protocol dsh talks to this gateway with; absent means `anthropic-messages`. */
        protocol: DshProtocolSchema.optional(),
        /** What the route said besides its address, key and models (for example `reasoning`), kept as it was. */
        provider: z.record(z.string(), z.unknown()).optional(),
    }).optional(),
    discoveredAt: z.number().int().nullable(),
})

export type ModelCatalogSource = z.infer<typeof ModelCatalogSourceSchema>

export const ModelCatalogModelSchema = z.object({
    id: z.string().regex(MODEL_CATALOG_ID_PATTERN),
    sourceId: z.string().regex(MODEL_SOURCE_ID_PATTERN),
    /** The gateway's own model id; dsh is switched to it verbatim. */
    model: trimmedString(256),
    name: optionalTrimmedString(128),
    /** What Claude Code is started with when it differs from `model` (plus the source's `[1m]` rule). */
    claudeModel: optionalTrimmedString(256),
    /** The model as a dsh route of its gateway defines it (limits, efforts, compat…), kept as it was and written as it is. */
    dshModel: z.record(z.string(), z.unknown()).optional(),
    /** Which agents' keys can reach this model on this gateway. */
    agents: z.array(ModelCatalogAgentSchema).min(1).max(2),
    /** Ticked by the owner: appears in the pickers. Only models in use anywhere are ticked when the catalog is first read together. */
    shownInPicker: z.boolean(),
    origin: z.enum(['machine', 'discovered', 'manual']),
})

export type ModelCatalogModel = z.infer<typeof ModelCatalogModelSchema>

/** What one machine uses for one agent, as read from the machine. */
export const ModelCatalogMachineAgentSchema = z.object({
    status: ModelCatalogAgentStatusSchema,
    note: optionalTrimmedString(256),
    /** The catalog source this machine itself uses for this agent. */
    ownSourceId: z.string().regex(MODEL_SOURCE_ID_PATTERN).optional(),
})

export const ModelCatalogMachineSchema = z.object({
    name: z.string().max(128),
    collectedAt: z.number().int(),
    /**
     * Of the files that hold the machine's setup, as last reported by the runner's
     * heartbeat. Learned from the heartbeat (the collect answer keeps the shape an older
     * hub can read); a later heartbeat with another value has the machine read again.
     */
    setupFingerprint: z.string().regex(/^[0-9a-f]{64}$/).optional(),
    claude: ModelCatalogMachineAgentSchema.extend({
        /** The seat values Claude Code resolves on this machine (environment key to model), for naming models of sessions that predate the catalog. */
        seats: z.record(z.string(), z.string()),
    }).optional(),
    dsh: ModelCatalogMachineAgentSchema.extend({
        /** The model a new dsh session on this machine starts with (`null` = dsh's own default). */
        defaultModelId: z.string().max(256).nullable(),
        /** The machine's `llm-pi-ai` providers as dsh composes them, without anything secret: repeated in every launch plan, since adding a route replaces the whole row. */
        ownPiAi: z.record(z.string(), z.unknown()).optional(),
        /** The machine's own routes that are gateways of the catalog: route id to source id. */
        routeSources: z.record(z.string().min(1).max(128), z.string().regex(MODEL_SOURCE_ID_PATTERN)).optional(),
        /** The machine's own `llm-deepseek` configuration as dsh composes it today, without anything secret: repeated when the catalog adds models to that route, since a patch replaces the whole config. */
        ownLlmConfig: z.record(z.string(), z.unknown()).optional(),
        /** The machine's own model entries with everything dsh was told about them. */
        ownModels: z.array(DshModelEntrySchema).max(512).optional(),
    }).optional(),
})

export type ModelCatalogMachine = z.infer<typeof ModelCatalogMachineSchema>

export const ModelCatalogSchema = z.object({
    revision: z.number().int().min(1),
    updatedAt: z.number().int(),
    sources: z.array(ModelCatalogSourceSchema).max(64),
    models: z.array(ModelCatalogModelSchema).max(4000),
    machines: z.record(z.string().min(1).max(128), ModelCatalogMachineSchema),
})

export type ModelCatalog = z.infer<typeof ModelCatalogSchema>

// ---------------------------------------------------------------------------
// Hub -> runner: read what a machine uses now. The answer carries SECRETS.
// ---------------------------------------------------------------------------

export const CollectModelSetupRequestSchema = z.object({
    agents: z.array(ModelCatalogAgentSchema).optional(),
}).strict()

export type CollectModelSetupRequest = z.infer<typeof CollectModelSetupRequestSchema>

export const CollectModelSetupResponseSchema = z.object({
    claude: z.object({
        status: ModelCatalogAgentStatusSchema,
        note: optionalTrimmedString(256),
        baseUrl: gatewayUrl.optional(),
        authEnvName: z.enum(['ANTHROPIC_AUTH_TOKEN', 'ANTHROPIC_API_KEY']).optional(),
        apiKey: z.string().min(1).max(4096).optional(),
        seats: z.record(z.string(), z.string()),
        /** What `claude` lists on this machine right now (value and display name). */
        models: z.array(z.object({ value: z.string().min(1).max(256), displayName: z.string().max(128).optional() }).strict()).max(64).optional(),
    }).strict().optional(),
    dsh: z.object({
        status: ModelCatalogAgentStatusSchema,
        note: optionalTrimmedString(256),
        baseUrl: gatewayUrl.nullable(),
        apiKey: z.string().min(1).max(4096).nullable(),
        defaultModelId: z.string().max(256).nullable(),
        models: z.array(DshModelEntrySchema).max(512),
        /** The `llm-deepseek` configuration as dsh composes it on this machine, without anything secret. */
        ownLlmConfig: z.record(z.string(), z.unknown()).optional(),
        /**
         * The machine's own `llm-pi-ai` routes, when it has any. `providers` is the row as dsh
         * composes it with every secret-looking entry absent (its keys are named, not written);
         * `keys` gives, per route, the value of the key its `apiKeyEnv` names (`null` when the
         * runner could not read it) and whether the route only works on this machine.
         */
        piAi: z.object({
            providers: z.record(z.string(), z.unknown()),
            keys: z.record(z.string(), z.object({
                apiKey: z.string().min(1).max(4096).nullable(),
                machineLocal: z.boolean(),
            }).strict()),
        }).strict().optional(),
    }).strict().optional(),
}).strict()

export type CollectModelSetupResponse = z.infer<typeof CollectModelSetupResponseSchema>

// ---------------------------------------------------------------------------
// Hub -> runner: try each gateway from one machine. The request carries SECRETS.
// ---------------------------------------------------------------------------

export const ProbeModelSourceResultSchema = z.object({
    /** `skipped`: the catalog holds no key of this agent for the gateway. */
    state: z.enum(['reachable', 'unauthorized', 'unreachable', 'skipped']),
    /** A short code the page puts into words: `ok`, `no-key`, `http-401`, `http-403`, `http-404`, `network`, `timeout`, `bad-response`. */
    reasonCode: z.string().min(1).max(64),
    httpStatus: z.number().int().optional(),
    latencyMs: z.number().int().optional(),
    /** The gateway's model list, when it gives one. */
    listedModelIds: z.array(trimmedString(256)).max(4000).optional(),
}).strict()

export type ProbeModelSourceResult = z.infer<typeof ProbeModelSourceResultSchema>

export const ProbeModelSourcesRequestSchema = z.object({
    sources: z.array(z.object({
        id: z.string().regex(MODEL_SOURCE_ID_PATTERN),
        baseUrl: gatewayUrl,
        claudeKey: z.string().min(1).max(4096).optional(),
        dshKey: z.string().min(1).max(4096).optional(),
        /** The protocol dsh uses with this gateway; it decides how the gateway is asked. Absent means `anthropic-messages`. */
        protocol: DshProtocolSchema.optional(),
        /** A model of this gateway, for the one-token request used when the gateway lists nothing. */
        probeModel: optionalTrimmedString(256),
    }).strict()).max(64),
}).strict()

export type ProbeModelSourcesRequest = z.infer<typeof ProbeModelSourcesRequestSchema>

export const ProbeModelSourcesResponseSchema = z.object({
    results: z.array(z.object({
        id: z.string().regex(MODEL_SOURCE_ID_PATTERN),
        claude: ProbeModelSourceResultSchema,
        dsh: ProbeModelSourceResultSchema,
    }).strict()).max(64),
}).strict()

export type ProbeModelSourcesResponse = z.infer<typeof ProbeModelSourcesResponseSchema>

// ---------------------------------------------------------------------------
// Hub -> runner: what one session is started with. Carries SECRETS.
// ---------------------------------------------------------------------------

/** The environment keys a launch plan may set for Claude Code (including empty-string blankers for conflicting user settings). */
export const CLAUDE_LAUNCH_ENV_KEYS = [
    'ANTHROPIC_BASE_URL',
    'ANTHROPIC_AUTH_TOKEN',
    'ANTHROPIC_API_KEY',
    'ANTHROPIC_MODEL',
    'ANTHROPIC_SMALL_FAST_MODEL',
    'CLAUDE_CODE_SUBAGENT_MODEL',
    'ANTHROPIC_DEFAULT_OPUS_MODEL',
    'ANTHROPIC_DEFAULT_OPUS_MODEL_NAME',
    'ANTHROPIC_DEFAULT_SONNET_MODEL',
    'ANTHROPIC_DEFAULT_SONNET_MODEL_NAME',
    'ANTHROPIC_DEFAULT_HAIKU_MODEL',
    'ANTHROPIC_DEFAULT_HAIKU_MODEL_NAME',
    'ANTHROPIC_DEFAULT_FABLE_MODEL',
    'ANTHROPIC_DEFAULT_FABLE_MODEL_NAME',
    'CLAUDE_CODE_USE_BEDROCK',
    'CLAUDE_CODE_USE_VERTEX',
    'CLAUDE_CODE_USE_FOUNDRY',
    'CLAUDE_CODE_USE_GATEWAY',
    'CLAUDE_CODE_USE_MANTLE',
    'CLAUDE_CODE_USE_ANTHROPIC_AWS',
    'CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD',
] as const

export type ClaudeLaunchEnvKey = (typeof CLAUDE_LAUNCH_ENV_KEYS)[number]

export const CLAUDE_LAUNCH_ENV_KEY_SET: ReadonlySet<string> = new Set(CLAUDE_LAUNCH_ENV_KEYS)

/** Keys blanked with `""` in `--settings` so conflicting user settings.json env keys do not leak across gateways. */
export const CLAUDE_LAUNCH_BLANK_ENV_KEYS = [
    'ANTHROPIC_SMALL_FAST_MODEL',
    'CLAUDE_CODE_USE_BEDROCK',
    'CLAUDE_CODE_USE_VERTEX',
    'CLAUDE_CODE_USE_FOUNDRY',
    'CLAUDE_CODE_USE_GATEWAY',
    'CLAUDE_CODE_USE_MANTLE',
    'CLAUDE_CODE_USE_ANTHROPIC_AWS',
    'CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD',
] as const

export const SessionLaunchPlanSchema = z.object({
    catalogRevision: z.number().int().min(1),
    /** Claude Code: goes into the settings file (or per-session loopback proxy) the session is started with. Empty values explicitly blank conflicting keys in ~/.claude/settings.json. */
    claude: z.object({
        sourceId: z.string().regex(MODEL_SOURCE_ID_PATTERN),
        env: z.record(z.string().min(1).max(128), z.string().max(4096)),
    }).strict().optional(),
    /**
     * dsh: the machine's own route gets every model the catalog holds for its
     * gateway (its configuration repeated, since a patch replaces it whole),
     * and one extra route per other gateway, whose key is put into the
     * process environment under `apiKeyEnv`.
     */
    dsh: z.object({
        own: z.object({
            config: z.record(z.string(), z.unknown()),
            models: z.array(DshModelEntrySchema).max(2000),
        }).strict().optional(),
        /**
         * The machine's own `llm-pi-ai` providers, as they are. Their keys stay
         * names dsh resolves on the machine; nothing secret is in here.
         */
        ownPiAi: z.record(z.string(), z.unknown()).optional(),
        routes: z.array(z.object({
            route: z.string().regex(CATALOG_DSH_ROUTE_PATTERN),
            displayName: z.string().trim().min(1).max(64),
            baseUrl: gatewayUrl,
            apiKeyEnv: z.string().regex(CATALOG_DSH_KEY_ENV_PATTERN),
            apiKey: z.string().min(1).max(4096),
            /** The protocol of this route; absent means `anthropic-messages`. */
            api: DshProtocolSchema.optional(),
            /** What the route said besides these fields (for example `reasoning`), written as it was. */
            provider: z.record(z.string(), z.unknown()).optional(),
            models: z.array(DshModelEntrySchema).max(2000),
            /** The definitions of the models as the machine's route has them, by id: written as they are in place of the typed entry. */
            rawModels: z.record(z.string(), z.unknown()).optional(),
        }).strict()).max(32),
    }).strict().optional(),
}).strict()

export type SessionLaunchPlan = z.infer<typeof SessionLaunchPlanSchema>

// ---------------------------------------------------------------------------
// Pickers and the settings page. Never carry a key.
// ---------------------------------------------------------------------------

export const ModelCatalogSourceViewSchema = ModelCatalogSourceSchema.omit({ claude: true, dsh: true }).extend({
    /** `••••` and the last four characters of each key the catalog holds. */
    claudeKeyHint: z.string().nullable(),
    dshKeyHint: z.string().nullable(),
    claude: z.object({
        authEnvName: z.enum(['ANTHROPIC_AUTH_TOKEN', 'ANTHROPIC_API_KEY']),
        fastModel: optionalTrimmedString(256),
        context1m: z.boolean(),
        keyEdited: z.boolean(),
    }).strict().optional(),
    dsh: z.object({
        keyEdited: z.boolean(),
        protocol: DshProtocolSchema.optional(),
    }).strict().optional(),
})

export type ModelCatalogSourceView = z.infer<typeof ModelCatalogSourceViewSchema>

export const ModelCatalogMachineAgentViewSchema = z.object({
    status: z.enum(['managed', 'routes', 'legacy', 'unconfigured', 'unsupported', 'old-runner', 'not-collected']),
    note: optionalTrimmedString(256),
})

export const ModelCatalogReachabilityViewSchema = z.object({
    claude: ProbeModelSourceResultSchema,
    dsh: ProbeModelSourceResultSchema,
    checkedAt: z.number().int().nullable(),
})

export const ModelCatalogMachineStatusSchema = z.object({
    machineId: z.string(),
    name: z.string().max(128),
    online: z.boolean(),
    /** The runner can read its setup and start sessions from a launch plan. */
    capable: z.boolean(),
    collectedAt: z.number().int().nullable(),
    claude: ModelCatalogMachineAgentViewSchema,
    dsh: ModelCatalogMachineAgentViewSchema,
    /** Per catalog source, as probed from this machine. Absent = never probed. */
    reachability: z.record(z.string().regex(MODEL_SOURCE_ID_PATTERN), ModelCatalogReachabilityViewSchema),
})

export type ModelCatalogMachineStatus = z.infer<typeof ModelCatalogMachineStatusSchema>

export const ModelCatalogStatusResponseSchema = z.object({
    /**
     * The owner switched the catalog off. It then stays off: a runner that
     * restarts does not bring it back, and machines answer the model lists
     * themselves again. Only reading a machine from the page switches it on.
     */
    disabled: z.boolean(),
    /** Absent until the first machine that can be read has been read. */
    catalog: z.object({
        revision: z.number().int(),
        updatedAt: z.number().int(),
        sources: z.array(ModelCatalogSourceViewSchema),
        models: z.array(ModelCatalogModelSchema),
    }).strict().nullable(),
    machines: z.array(ModelCatalogMachineStatusSchema),
})

export type ModelCatalogStatusResponse = z.infer<typeof ModelCatalogStatusResponseSchema>

export const UpdateModelCatalogSourceRequestSchema = z.object({
    name: optionalTrimmedString(64),
    claudeKey: optionalTrimmedString(4096),
    dshKey: optionalTrimmedString(4096),
    fastModel: z.preprocess(
        (value) => (typeof value === 'string' && value.trim() === '' ? null : value),
        z.string().trim().min(1).max(256).nullable().optional()
    ),
    context1m: z.boolean().optional(),
}).strict()

export type UpdateModelCatalogSourceRequest = z.infer<typeof UpdateModelCatalogSourceRequestSchema>

export const AddModelCatalogModelRequestSchema = z.object({
    sourceId: z.string().regex(MODEL_SOURCE_ID_PATTERN),
    model: trimmedString(256),
    name: optionalTrimmedString(128),
    claudeModel: optionalTrimmedString(256),
}).strict()

export type AddModelCatalogModelRequest = z.infer<typeof AddModelCatalogModelRequestSchema>

export const UpdateModelCatalogModelRequestSchema = z.object({
    name: z.preprocess(
        (value) => (typeof value === 'string' && value.trim() === '' ? null : value),
        z.string().trim().min(1).max(128).nullable().optional()
    ),
    claudeModel: z.preprocess(
        (value) => (typeof value === 'string' && value.trim() === '' ? null : value),
        z.string().trim().min(1).max(256).nullable().optional()
    ),
    shownInPicker: z.boolean().optional(),
}).strict()

export type UpdateModelCatalogModelRequest = z.infer<typeof UpdateModelCatalogModelRequestSchema>

export const SetModelCatalogModelsShownRequestSchema = z.object({
    ids: z.array(z.string().regex(MODEL_CATALOG_ID_PATTERN)).min(1).max(4000),
    shown: z.boolean(),
}).strict()

export type SetModelCatalogModelsShownRequest = z.infer<typeof SetModelCatalogModelsShownRequestSchema>

// ---------------------------------------------------------------------------
// Values the pickers hand back
// ---------------------------------------------------------------------------

/** The dsh route a catalog source is mounted under; a machine's own gateway stays on dsh's fixed `deepseek-official` route. */
export function catalogRouteName(sourceId: string): string {
    return `hapi-${sourceId.slice('src_'.length)}`
}

export function catalogKeyEnvName(sourceId: string): string {
    return `HAPI_DSH_KEY_${sourceId.slice('src_'.length)}`
}

/** The environment variable dsh reads a catalog source's key from. */
export function sourceIdOfCatalogRoute(route: string): string | null {
    const match = /^hapi-([a-z0-9]{8})$/.exec(route)
    return match ? `src_${match[1]}` : null
}

/** dsh names a model by the pair (route, model id), encoded the way its config option is. */
export function dshModelValue(route: string, modelId: string): string {
    return JSON.stringify([route, modelId])
}

export function parseDshModelValue(value: string): { route: string; modelId: string } | null {
    try {
        const parsed: unknown = JSON.parse(value)
        if (!Array.isArray(parsed) || parsed.length !== 2) return null
        const [route, modelId] = parsed
        if (typeof route !== 'string' || route.length === 0 || typeof modelId !== 'string' || modelId.length === 0) return null
        return { route, modelId }
    } catch {
        return null
    }
}

const CLAUDE_CATALOG_VALUE = /^src_[a-z0-9]{8}:/

/**
 * What the Claude picker hands back for a catalog model: the source id, a
 * colon, and the model string Claude Code is started with. A value without
 * the prefix is what `claude` lists itself (an alias or a model id) and goes
 * to the machine as it is.
 */
export function claudeCatalogValue(sourceId: string, claudeModel: string): string {
    return `${sourceId}:${claudeModel}`
}

export function parseClaudeCatalogValue(value: string): { sourceId: string; model: string } | null {
    if (!CLAUDE_CATALOG_VALUE.test(value)) return null
    const index = value.indexOf(':')
    const model = value.slice(index + 1)
    return model ? { sourceId: value.slice(0, index), model } : null
}

/** Claude Code's `[1m]` suffix marks the 1M-context request; the gateway knows the model without it. */
export function stripClaude1mSuffix(model: string): string {
    return model.replace(/\[1m\]$/i, '')
}

/** Normalize a trailing `[1M]` / `[1m]` context suffix to lowercase `[1m]`, which Claude Code expects. */
export function normalizeClaude1mSuffix(model: string): string {
    return model.replace(/\[1m\]$/i, '[1m]')
}

/** The string Claude Code is started with for a catalog model. */
export function claudeModelString(source: ModelCatalogSource, model: ModelCatalogModel): string {
    if (model.claudeModel) return normalizeClaude1mSuffix(model.claudeModel)
    const bare = stripClaude1mSuffix(model.model)
    return source.claude?.context1m ? `${bare}[1m]` : model.model
}

/** `••••` and the last four characters; a key is never shown whole. */
export function maskKey(key: string): string {
    const trimmed = key.trim()
    return trimmed.length <= 4 ? '••••' : `••••${trimmed.slice(-4)}`
}

/** A dsh model value on the `deepseek-official` route names a model of the machine's own gateway. */
export const DSH_OWN_ROUTE = 'deepseek-official'
