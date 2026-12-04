import { afterEach, beforeEach, describe, expect, it, spyOn } from 'bun:test'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { MACHINE_CAPABILITIES } from '@hapi/protocol'
import { claudeCatalogValue, dshModelValue, type CollectModelSetupResponse, type ModelCatalog, type ProbeModelSourcesRequest, type ProbeModelSourcesResponse } from '@hapi/protocol/modelCatalog'
import { __resetSettingsReadCacheForTests } from '../config/settings'
import type { Machine } from './machineCache'
import { ModelCatalogService, type ModelCatalogServiceDeps } from './modelCatalogService'

const HOME = 'https://home.example.com'
const WORK = 'https://work.example.com'
const CLAUDE_KEY = 'claude-key-0001'
const DSH_KEY = 'dsh-key-0001'
const WORK_KEY = 'work-key-0001'

function machine(id: string, options: { capable?: boolean; active?: boolean; namespace?: string; name?: string } = {}): Machine {
    return {
        id,
        namespace: options.namespace ?? 'default',
        active: options.active ?? true,
        metadata: { host: `${id}.local`, displayName: options.name ?? id, capabilities: options.capable === false ? [] : [MACHINE_CAPABILITIES.ModelCatalog] },
    } as unknown as Machine
}

const homeReport: CollectModelSetupResponse = {
    claude: { status: 'managed', baseUrl: HOME, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: CLAUDE_KEY, seats: { ANTHROPIC_MODEL: 'glm-5.4[1m]', ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]' } },
    dsh: { status: 'managed', baseUrl: HOME, apiKey: DSH_KEY, defaultModelId: 'glm-5.3', models: [{ id: 'glm-5.3' }, { id: 'deepseek-v4-pro' }] },
}
const workReport: CollectModelSetupResponse = {
    claude: { status: 'managed', baseUrl: WORK, authEnvName: 'ANTHROPIC_API_KEY', apiKey: WORK_KEY, seats: { ANTHROPIC_MODEL: 'qwen4-max' } },
    dsh: { status: 'unconfigured', baseUrl: null, apiKey: null, defaultModelId: null, models: [] },
}

interface Harness {
    dir: string
    service: ModelCatalogService
    machines: Map<string, Machine>
    collectCalls: string[]
    probeCalls: Array<{ machineId: string; request: ProbeModelSourcesRequest }>
    collect: (machineId: string) => Promise<CollectModelSetupResponse>
    probe: (machineId: string, request: ProbeModelSourcesRequest) => Promise<ProbeModelSourcesResponse>
    changed: number[]
    clock: { now: number }
}

const dirs: string[] = []

/** A service on a temporary settings file. The machines answer as real ones would: from home the company gateway is out of reach. */
function setup(overrides: Partial<Pick<ModelCatalogServiceDeps, 'collect' | 'probe' | 'onCatalogChanged'>> = {}): Harness {
    const dir = mkdtempSync(join(tmpdir(), 'hapi-model-catalog-service-'))
    dirs.push(dir)
    const harness: Harness = {
        dir,
        service: null as unknown as ModelCatalogService,
        machines: new Map([['m-home', machine('m-home', { name: '家里' })], ['m-work', machine('m-work', { name: '公司' })], ['m-old', machine('m-old', { capable: false })]]),
        collectCalls: [],
        probeCalls: [],
        changed: [],
        clock: { now: 1_000 },
        collect: async (machineId) => {
            harness.collectCalls.push(machineId)
            return machineId === 'm-work' ? workReport : homeReport
        },
        probe: async (machineId, request) => {
            harness.probeCalls.push({ machineId, request })
            return {
                results: request.sources.map((source) => ({
                    id: source.id,
                    claude: machineId === 'm-home' && source.baseUrl === WORK
                        ? { state: 'unreachable', reasonCode: 'network' }
                        : source.claudeKey
                            ? { state: 'reachable', reasonCode: 'ok', httpStatus: 200, listedModelIds: [`${source.id}-listed-claude`] }
                            : { state: 'skipped', reasonCode: 'no-key' },
                    dsh: source.dshKey
                        ? { state: 'reachable', reasonCode: 'ok', listedModelIds: [`${source.id}-listed-dsh`] }
                        : { state: 'skipped', reasonCode: 'no-key' },
                })),
            }
        },
    }
    const deps: ModelCatalogServiceDeps = {
        dataDir: () => harness.dir,
        collect: harness.collect,
        probe: harness.probe,
        listMachines: () => [...harness.machines.values()],
        getMachine: (machineId) => harness.machines.get(machineId),
        getSession: () => undefined,
        onCatalogChanged: () => { harness.changed.push(1) },
        now: () => harness.clock.now,
        ...overrides,
    }
    harness.service = new ModelCatalogService(deps)
    return harness
}

async function until(condition: () => boolean, label: string): Promise<void> {
    const started = Date.now()
    while (!condition()) {
        if (Date.now() - started > 3000) throw new Error(`timed out waiting for ${label}`)
        await new Promise((resolve) => setTimeout(resolve, 5))
    }
}

describe('model catalog service', () => {
    beforeEach(() => { __resetSettingsReadCacheForTests() })
    afterEach(() => {
        __resetSettingsReadCacheForTests()
        while (dirs.length > 0) rmSync(dirs.pop()!, { recursive: true, force: true })
    })

    it('reads a runner the first time it offers to be read, and only then', async () => {
        const h = setup()
        h.service.handleRpcRegister({ machineId: 'm-home', method: 'collect-model-setup', namespace: 'default' })
        h.service.handleRpcRegister({ machineId: 'm-home', method: 'collect-model-setup', namespace: 'default' })
        h.service.handleRpcRegister({ machineId: 'm-home', method: 'spawn-happy-session', namespace: 'default' })
        h.service.handleRpcRegister({ machineId: 'm-work', method: 'collect-model-setup', namespace: 'team-x' })
        h.service.handleRpcRegister({ machineId: 'm-old', method: 'collect-model-setup', namespace: 'default' })
        await until(() => h.probeCalls.length >= 1 && h.collectCalls.length === 1, 'the first read')
        await new Promise((resolve) => setTimeout(resolve, 20))

        expect(h.collectCalls).toEqual(['m-home'])
        const status = await h.service.status()
        expect(status.catalog?.sources.map((source) => [source.name, source.baseUrl, source.claudeKeyHint, source.dshKeyHint])).toEqual([
            ['家里的网关', HOME, '••••0001', '••••0001'],
        ])
        expect(status.machines.map((m) => [m.machineId, m.name, m.capable, m.claude.status, m.dsh.status])).toEqual([
            ['m-home', '家里', true, 'managed', 'managed'],
            ['m-work', '公司', true, 'not-collected', 'not-collected'],
            ['m-old', 'm-old', false, 'old-runner', 'old-runner'],
        ])
        // The gateway was tried from the machine right after reading it, with both keys.
        expect(h.probeCalls).toHaveLength(1)
        expect(h.probeCalls[0]?.request.sources).toHaveLength(1)
        expect(h.probeCalls[0]?.request.sources[0]).toMatchObject({ claudeKey: CLAUDE_KEY, dshKey: DSH_KEY, probeModel: 'glm-5.4[1m]' })
        expect(h.changed.length).toBeGreaterThan(0)
    })

    it('reads a machine again after a week, and whenever asked', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        expect(h.collectCalls).toEqual(['m-home'])
        await h.service.ensureCollected('m-home')
        expect(h.collectCalls).toEqual(['m-home'])
        h.clock.now += 8 * 24 * 3600 * 1000
        await h.service.ensureCollected('m-home')
        expect(h.collectCalls).toEqual(['m-home', 'm-home'])
        await h.service.collectMachine('m-home')
        expect(h.collectCalls).toEqual(['m-home', 'm-home', 'm-home'])
        // A runner that cannot be read is not asked.
        await h.service.collectMachine('m-old')
        expect(h.collectCalls).toHaveLength(3)
    })

    it('keeps what the gateways listed, and does not call it a change when nothing changed', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        const changes = h.changed.length
        const status = await h.service.status()
        const home = status.catalog?.sources[0]!.id
        expect(status.catalog?.models.map((model) => [model.model, model.shownInPicker, model.origin, model.agents])).toEqual([
            // What the machine runs on today is shown from the start, for the agent that runs on it.
            ['glm-5.4', true, 'machine', ['claude']],
            ['glm-5.3-flash', true, 'machine', ['claude']],
            ['glm-5.3', true, 'machine', ['dsh']],
            ['deepseek-v4-pro', false, 'machine', ['dsh']],
            // What the gateway listed stays hidden until ticked.
            [`${home}-listed-claude`, false, 'discovered', ['claude']],
            [`${home}-listed-dsh`, false, 'discovered', ['dsh']],
        ])
        // Probing again with the same answers changes nothing: no new revision, no notification.
        await h.service.probeMachine('m-home', true)
        expect(h.changed.length).toBe(changes)
        expect((await h.service.status())?.catalog?.revision).toBe(status.catalog?.revision)
    })

    it('answers the pickers of the machines it has read, and only theirs', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        const claude = await h.service.listClaudeModels('m-home')
        expect(claude?.catalogRevision).toBeDefined()
        expect(claude?.availableModels?.map((row) => row.value)).toEqual(['default', claudeCatalogValue(claude!.availableModels![1]!.sourceId!, 'glm-5.4[1m]'), claudeCatalogValue(claude!.availableModels![1]!.sourceId!, 'glm-5.3-flash[1m]')])
        // dsh's own list has one model shown (its default); deepseek-v4-pro is kept hidden.
        expect((await h.service.listDshModels('m-home'))?.availableModels?.map((row) => row.modelId)).toEqual([
            dshModelValue('deepseek-official', 'glm-5.3'),
        ])
        // Not read yet, and a runner without the capability.
        expect(await h.service.listClaudeModels('m-work')).toBeNull()
        expect(await h.service.listDshModels('m-work')).toBeNull()
        h.machines.set('m-old', machine('m-old', { capable: false }))
        expect(await h.service.listClaudeModels('m-old')).toBeNull()
        // Once read, a machine with nothing of its own is answered too.
        await h.service.collectMachine('m-work')
        expect((await h.service.listClaudeModels('m-work'))?.availableModels?.length).toBeGreaterThan(1)
    })

    it('tells a session what to start with, and refuses a gateway the machine cannot reach', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        await h.service.collectMachine('m-work')
        const home = (await h.service.status()).catalog!.sources.find((source) => source.baseUrl === HOME)!.id
        const work = (await h.service.status()).catalog!.sources.find((source) => source.baseUrl === WORK)!.id

        const plan = await h.service.planFor({ machineId: 'm-home', agent: 'claude', model: claudeCatalogValue(home, 'glm-5.4[1m]') })
        expect(plan?.model).toBe('glm-5.4[1m]')
        expect(plan?.launch?.claude).toMatchObject({ sourceId: home, env: { ANTHROPIC_BASE_URL: HOME, ANTHROPIC_AUTH_TOKEN: CLAUDE_KEY, ANTHROPIC_MODEL: 'glm-5.4[1m]' } })
        expect(plan?.launch?.dsh).toBeUndefined()

        // No other gateway holds a dsh key: there is nothing to mount, so dsh is started as the machine has it.
        const dshPlan = await h.service.planFor({ machineId: 'm-home', agent: 'dsh', model: null })
        expect(dshPlan?.launch).toBeUndefined()
        expect(dshPlan?.sourceId).toBe(home)

        // The company gateway cannot be reached from home: a pick of it is refused, not silently replaced.
        const refused = await h.service.planFor({ machineId: 'm-home', agent: 'claude', model: claudeCatalogValue(work, 'qwen4-max') })
        expect(refused?.unavailable).toEqual({ model: 'qwen4-max', reasonCode: 'network' })
        expect(refused?.launch).toBeUndefined()
        // Other agents and machines the catalog does not answer for get nothing.
        expect(await h.service.planFor({ machineId: 'm-home', agent: 'codex', model: null })).toBeNull()
        expect(await h.service.planFor({ machineId: 'm-old', agent: 'claude', model: null })).toBeNull()
    })

    it('never shows or logs a key', async () => {
        const warnings: string[] = []
        const spy = spyOn(console, 'warn').mockImplementation((...args: unknown[]) => { warnings.push(args.map(String).join(' ')) })
        try {
            const h = setup({
                // A runner that cannot be read says why; the service passes the reason on and nothing else.
                collect: async () => { throw new Error(`runner did not answer (${CLAUDE_KEY.length} characters were not sent)`) },
                probe: async () => { throw new Error(`probe failed (${DSH_KEY.length} characters)`) },
            })
            await h.service.collectMachine('m-home')
            expect(warnings.join('\n')).toContain('could not read the gateways and models of machine m-home')
        } finally {
            spy.mockRestore()
        }

        const h = setup()
        await h.service.collectMachine('m-home')
        await h.service.collectMachine('m-work')
        const sourceOf = (url: string) => (h.service as unknown as { catalog: ModelCatalog | null }).catalog?.sources.find((source) => source.baseUrl === url)?.id as string
        const shown = JSON.stringify(await h.service.status())
            + JSON.stringify(await h.service.listClaudeModels('m-home'))
            + JSON.stringify(await h.service.listDshModels('m-home'))
        expect(shown).not.toContain(CLAUDE_KEY)
        expect(shown).not.toContain(DSH_KEY)
        expect(shown).not.toContain(WORK_KEY)
        expect(shown).toContain('••••0001')
        expect(warnings.join('\n')).not.toContain(CLAUDE_KEY)
        // The one place a key is meant to be: the launch plan the hub hands a runner.
        const plan = await h.service.planFor({ machineId: 'm-home', agent: 'claude', model: claudeCatalogValue(sourceOf(HOME), 'glm-5.4[1m]') })
        expect(plan?.launch?.claude?.env.ANTHROPIC_AUTH_TOKEN).toBe(CLAUDE_KEY)
    })

    it('lets the owner tick, add, rename and replace a key, and leaves a replaced key alone when the machine is read again', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        const before = await h.service.status()
        const home = before.catalog!.sources[0]!.id
        const hidden = before.catalog!.models.find((model) => model.model === 'deepseek-v4-pro')!

        const shown = await h.service.setShown({ ids: [hidden.id], shown: true })
        expect(shown.catalog?.models.find((model) => model.id === hidden.id)?.shownInPicker).toBe(true)
        expect(shown.catalog?.revision).toBe(before.catalog!.revision + 1)

        const added = await h.service.addModel({ sourceId: home, model: 'glm-4.6', name: 'GLM 4.6' })
        expect(added.catalog?.models.find((model) => model.model === 'glm-4.6')).toMatchObject({ shownInPicker: true, origin: 'manual', agents: ['claude', 'dsh'], name: 'GLM 4.6' })

        const renamed = await h.service.updateModel(hidden.id, { name: 'DeepSeek Pro' })
        expect(renamed.catalog?.models.find((model) => model.id === hidden.id)?.name).toBe('DeepSeek Pro')

        const rekeyed = await h.service.updateSource(home, { claudeKey: 'owner-key-4321', name: 'My gateway' })
        expect(rekeyed.catalog?.sources[0]).toMatchObject({ name: 'My gateway', claudeKeyHint: '••••4321', claude: { keyEdited: true } })
        // Reading the machine again must not put the machine's old key back.
        await h.service.collectMachine('m-home')
        const again = await h.service.status()
        expect(again.catalog?.sources[0]?.claudeKeyHint).toBe('••••4321')
        expect(again.catalog?.sources[0]?.name).toBe('My gateway')
        await expect(h.service.updateSource('src_zzzzzzzz', { name: 'x' })).rejects.toThrow('Gateway not found')
        await expect(h.service.addModel({ sourceId: 'src_zzzzzzzz', model: 'x' })).rejects.toThrow()
    })

    it('switches off cleanly: the catalog is gone and nothing is answered any more', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        expect(h.service.present).toBe(true)
        const off = await h.service.disable()
        expect(off.catalog).toBeNull()
        expect(off.disabled).toBe(true)
        expect(h.service.present).toBe(false)
        expect(await h.service.listClaudeModels('m-home')).toBeNull()
        expect(await h.service.planFor({ machineId: 'm-home', agent: 'claude', model: null })).toBeNull()
    })

    it('stays off: a runner that registers again, a new one, a heartbeat and a restart of the hub do not bring the catalog back', async () => {
        const h = setup()
        await h.service.collectMachine('m-home')
        await h.service.disable()
        h.collectCalls.length = 0

        // Runners registering (the same one after a restart, and a new one), and heartbeats.
        h.service.handleRpcRegister({ machineId: 'm-home', method: 'collect-model-setup', namespace: 'default' })
        h.service.handleRpcRegister({ machineId: 'm-work', method: 'collect-model-setup', namespace: 'default' })
        h.service.handleMachineAlive('m-home', true)
        h.service.handleMachineAlive('m-work', true)
        await new Promise((resolve) => setTimeout(resolve, 30))

        expect(h.collectCalls).toEqual([])
        expect(h.service.present).toBe(false)
        expect(await h.service.status()).toMatchObject({ catalog: null, disabled: true })
        expect((await h.service.status()).machines.find((m) => m.machineId === 'm-home')?.claude.status).toBe('not-collected')

        // The hub itself restarts: read from the same settings file, still off.
        __resetSettingsReadCacheForTests()
        const restarted = new ModelCatalogService({
            dataDir: () => h.dir,
            getMachine: (machineId: string) => h.machines.get(machineId),
            listMachines: () => [...h.machines.values()],
            getSession: () => undefined,
            onCatalogChanged: () => {},
            now: () => h.clock.now,
            collect: h.collect,
            probe: h.probe,
        } as unknown as ModelCatalogServiceDeps)
        h.service = restarted
        restarted.handleRpcRegister({ machineId: 'm-home', method: 'collect-model-setup', namespace: 'default' })
        await new Promise((resolve) => setTimeout(resolve, 30))
        expect(restarted.present).toBe(false)
        expect(h.collectCalls).toEqual([])
        expect(await restarted.status()).toMatchObject({ catalog: null, disabled: true })

        // Only the owner reading a machine from the page switches it back on.
        await restarted.collectMachine('m-home', { byOwner: true })
        // The other machine that is up is read again as well, so the list is whole at once; a runner that cannot be read is not asked.
        await until(() => h.collectCalls.includes('m-work'), 'the other machine to be read again too')
        await new Promise((resolve) => setTimeout(resolve, 20))
        const back = await restarted.status()
        expect(back.disabled).toBe(false)
        expect(back.catalog?.sources.map((source) => source.baseUrl).sort()).toEqual([HOME, WORK].sort())
        expect(back.machines.find((m) => m.machineId === 'm-work')?.claude.status).toBe('managed')
        expect(h.collectCalls).not.toContain('m-old')
        expect(restarted.present).toBe(true)
    })
})
