import { describe, expect, it } from 'bun:test'
import {
    CATALOG_DSH_KEY_ENV_PATTERN,
    CATALOG_DSH_ROUTE_PATTERN,
    CLAUDE_LAUNCH_ENV_KEY_SET,
    CollectModelSetupResponseSchema,
    DSH_PROTOCOLS,
    DSH_DEFAULT_PROTOCOL,
    ModelCatalogSchema,
    ProbeModelSourcesRequestSchema,
    ProbeModelSourcesResponseSchema,
    SessionLaunchPlanSchema,
    catalogKeyEnvName,
    catalogRouteName,
    claudeCatalogValue,
    claudeModelString,
    dshModelValue,
    maskKey,
    parseClaudeCatalogValue,
    parseDshModelValue,
    sourceIdOfCatalogRoute,
    stripClaude1mSuffix,
} from './modelCatalog'
import { CURRENT_MACHINE_CAPABILITIES, MACHINE_CAPABILITIES, REQUIRED_MACHINE_CAPABILITIES } from './runnerCapabilities'
import { RPC_METHODS } from './rpcMethods'

const SOURCE_ID = 'src_1a2b3c4d'

describe('model catalog contract', () => {
    it('names the dsh route and the key variable of a source, and finds the source again', () => {
        expect(catalogRouteName(SOURCE_ID)).toBe('hapi-1a2b3c4d')
        expect(CATALOG_DSH_ROUTE_PATTERN.test(catalogRouteName(SOURCE_ID))).toBe(true)
        expect(catalogKeyEnvName(SOURCE_ID)).toBe('HAPI_DSH_KEY_1a2b3c4d')
        expect(CATALOG_DSH_KEY_ENV_PATTERN.test(catalogKeyEnvName(SOURCE_ID))).toBe(true)
        expect(sourceIdOfCatalogRoute('hapi-1a2b3c4d')).toBe(SOURCE_ID)
        expect(sourceIdOfCatalogRoute('deepseek-official')).toBeNull()
        expect(sourceIdOfCatalogRoute('hapi-1A2B3C4D')).toBeNull()
    })

    it('encodes and decodes the values the pickers hand back', () => {
        const value = dshModelValue('hapi-1a2b3c4d', 'glm-5.4')
        expect(value).toBe('["hapi-1a2b3c4d","glm-5.4"]')
        expect(parseDshModelValue(value)).toEqual({ route: 'hapi-1a2b3c4d', modelId: 'glm-5.4' })
        expect(parseDshModelValue('glm-5.4')).toBeNull()
        expect(parseDshModelValue('["only-one"]')).toBeNull()
        expect(parseDshModelValue('["a","b","c"]')).toBeNull()
        expect(parseDshModelValue('not json')).toBeNull()

        const claude = claudeCatalogValue(SOURCE_ID, 'glm-5.4[1m]')
        expect(claude).toBe('src_1a2b3c4d:glm-5.4[1m]')
        expect(parseClaudeCatalogValue(claude)).toEqual({ sourceId: SOURCE_ID, model: 'glm-5.4[1m]' })
        // What claude lists itself goes through unchanged.
        expect(parseClaudeCatalogValue('opus')).toBeNull()
        expect(parseClaudeCatalogValue('glm-5.4[1m]')).toBeNull()
        expect(parseClaudeCatalogValue('src_1a2b3c4d:')).toBeNull()
    })

    it('builds the string Claude Code is started with, with the source deciding on [1m]', () => {
        expect(stripClaude1mSuffix('glm-5.4[1m]')).toBe('glm-5.4')
        expect(stripClaude1mSuffix('glm-5.4[1M]')).toBe('glm-5.4')
        expect(stripClaude1mSuffix('glm-5.4')).toBe('glm-5.4')
        const source = { id: SOURCE_ID, name: 'home', baseUrl: 'https://gw.example.com', claude: { apiKey: 'k', keyEdited: false, authEnvName: 'ANTHROPIC_AUTH_TOKEN' as const, context1m: true }, dsh: { apiKey: 'k', keyEdited: false }, discoveredAt: null }
        const model = { id: 'm_00000001', sourceId: SOURCE_ID, model: 'glm-5.4', shownInPicker: true, origin: 'machine' as const, agents: ['claude', 'dsh'] as Array<'claude' | 'dsh'> }
        expect(claudeModelString(source, model)).toBe('glm-5.4[1m]')
        expect(claudeModelString({ ...source, claude: { ...source.claude!, context1m: false } }, model)).toBe('glm-5.4')
        expect(claudeModelString({ ...source, claude: undefined }, { ...model, claudeModel: 'glm-5.4-thinking' })).toBe('glm-5.4-thinking')
        // Uppercase [1M] stored from a machine config is normalized to lowercase [1m].
        expect(claudeModelString(source, { ...model, claudeModel: 'deepseek-v4-flash-aipm[1M]' })).toBe('deepseek-v4-flash-aipm[1m]')
    })

    it('shows a key only by its last four characters', () => {
        expect(maskKey('sk-abcdef1234')).toBe('••••1234')
        expect(maskKey('sk-a')).toBe('••••')
    })

    it('limits a Claude launch plan to the environment keys the catalog may set', () => {
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.has('ANTHROPIC_BASE_URL')).toBe(true)
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.has('ANTHROPIC_AUTH_TOKEN')).toBe(true)
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.has('ANTHROPIC_DEFAULT_HAIKU_MODEL')).toBe(true)
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.has('CLAUDE_CODE_USE_BEDROCK')).toBe(true)
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.has('PATH')).toBe(false)
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.has('HAPI_API_URL')).toBe(false)
        expect(CLAUDE_LAUNCH_ENV_KEY_SET.size).toBe(21)
        // Empty-string blankers are allowed so `--settings` suppresses conflicting user env keys.
        expect(() => SessionLaunchPlanSchema.parse({
            catalogRevision: 1,
            claude: { sourceId: SOURCE_ID, env: { ANTHROPIC_BASE_URL: 'https://gw.example.com', ANTHROPIC_AUTH_TOKEN: 'k', ANTHROPIC_API_KEY: '', CLAUDE_CODE_USE_BEDROCK: '' } },
        })).not.toThrow()
    })

    it('accepts a catalog with two keys on one gateway and rejects a key on any view or picker answer', () => {
        const catalog = ModelCatalogSchema.parse({
            revision: 1,
            updatedAt: 1,
            sources: [{ id: SOURCE_ID, name: 'home', baseUrl: 'https://gw.example.com', claude: { apiKey: 'k1', keyEdited: false, authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: true }, dsh: { apiKey: 'k2', keyEdited: true }, discoveredAt: null }],
            models: [{ id: 'm_00000001', sourceId: SOURCE_ID, model: 'glm-5.4', agents: ['claude', 'dsh'], shownInPicker: true, origin: 'machine' }],
            machines: { m1: { name: 'home', collectedAt: 1, claude: { status: 'managed', ownSourceId: SOURCE_ID, seats: { ANTHROPIC_MODEL: 'glm-5.4[1m]' } }, dsh: { status: 'legacy', defaultModelId: null } } },
        })
        expect(catalog.sources[0]?.dsh?.apiKey).toBe('k2')
        // An address with a password in it is not a gateway.
        expect(() => ModelCatalogSchema.parse({ ...catalog, sources: [{ ...catalog.sources[0]!, baseUrl: 'https://user:pw@gw.example.com' }] })).toThrow()
        expect(() => ModelCatalogSchema.parse({ ...catalog, sources: [{ ...catalog.sources[0]!, baseUrl: 'ftp://gw.example.com' }] })).toThrow()
        // A model must say which agents can reach it.
        expect(() => ModelCatalogSchema.parse({ ...catalog, models: [{ ...catalog.models[0]!, agents: [] }] })).toThrow()
    })

    it('reads what a runner reports about its machine, strictly', () => {
        const report = {
            claude: { status: 'managed', baseUrl: 'https://gw.example.com', authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'k', seats: { ANTHROPIC_MODEL: 'glm-5.4[1m]' }, models: [{ value: 'opus', displayName: 'glm-5.4' }] },
            dsh: { status: 'unconfigured', baseUrl: null, apiKey: null, defaultModelId: null, models: [] },
        }
        expect(CollectModelSetupResponseSchema.parse(report)).toEqual(report)
        expect(() => CollectModelSetupResponseSchema.parse({ ...report, extra: true })).toThrow()
        expect(() => CollectModelSetupResponseSchema.parse({ claude: { ...report.claude, unexpected: 1 } })).toThrow()
    })

    it('reads probe answers and launch plans, strictly', () => {
        const probes = { results: [{ id: SOURCE_ID, claude: { state: 'reachable', reasonCode: 'ok', httpStatus: 200, latencyMs: 12, listedModelIds: ['a', 'b'] }, dsh: { state: 'skipped', reasonCode: 'no-key' } }] }
        expect(ProbeModelSourcesResponseSchema.parse(probes)).toEqual(probes)
        expect(() => ProbeModelSourcesResponseSchema.parse({ results: [{ ...probes.results[0]!, claude: { state: 'reachable', reasonCode: 'ok', apiKey: 'leak' } }] })).toThrow()

        const plan = {
            catalogRevision: 3,
            claude: { sourceId: SOURCE_ID, env: { ANTHROPIC_BASE_URL: 'https://gw.example.com', ANTHROPIC_AUTH_TOKEN: 'k', ANTHROPIC_MODEL: 'glm-5.4[1m]' } },
            dsh: { routes: [{ route: 'hapi-1a2b3c4d', displayName: 'home', baseUrl: 'https://gw.example.com', apiKeyEnv: 'HAPI_DSH_KEY_1a2b3c4d', apiKey: 'k', models: [{ id: 'glm-5.4', name: 'GLM 5.4' }] }] },
        }
        expect(SessionLaunchPlanSchema.parse(plan)).toEqual(plan)
        // A route's key variable is always the one the catalog names for its source.
        expect(() => SessionLaunchPlanSchema.parse({ ...plan, dsh: { routes: [{ ...plan.dsh.routes[0]!, apiKeyEnv: 'DEEPSEEK_API_KEY' }] } })).toThrow()
        expect(() => SessionLaunchPlanSchema.parse({ ...plan, dsh: { routes: [{ ...plan.dsh.routes[0]!, route: 'deepseek-official' }] } })).toThrow()
        expect(() => SessionLaunchPlanSchema.parse({ ...plan, claude: { ...plan.claude, env: { PATH: '/tmp' } } })).toBeInstanceOf(Object)
    })

    it('is advertised by this CLI generation as a machine capability that is not required', () => {
        expect(MACHINE_CAPABILITIES.ModelCatalog).toBe(RPC_METHODS.CollectModelSetup)
        expect(CURRENT_MACHINE_CAPABILITIES).toContain(MACHINE_CAPABILITIES.ModelCatalog)
    })

    it('reads the dsh routes of a machine, with every protocol, strictly', () => {
        expect(DSH_PROTOCOLS).toEqual(['anthropic-messages', 'openai-responses', 'openai-completions', 'google-generative-ai'])
        expect(DSH_DEFAULT_PROTOCOL).toBe('anthropic-messages')
        const route = { api: 'anthropic-messages', baseURL: 'https://gw.example.com', apiKeyEnv: 'SHADOW_KEY', models: [{ id: 'm1', name: 'M1', contextWindow: 200000, reasoningEfforts: { off: null, high: 'high' } }] }
        const report = { dsh: { status: 'routes', baseUrl: null, apiKey: null, defaultModelId: null, models: [], piAi: { providers: { shadow: route }, keys: { shadow: { apiKey: 'ks', machineLocal: false } } } } }
        // Taken as it is, whatever else the route says.
        expect(CollectModelSetupResponseSchema.parse(report)).toEqual(report)
        // The answer keeps nothing an older hub does not know: its strict check would refuse the whole machine.
        expect(CollectModelSetupResponseSchema.safeParse({ ...report, setupFingerprint: 'ab'.repeat(32) }).success).toBe(false)
        // A route's key is reported as a value with a flag, never as a bare string.
        expect(CollectModelSetupResponseSchema.safeParse({ dsh: { ...report.dsh, piAi: { providers: { shadow: route }, keys: { shadow: 'ks' } } } }).success).toBe(false)
        expect(CollectModelSetupResponseSchema.safeParse({ dsh: { ...report.dsh, piAi: { providers: { shadow: route }, keys: { shadow: { apiKey: 'ks' } } } } }).success).toBe(false)

        const probe = { sources: [{ id: SOURCE_ID, baseUrl: 'https://gw.example.com/v1', dshKey: 'k', protocol: 'openai-responses' }] }
        expect(ProbeModelSourcesRequestSchema.parse(probe)).toEqual(probe)
        expect(() => ProbeModelSourcesRequestSchema.parse({ sources: [{ ...probe.sources[0], protocol: 'grpc' }] })).toThrow()
    })

    it('carries a machine\'s own routes beside the catalog\'s, each catalog route with its protocol and the models as they were defined', () => {
        const plan = {
            catalogRevision: 4,
            dsh: {
                ownPiAi: { shadow: { api: 'anthropic-messages', baseURL: 'https://gw.example.com', apiKeyEnv: 'SHADOW_KEY', models: [{ id: 'm1' }] } },
                routes: [{
                    route: 'hapi-1a2b3c4d', displayName: 'Vendor', baseUrl: 'https://gw.example.com/v1', apiKeyEnv: 'HAPI_DSH_KEY_1a2b3c4d', apiKey: 'k',
                    api: 'openai-responses', provider: { reasoning: 'high' },
                    models: [{ id: 'gpt-x' }], rawModels: { 'gpt-x': { id: 'gpt-x', name: 'GPT X', maxTokens: 128000, input: ['text', 'image'] } },
                }],
            },
        }
        expect(SessionLaunchPlanSchema.parse(plan)).toEqual(plan)
        expect(() => SessionLaunchPlanSchema.parse({ ...plan, dsh: { ...plan.dsh, routes: [{ ...plan.dsh.routes[0], api: 'grpc' }] } })).toThrow()
        // A route is a catalog route: a machine's own route id is refused there.
        expect(() => SessionLaunchPlanSchema.parse({ ...plan, dsh: { ...plan.dsh, routes: [{ ...plan.dsh.routes[0], route: 'shadow' }] } })).toThrow()
    })

    it('stores a gateway\'s dsh protocol, a model\'s definition as the machine had it, and what a machine\'s routes became', () => {
        const catalog = ModelCatalogSchema.parse({
            revision: 1,
            updatedAt: 1,
            sources: [{ id: SOURCE_ID, name: 'Vendor', baseUrl: 'https://gw.example.com/v1', dsh: { apiKey: 'k2', keyEdited: false, protocol: 'openai-responses', provider: { reasoning: 'high' } }, discoveredAt: null }],
            models: [{ id: 'm_00000001', sourceId: SOURCE_ID, model: 'gpt-x', agents: ['dsh'], shownInPicker: true, origin: 'machine', dshModel: { id: 'gpt-x', name: 'GPT X', maxTokens: 128000 } }],
            machines: { m1: { name: 'work', collectedAt: 1, setupFingerprint: 'ab'.repeat(32), dsh: { status: 'routes', defaultModelId: null, ownPiAi: { vendor: { api: 'openai-responses' } }, routeSources: { vendor: SOURCE_ID } } } },
        })
        expect(catalog.machines.m1?.dsh?.routeSources).toEqual({ vendor: SOURCE_ID })
        expect(() => ModelCatalogSchema.parse({ ...catalog, sources: [{ ...catalog.sources[0], dsh: { ...catalog.sources[0]!.dsh!, protocol: 'grpc' } }] })).toThrow()
        expect(() => ModelCatalogSchema.parse({ ...catalog, machines: { m1: { ...catalog.machines.m1!, setupFingerprint: 'not-a-fingerprint' } } })).toThrow()
        expect(() => ModelCatalogSchema.parse({ ...catalog, machines: { m1: { ...catalog.machines.m1!, dsh: { ...catalog.machines.m1!.dsh!, routeSources: { vendor: 'not-a-source' } } } } })).toThrow()
        // A gateway without a Claude key never reaches Claude Code: nothing to give.
        expect(catalog.sources[0]?.claude).toBeUndefined()
    })

    it('names the capability of a runner that can carry its machine\'s own routes; it is not required', () => {
        expect(MACHINE_CAPABILITIES.ModelCatalogRoutes).toBe('model-catalog-routes')
        expect(CURRENT_MACHINE_CAPABILITIES).toContain(MACHINE_CAPABILITIES.ModelCatalogRoutes)
        expect(REQUIRED_MACHINE_CAPABILITIES).not.toContain(MACHINE_CAPABILITIES.ModelCatalogRoutes)
    })
})
