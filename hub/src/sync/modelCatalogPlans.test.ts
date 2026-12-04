import { describe, expect, it } from 'bun:test'
import { claudeCatalogValue, dshModelValue, type ModelCatalog, type ModelCatalogModel, type ModelCatalogSource } from '@hapi/protocol/modelCatalog'
import type { GatewayProbe } from './modelCatalogPlans'
import {
    accessTo,
    buildSessionLaunchPlan,
    claudePickerRows,
    dshPickerRows,
    isActiveFor,
} from './modelCatalogPlans'

const HOME = 'src_aaaaaaaa'
const WORK = 'src_bbbbbbbb'
const DS = 'src_cccccccc'

function source(id: string, name: string, baseUrl: string, extra: Partial<ModelCatalogSource> = {}): ModelCatalogSource {
    return { id, name, baseUrl, discoveredAt: null, ...extra }
}
function row(id: string, sourceId: string, model: string, agents: ModelCatalogModel['agents'], shownInPicker: boolean, extra: Partial<ModelCatalogModel> = {}): ModelCatalogModel {
    return { id, sourceId, model, agents, shownInPicker, origin: 'machine', ...extra }
}

function catalog(): ModelCatalog {
    return {
        revision: 4,
        updatedAt: 10,
        sources: [
            source(HOME, 'Home gateway', 'https://home.example.com', {
                claude: { apiKey: 'home-claude-key', keyEdited: false, authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: true, fastModel: 'glm-5.3-flash' },
                dsh: { apiKey: 'home-dsh-key', keyEdited: false },
            }),
            source(WORK, 'Company gateway', 'https://work.example.com/api', {
                claude: { apiKey: 'work-claude-key', keyEdited: false, authEnvName: 'ANTHROPIC_API_KEY', context1m: false },
            }),
            source(DS, 'DeepSeek', 'https://api.deepseek.com/anthropic', { dsh: { apiKey: 'deepseek-dsh-key', keyEdited: false } }),
        ],
        models: [
            row('m_00000001', HOME, 'glm-5.4', ['claude', 'dsh'], true),
            row('m_00000002', HOME, 'glm-5.3-flash', ['claude', 'dsh'], true),
            row('m_00000003', HOME, 'glm-5.3', ['dsh'], true),
            row('m_00000004', HOME, 'deepseek-v4-pro', ['dsh'], false),
            row('m_00000005', WORK, 'qwen4-max', ['claude'], true),
            row('m_00000006', WORK, 'glm-5.4', ['claude'], true),
            row('m_00000007', DS, 'deepseek-v4-flash', ['dsh'], true),
            row('m_00000008', DS, 'deepseek-reasoner', ['dsh'], false),
            row('m_00000009', DS, 'glm-5.3', ['dsh'], false),
            row('m_00000010', HOME, 'glm-4.6', ['claude'], false),
        ],
        machines: {
            'm-home': {
                name: 'Home',
                collectedAt: 1,
                claude: { status: 'managed', ownSourceId: HOME, seats: { ANTHROPIC_MODEL: 'glm-5.4[1m]', ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]', ANTHROPIC_DEFAULT_OPUS_MODEL: 'opus' } },
                dsh: {
                    status: 'managed',
                    ownSourceId: HOME,
                    defaultModelId: 'glm-5.3',
                    ownLlmConfig: { baseURL: 'https://home.example.com', maxTokens: 256000, models: [{ id: 'glm-5.3' }] },
                    ownModels: [{ id: 'glm-5.3', name: 'GLM-5.3', contextWindow: 1000000 }],
                },
            },
            'm-work': {
                name: 'Work',
                collectedAt: 2,
                claude: { status: 'managed', ownSourceId: WORK, seats: { ANTHROPIC_MODEL: 'qwen4-max', ANTHROPIC_DEFAULT_SONNET_MODEL: 'sonnet' } },
                dsh: { status: 'unconfigured', defaultModelId: null },
            },
            'm-new': { name: 'New', collectedAt: 3, claude: { status: 'unconfigured', seats: {} }, dsh: { status: 'unconfigured', defaultModelId: null } },
            'm-legacy': { name: 'Legacy', collectedAt: 4, claude: { status: 'legacy', seats: {} }, dsh: { status: 'unsupported', defaultModelId: null } },
        },
    }
}

const probe = (state: 'reachable' | 'unauthorized' | 'unreachable', reasonCode: string): GatewayProbe => {
    const result = { state, reasonCode } as GatewayProbe['claude']
    return { claude: result, dsh: result, checkedAt: 5 }
}
// Home cannot reach the company gateway; the company machine cannot reach the home one; both reach DeepSeek.
const probes: Record<string, Record<string, GatewayProbe>> = {
    'm-home': { [WORK]: probe('unreachable', 'network'), [DS]: probe('reachable', 'ok') },
    'm-work': { [HOME]: probe('unreachable', 'timeout'), [DS]: probe('reachable', 'ok') },
}
const reachability = (machineId: string, sourceId: string) => probes[machineId]?.[sourceId]

function plan(machineId: string, agent: 'claude' | 'dsh', model?: string | null, modelSourceId?: string | null) {
    return buildSessionLaunchPlan({ catalog: catalog(), machineId, agent, model: model ?? null, modelSourceId: modelSourceId ?? null, reachability })
}

describe('model catalog plans', () => {
    it('says for which machines the catalog answers', () => {
        const c = catalog()
        expect(isActiveFor(c, 'm-home', 'claude')).toBe(true)
        expect(isActiveFor(c, 'm-new', 'dsh')).toBe(true)
        expect(isActiveFor(c, 'm-legacy', 'claude')).toBe(false)
        expect(isActiveFor(c, 'm-legacy', 'dsh')).toBe(false)
        expect(isActiveFor(c, 'm-nowhere', 'claude')).toBe(false)
        expect(isActiveFor(null, 'm-home', 'claude')).toBe(false)
    })

    it('knows which gateways a machine can use: its own always, the others as probed, unknown ones for now', () => {
        const c = catalog()
        expect(accessTo(c, 'm-home', HOME, 'claude', reachability)).toEqual({ available: true })
        expect(accessTo(c, 'm-home', WORK, 'claude', reachability)).toEqual({ available: false, reasonCode: 'network' })
        expect(accessTo(c, 'm-work', HOME, 'claude', reachability)).toEqual({ available: false, reasonCode: 'timeout' })
        expect(accessTo(c, 'm-home', DS, 'claude', reachability)).toEqual({ available: false, reasonCode: 'no-key' })
        expect(accessTo(c, 'm-home', DS, 'dsh', reachability)).toEqual({ available: true })
        expect(accessTo(c, 'm-new', WORK, 'claude', reachability)).toEqual({ available: true })
    })

    it('starts a Claude session of the machine on the gateway it already uses, with its key, its model and every seat named', () => {
        const result = plan('m-home', 'claude', null)
        expect(result.sourceId).toBe(HOME)
        // "Default" stays default: Claude Code reads the model from the environment block.
        expect(result.model).toBeNull()
        expect(result.launch?.catalogRevision).toBe(4)
        expect(result.launch?.claude).toEqual({
            sourceId: HOME,
            env: {
                ANTHROPIC_BASE_URL: 'https://home.example.com',
                ANTHROPIC_AUTH_TOKEN: 'home-claude-key',
                ANTHROPIC_API_KEY: '',
                ANTHROPIC_MODEL: 'glm-5.4[1m]',
                ANTHROPIC_SMALL_FAST_MODEL: '',
                CLAUDE_CODE_SUBAGENT_MODEL: 'glm-5.4[1m]',
                CLAUDE_CODE_USE_BEDROCK: '',
                CLAUDE_CODE_USE_VERTEX: '',
                CLAUDE_CODE_USE_FOUNDRY: '',
                CLAUDE_CODE_USE_GATEWAY: '',
                CLAUDE_CODE_USE_MANTLE: '',
                CLAUDE_CODE_USE_ANTHROPIC_AWS: '',
                CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD: '',
                ANTHROPIC_DEFAULT_OPUS_MODEL: 'glm-5.4[1m]',
                ANTHROPIC_DEFAULT_OPUS_MODEL_NAME: 'glm-5.4',
                ANTHROPIC_DEFAULT_SONNET_MODEL: 'glm-5.4[1m]',
                ANTHROPIC_DEFAULT_SONNET_MODEL_NAME: 'glm-5.4',
                ANTHROPIC_DEFAULT_FABLE_MODEL: 'glm-5.4[1m]',
                ANTHROPIC_DEFAULT_FABLE_MODEL_NAME: 'glm-5.4',
                ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]',
                ANTHROPIC_DEFAULT_HAIKU_MODEL_NAME: 'glm-5.3-flash',
            },
        })
        // Both auth keys (one populated, one blanked), the address, the model, the subagent model, eight blankers for user-settings isolation, and the four seats' two names each.
        expect(Object.keys(result.launch?.claude?.env ?? {})).toHaveLength(21)
        expect(result.unavailable).toBeUndefined()
    })

    it('moves a Claude session to another gateway on a pick, and names the gateway in the pick', () => {
        const pick = claudeCatalogValue(WORK, 'qwen4-max')
        const result = plan('m-new', 'claude', pick)
        expect(result.sourceId).toBe(WORK)
        expect(result.model).toBe('qwen4-max')
        expect(result.launch?.claude?.env).toMatchObject({
            ANTHROPIC_BASE_URL: 'https://work.example.com/api',
            ANTHROPIC_API_KEY: 'work-claude-key',
            ANTHROPIC_MODEL: 'qwen4-max',
            ANTHROPIC_DEFAULT_HAIKU_MODEL: 'qwen4-max',
        })
    })

    it('refuses a Claude pick the machine cannot use, instead of silently running something else', () => {
        expect(plan('m-home', 'claude', claudeCatalogValue(WORK, 'qwen4-max'))).toEqual({
            sourceId: null,
            ownGateway: false,
            unavailable: { model: 'qwen4-max', reasonCode: 'network' },
        })
        // DeepSeek holds no key for Claude Code.
        expect(plan('m-home', 'claude', claudeCatalogValue(DS, 'glm-5.3')).unavailable).toEqual({ model: 'glm-5.3', reasonCode: 'no-key' })
    })

    it('finds the gateway of a bare model name, the session\'s gateway first when two offer it', () => {
        // glm-5.4 is on the home gateway and on the company gateway: the session's own gateway wins.
        const same = claudeCatalogValue(WORK, 'glm-5.4')
        expect(plan('m-new', 'claude', 'glm-5.4', WORK)).toMatchObject({ sourceId: WORK, model: 'glm-5.4' })
        expect(plan('m-new', 'claude', 'glm-5.4', HOME)).toMatchObject({ sourceId: HOME, model: 'glm-5.4[1m]' })
        // An unknown gateway in the metadata falls back to a gateway that has the model and can be reached.
        expect(plan('m-home', 'claude', 'glm-5.3-flash', 'src_zzzzzzzz')).toMatchObject({ sourceId: HOME, model: 'glm-5.3-flash[1m]' })
        expect(same).toBe('src_bbbbbbbb:glm-5.4')
        // A name Claude Code knows on the machine but the catalog does not is handed over as it is.
        expect(plan('m-home', 'claude', 'glm-9.9[1m]')).toMatchObject({ sourceId: HOME, model: 'glm-9.9[1m]', launch: { claude: { env: { ANTHROPIC_MODEL: 'glm-9.9[1m]' } } } })
    })

    it('resolves Claude aliases through the machine\'s own seats', () => {
        expect(plan('m-home', 'claude', 'haiku')).toMatchObject({ sourceId: HOME, model: 'glm-5.3-flash[1m]' })
        expect(plan('m-home', 'claude', null)?.ownGateway).toBe(true)
        expect(plan('m-new', 'claude', claudeCatalogValue(WORK, 'qwen4-max'))?.ownGateway).toBe(false)
        expect(plan('m-home', 'dsh', dshModelValue('deepseek-official', 'glm-5.3'))?.ownGateway).toBe(true)
        expect(plan('m-home', 'dsh', dshModelValue('hapi-cccccccc', 'deepseek-reasoner'))?.ownGateway).toBe(false)
        // A seat that is itself an alias names nothing of this gateway: the gateway's default, and the plan says so.
        expect(plan('m-home', 'claude', 'opus')).toMatchObject({ sourceId: HOME, model: 'glm-5.4[1m]', fallback: { from: 'opus', to: 'glm-5.4[1m]' } })
        expect(plan('m-home', 'claude', 'default')).toMatchObject({ sourceId: HOME, model: 'default' })
    })

    it('gives a machine with no Claude setup of its own the first gateway it can use', () => {
        expect(plan('m-new', 'claude', null)).toMatchObject({ sourceId: HOME, model: null })
        // From a machine where the home gateway is out of reach, the next gateway it can use comes first.
        const c = catalog()
        c.machines['m-work'] = { ...c.machines['m-work']!, claude: { status: 'unconfigured', seats: {} } }
        const result = buildSessionLaunchPlan({ catalog: c, machineId: 'm-work', agent: 'claude', model: null, reachability })
        expect(result.sourceId).toBe(WORK)
        expect(result.model).toBeNull()
        expect(result.launch?.claude?.env.ANTHROPIC_MODEL).toBe('qwen4-max')
    })

    it('mounts every other usable gateway as a dsh route, with all of its models and a key variable of its own', () => {
        const result = plan('m-home', 'dsh', null)
        expect(result.sourceId).toBe(HOME)
        expect(result.model).toBeUndefined()
        expect(result.launch?.dsh?.routes).toEqual([{
            route: 'hapi-cccccccc',
            displayName: 'DeepSeek',
            baseUrl: 'https://api.deepseek.com/anthropic',
            apiKeyEnv: 'HAPI_DSH_KEY_cccccccc',
            apiKey: 'deepseek-dsh-key',
            models: [{ id: 'deepseek-v4-flash' }, { id: 'deepseek-reasoner' }, { id: 'glm-5.3' }],
        }])
        // The company gateway has no dsh key, and is out of reach from home anyway.
    })

    it('gives the machine\'s own dsh route every model the catalog holds for its gateway, on top of what the machine told dsh about it', () => {
        const own = plan('m-home', 'dsh', null).launch?.dsh?.own
        // The machine's own configuration is repeated whole (a patch replaces it); only the model list grows.
        expect(own?.config).toEqual({ baseURL: 'https://home.example.com', maxTokens: 256000, models: [{ id: 'glm-5.3' }] })
        // What the machine's own entries said is kept; a model only the gateway listed gets its id and name.
        expect(own?.models).toEqual([
            { id: 'glm-5.4' },
            { id: 'glm-5.3-flash' },
            { id: 'glm-5.3', name: 'GLM-5.3', contextWindow: 1000000 },
            { id: 'deepseek-v4-pro' },
        ])
        // A machine that reported no configuration of its own gets routes only.
        const c = catalog()
        c.machines['m-home'] = { ...c.machines['m-home']!, dsh: { ...c.machines['m-home']!.dsh!, ownLlmConfig: undefined } }
        expect(buildSessionLaunchPlan({ catalog: c, machineId: 'm-home', agent: 'dsh', model: null, reachability }).launch?.dsh?.own).toBeUndefined()
        // Nothing of its own (a machine without a dsh setup): routes only.
        expect(plan('m-new', 'dsh', null).launch?.dsh?.own).toBeUndefined()
    })

    it('keeps a dsh pick on a mounted route, and falls back when the route is not mounted on the machine', () => {
        const pick = dshModelValue('hapi-cccccccc', 'deepseek-reasoner')
        const result = plan('m-home', 'dsh', pick)
        expect(result.sourceId).toBe(DS)
        expect(result.model).toBeUndefined()
        expect(result.fallback).toBeUndefined()
        // The machine's own gateway stays on dsh's fixed route.
        expect(plan('m-home', 'dsh', dshModelValue('deepseek-official', 'glm-5.3'))).toMatchObject({ sourceId: HOME })
        // A route this machine does not have: back to the machine's own default, and it says so.
        expect(plan('m-home', 'dsh', dshModelValue('hapi-bbbbbbbb', 'qwen4-max'))).toMatchObject({ sourceId: HOME, model: null, fallback: { from: dshModelValue('hapi-bbbbbbbb', 'qwen4-max'), to: '' } })
    })

    it('refuses a dsh pick whose gateway is not mounted on the machine, where starting a session on it falls back to a default', () => {
        const pick = dshModelValue('hapi-bbbbbbbb', 'qwen4-max')
        // The company gateway holds no dsh key and is out of reach from home: not mounted.
        expect(buildSessionLaunchPlan({ catalog: catalog(), machineId: 'm-home', agent: 'dsh', model: pick, purpose: 'switch', reachability })).toEqual({
            sourceId: null,
            ownGateway: false,
            unavailable: { model: 'qwen4-max', reasonCode: 'no-key' },
        })
        // Out of reach, with a key: the reason says so.
        const c = catalog()
        c.sources[1] = { ...c.sources[1]!, dsh: { apiKey: 'work-dsh-key', keyEdited: false } }
        expect(buildSessionLaunchPlan({ catalog: c, machineId: 'm-home', agent: 'dsh', model: pick, purpose: 'switch', reachability }).unavailable).toEqual({ model: 'qwen4-max', reasonCode: 'network' })
        // Starting a session that already has that model: it is moved to the machine's own default instead.
        const spawn = buildSessionLaunchPlan({ catalog: catalog(), machineId: 'm-home', agent: 'dsh', model: pick, reachability })
        expect(spawn.unavailable).toBeUndefined()
        expect(spawn.fallback).toBeDefined()
    })

    it('starts dsh on a machine without a setup of its own on a gateway of the catalog', () => {
        const c = catalog()
        const fresh = buildSessionLaunchPlan({ catalog: c, machineId: 'm-work', agent: 'dsh', model: null, reachability })
        expect(fresh.sourceId).toBe(DS)
        expect(fresh.model).toBe(dshModelValue('hapi-cccccccc', 'deepseek-v4-flash'))
        // The home gateway is out of reach from there, so it is not mounted.
        expect(fresh.launch?.dsh?.routes.map((route) => route.route)).toEqual(['hapi-cccccccc'])
        // dsh's own default model on a machine where that route has no key: the same model on a catalog gateway.
        const remapped = buildSessionLaunchPlan({ catalog: c, machineId: 'm-work', agent: 'dsh', model: dshModelValue('deepseek-official', 'deepseek-v4-flash'), reachability })
        expect(remapped.model).toBe(dshModelValue('hapi-cccccccc', 'deepseek-v4-flash'))
        expect(remapped.sourceId).toBe(DS)
    })

    it('changes nothing for a machine the catalog does not answer for', () => {
        expect(plan('m-legacy', 'claude', null)).toEqual({ sourceId: null, ownGateway: false })
        expect(plan('m-legacy', 'dsh', dshModelValue('deepseek-official', 'deepseek-v4-flash'))).toEqual({ sourceId: null, ownGateway: false })
        expect(plan('m-nowhere', 'dsh', null)).toEqual({ sourceId: null, ownGateway: false })
    })

    it("lists for Claude Code: Default, then each gateway's ticked models, the machine's own first, unreachable ones greyed", () => {
        const rows = claudePickerRows(catalog(), 'm-home', reachability, { model: null, modelSourceId: null })
        expect(rows.map((row) => [row.value, row.available ?? true, row.unavailableReason ?? null])).toEqual([
            ['default', true, null],
            ['src_aaaaaaaa:glm-5.4[1m]', true, null],
            ['src_aaaaaaaa:glm-5.3-flash[1m]', true, null],
            ['src_bbbbbbbb:qwen4-max', false, 'network'],
            ['src_bbbbbbbb:glm-5.4', false, 'network'],
        ])
        // On default: only "Default" is the current row, not also the model it resolves to.
        expect(rows[0]).toMatchObject({ displayName: 'glm-5.4', isCurrent: true })
        expect(rows[1]?.isCurrent).toBeUndefined()
        expect(rows.every((row) => row.sourceId === undefined || row.sourceName !== undefined)).toBe(true)
        expect(rows[1]?.sourceName).toBe('Home gateway')
        // glm-5.3 and deepseek-v4-pro are dsh's, and deepseek-v4-pro is not ticked: none of them is Claude's to pick.
    })

    it('keeps the model a Claude session is on in its list, marked as current, even when it was unticked', () => {
        const current = { model: 'glm-5.4[1m]', modelSourceId: HOME }
        const rows = claudePickerRows(catalog(), 'm-home', reachability, current)
        expect(rows.filter((row) => row.isCurrent).map((row) => row.value)).toEqual(['src_aaaaaaaa:glm-5.4[1m]'])
        // glm-4.6 is on the home gateway and was never ticked.
        const unticked = claudePickerRows(catalog(), 'm-home', reachability, { model: 'glm-4.6[1m]', modelSourceId: HOME })
        expect(unticked.filter((row) => row.isCurrent)).toHaveLength(1)
        expect(unticked.find((row) => row.isCurrent)).toMatchObject({ value: 'src_aaaaaaaa:glm-4.6[1m]', sourceName: 'Home gateway', available: true })
    })

    it("lists for dsh: each gateway's ticked models on their route, the machine's own on dsh's fixed route", () => {
        const rows = dshPickerRows(catalog(), 'm-home', reachability, { model: dshModelValue('deepseek-official', 'deepseek-v4-pro'), modelSourceId: HOME })
        expect(rows.map((row) => [row.modelId, row.available ?? true, row.sourceName])).toEqual([
            [dshModelValue('deepseek-official', 'glm-5.4'), true, 'Home gateway'],
            [dshModelValue('deepseek-official', 'glm-5.3-flash'), true, 'Home gateway'],
            [dshModelValue('deepseek-official', 'glm-5.3'), true, 'Home gateway'],
            [dshModelValue('deepseek-official', 'deepseek-v4-pro'), true, 'Home gateway'],
            [dshModelValue('hapi-cccccccc', 'deepseek-v4-flash'), true, 'DeepSeek'],
        ])
        expect(rows.filter((row) => row.isCurrent).map((row) => row.modelId)).toEqual([dshModelValue('deepseek-official', 'deepseek-v4-pro')])
    })
})
