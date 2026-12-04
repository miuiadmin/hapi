import { afterEach, beforeEach, describe, expect, it } from 'bun:test'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { MACHINE_CAPABILITIES } from '@hapi/protocol'
import { dshModelValue, type CollectModelSetupResponse, type ProbeModelSourcesRequest } from '@hapi/protocol/modelCatalog'
import { __resetSettingsReadCacheForTests } from '../config/settings'
import { readModelCatalog } from '../config/modelCatalog'
import { RpcRegistry } from '../socket/rpcRegistry'
import { Store } from '../store'
import { ModelUnavailableError } from './modelCatalogService'
import type { RpcGateway } from './rpcGateway'
import { SyncEngine } from './syncEngine'

const HOME = 'https://home.example.com'
const WORK = 'https://work.example.com'
const report: CollectModelSetupResponse = {
    claude: { status: 'managed', baseUrl: HOME, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'fake-claude-key', seats: { ANTHROPIC_MODEL: 'glm-5.4[1m]', ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]' } },
    dsh: { status: 'managed', baseUrl: HOME, apiKey: 'fake-dsh-key', defaultModelId: 'glm-5.3', models: [{ id: 'glm-5.3' }] },
}
const workReport: CollectModelSetupResponse = {
    claude: { status: 'managed', baseUrl: WORK, authEnvName: 'ANTHROPIC_AUTH_TOKEN', apiKey: 'fake-work-key', seats: { ANTHROPIC_MODEL: 'qwen4-max' } },
    dsh: { status: 'managed', baseUrl: WORK, apiKey: 'fake-work-dsh-key', defaultModelId: 'qwen4-max', models: [{ id: 'qwen4-max' }] },
}

/**
 * The catalog as the hub's engine uses it: a runner registers, is read, its
 * pickers are answered by the hub, and a model picked from the list reaches
 * the session as a launch plan. Keys below are made up.
 */
describe('SyncEngine with the model catalog', () => {
    const dirs: string[] = []
    beforeEach(() => { __resetSettingsReadCacheForTests() })
    afterEach(() => {
        __resetSettingsReadCacheForTests()
        while (dirs.length > 0) rmSync(dirs.pop()!, { recursive: true, force: true })
    })

    function make() {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-model-catalog-engine-'))
        dirs.push(dir)
        const store = new Store(':memory:')
        const engine = new SyncEngine(store, {} as never, new RpcRegistry(), { broadcast() {} } as never)
        engine.stop()
        engine.setSettingsDataDirForTests(dir)
        const gateway = engine as unknown as { rpcGateway: RpcGateway }
        const calls = { listed: 0, configured: [] as Array<{ config: unknown; extra: unknown }>, spawned: [] as unknown[] }
        gateway.rpcGateway.collectModelSetup = async (machineId: string) => (machineId === 'm-work' ? workReport : report) as never
        gateway.rpcGateway.probeModelSources = async (machineId: string, request: ProbeModelSourcesRequest) => ({
            results: request.sources.map((source) => ({
                id: source.id,
                // The home machine cannot reach the company gateway.
                claude: machineId === 'm-home' && source.baseUrl === WORK
                    ? { state: 'unreachable', reasonCode: 'network' }
                    : { state: 'reachable', reasonCode: 'ok' },
                dsh: !source.dshKey
                    ? { state: 'skipped', reasonCode: 'no-key' }
                    : machineId === 'm-home' && source.baseUrl === WORK
                        ? { state: 'unreachable', reasonCode: 'network' }
                        : { state: 'reachable', reasonCode: 'ok' },
            })),
        }) as never
        gateway.rpcGateway.listClaudeModelsForMachine = (async () => {
            calls.listed += 1
            return { success: true, availableModels: [{ value: 'opus' }] }
        }) as never
        gateway.rpcGateway.listDshModelsForSession = (async () => ({
            success: true,
            effortOptions: [{ value: 'high', name: 'High' }],
            currentEffortId: 'high',
        })) as never
        gateway.rpcGateway.requestSessionConfig = (async (_sessionId: string, config: unknown, extra: unknown) => {
            calls.configured.push({ config, extra })
            return { applied: { model: (config as { model?: unknown }).model } }
        }) as never
        gateway.rpcGateway.spawnSession = (async (...args: unknown[]) => {
            calls.spawned.push(args)
            return { type: 'success', sessionId: 'spawned' }
        }) as never
        const addMachine = (machineId: string, capabilities: string[]): void => {
            store.machines.getOrCreateMachine(machineId, { host: `${machineId}.local`, platform: 'darwin', happyCliVersion: '0.36.7', displayName: machineId, workspaceRoots: ['/tmp'], capabilities }, null, 'default')
            engine.handleMachineAlive({ machineId, time: Date.now() })
        }
        addMachine('m-home', [MACHINE_CAPABILITIES.ModelCatalog])
        return { dir, store, engine, gateway, calls, addMachine }
    }

    it('answers a machine\'s pickers from the catalog once it was read, without asking the runner', async () => {
        const { dir, engine, calls } = make()
        // Not read yet: the runner is asked as before.
        expect(await engine.listClaudeModelsForMachine('m-home')).toEqual({ success: true, availableModels: [{ value: 'opus' }] })
        expect(calls.listed).toBe(1)

        await engine.getModelCatalog().collectMachine('m-home')
        const stored = await readModelCatalog(dir)
        const homeId = stored?.sources[0]?.id ?? ''
        // It is on disk, with the key, under the hub's other secrets.
        expect(stored?.sources[0]?.claude?.apiKey).toBe('fake-claude-key')
        expect(stored?.machines['m-home']?.claude?.ownSourceId).toBe(homeId)

        const claude = await engine.listClaudeModelsForMachine('m-home')
        expect(claude.catalogRevision).toBe(stored?.revision)
        expect((claude.availableModels ?? []).map((row) => [row.value, row.available ?? true])).toEqual([
            ['default', true],
            [`${homeId}:glm-5.4[1m]`, true],
            [`${homeId}:glm-5.3-flash[1m]`, true],
        ])
        expect(calls.listed).toBe(1)
        const dsh = await engine.listDshModelsForMachine('m-home')
        expect(dsh.availableModels?.map((row) => row.modelId)).toEqual([dshModelValue('deepseek-official', 'glm-5.3')])
    })

    it('moves a session to a model picked from the list: the agent gets its own model string and what to run on, the session remembers the gateway', async () => {
        const { store, engine, gateway, calls } = make()
        await engine.getModelCatalog().collectMachine('m-home')
        const homeId = (await engine.getModelCatalog().status()).catalog!.sources[0]!.id

        const session = engine.getOrCreateSession('catalog-claude', { path: '/tmp/project', host: 'm-home.local', flavor: 'claude', machineId: 'm-home', capabilities: { modelCatalogLaunch: true } }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(session.id) as { active: boolean }).active = true

        await engine.applySessionConfig(session.id, { model: `${homeId}:glm-5.4[1m]` })
        expect(calls.configured).toHaveLength(1)
        expect(calls.configured[0]?.config).toEqual({ model: 'glm-5.4[1m]' })
        const extra = calls.configured[0]?.extra as { respawn: boolean; launch: { catalogRevision: number; claude: { sourceId: string; env: Record<string, string> } } }
        expect(extra.respawn).toBe(true)
        expect(extra.launch.claude.sourceId).toBe(homeId)
        expect(extra.launch.claude.env).toMatchObject({
            ANTHROPIC_BASE_URL: HOME,
            ANTHROPIC_AUTH_TOKEN: 'fake-claude-key',
            ANTHROPIC_MODEL: 'glm-5.4[1m]',
            ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]',
        })

        const after = engine.getSession(session.id)
        expect(after?.model).toBe('glm-5.4[1m]')
        expect(after?.metadata?.modelSourceId).toBe(homeId)
        // Survives a hub restart.
        const restarted = new SyncEngine(store, {} as never, new RpcRegistry(), { broadcast() {} } as never)
        restarted.stop()
        expect(restarted.getSession(session.id)?.metadata?.modelSourceId).toBe(homeId)
        void gateway
    })

    it('refuses a model whose gateway the machine cannot reach, and tells the runner nothing', async () => {
        const { engine, calls, addMachine } = make()
        await engine.getModelCatalog().collectMachine('m-home')
        addMachine('m-work', [MACHINE_CAPABILITIES.ModelCatalog])
        await engine.getModelCatalog().collectMachine('m-work')
        const workId = (await engine.getModelCatalog().status()).catalog!.sources.find((source) => source.baseUrl === WORK)!.id

        const session = engine.getOrCreateSession('catalog-refused', { path: '/tmp/project', host: 'm-home.local', flavor: 'claude', machineId: 'm-home', capabilities: { modelCatalogLaunch: true } }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(session.id) as { active: boolean }).active = true
        await expect(engine.applySessionConfig(session.id, { model: `${workId}:qwen4-max` })).rejects.toBeInstanceOf(ModelUnavailableError)
        expect(calls.configured).toHaveLength(0)
        // The company gateway's models are greyed out on the home machine.
        const claude = await engine.listClaudeModelsForMachine('m-home')
        const greyed = claude.availableModels?.filter((row) => row.sourceId === workId)
        expect(greyed?.length).toBeGreaterThan(0)
        expect(greyed?.every((row) => row.available === false && row.unavailableReason === 'network')).toBe(true)

        // The same for dsh: a route this machine cannot reach is refused, and the runner is told nothing.
        const dshSession = engine.getOrCreateSession('catalog-refused-dsh', { path: '/tmp/project', host: 'm-home.local', flavor: 'dsh', machineId: 'm-home', capabilities: { modelCatalogLaunch: true } }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(dshSession.id) as { active: boolean }).active = true
        await expect(engine.applySessionConfig(dshSession.id, { model: dshModelValue(`hapi-${workId.slice(4)}`, 'qwen4-max') })).rejects.toMatchObject({ reasonCode: 'network' })
        expect(calls.configured).toHaveLength(0)
    })

    it('keeps a dsh session\'s live reasoning efforts next to the catalog list, and hands dsh its routes', async () => {
        const { engine, calls } = make()
        await engine.getModelCatalog().collectMachine('m-home')
        const session = engine.getOrCreateSession('catalog-dsh', { path: '/tmp/project', host: 'm-home.local', flavor: 'dsh', machineId: 'm-home', capabilities: { modelCatalogLaunch: true } }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(session.id) as { active: boolean }).active = true
        const models = await engine.listDshModelsForSession(session.id)
        expect(models.catalogRevision).toBeDefined()
        expect(models.effortOptions).toEqual([{ value: 'high', name: 'High' }])
        expect(models.availableModels?.[0]?.modelId).toBe(dshModelValue('deepseek-official', 'glm-5.3'))
        // The session was never switched: nothing is marked as its current model.
        expect(models.availableModels?.[0]?.isCurrent).toBeUndefined()
        await engine.applySessionConfig(session.id, { model: dshModelValue('deepseek-official', 'glm-5.3') })
        expect(calls.configured[0]?.extra).toBeUndefined()
        expect(engine.getSession(session.id)?.metadata?.modelSourceId).toBe((await engine.getModelCatalog().status()).catalog!.sources[0]!.id)
    })

    it('leaves a runner that cannot be read exactly as it was', async () => {
        const { engine, calls, addMachine } = make()
        addMachine('m-old', [MACHINE_CAPABILITIES.AgentModelConfig])
        await engine.getModelCatalog().collectMachine('m-old')
        expect((await engine.getModelCatalog().status()).machines.find((row) => row.machineId === 'm-old')?.claude.status).toBe('old-runner')
        expect(await engine.listClaudeModelsForMachine('m-old')).toEqual({ success: true, availableModels: [{ value: 'opus' }] })
        const session = engine.getOrCreateSession('old-runner-session', { path: '/tmp/project', host: 'm-old.local', flavor: 'claude', machineId: 'm-old', capabilities: { modelCatalogLaunch: true } }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(session.id) as { active: boolean }).active = true
        await engine.applySessionConfig(session.id, { model: 'opus' })
        expect(calls.configured).toEqual([{ config: { model: 'opus' }, extra: undefined }])
    })

    it('leaves a session whose agent process predates the catalog on its own gateway: models of it switch, models of another gateway are refused', async () => {
        const { engine, gateway, calls, addMachine } = make()
        await engine.getModelCatalog().collectMachine('m-home')
        const sources = (await engine.getModelCatalog().status()).catalog!.sources
        const homeId = sources.find((source) => source.baseUrl === HOME)!.id
        gateway.rpcGateway.listDshModelsForSession = (async () => ({ success: true, availableModels: [{ modelId: dshModelValue('deepseek-official', 'glm-5.3') }], currentModelId: dshModelValue('deepseek-official', 'glm-5.3') })) as never

        const session = engine.getOrCreateSession('started-before-catalog', { path: '/tmp/project', host: 'm-home.local', flavor: 'claude', machineId: 'm-home' }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(session.id) as { active: boolean }).active = true

        // Its own gateway's model: switched as before, with no launch plan (the process would not understand one).
        await engine.applySessionConfig(session.id, { model: `${homeId}:glm-5.4[1m]` })
        expect(calls.configured).toEqual([{ config: { model: 'glm-5.4[1m]' }, extra: undefined }])

        // The same on the hub is what the machine uses for dsh: its list is the live one.
        const dshSession = engine.getOrCreateSession('started-before-catalog-dsh', { path: '/tmp/project', host: 'm-home.local', flavor: 'dsh', machineId: 'm-home' }, { requests: {}, completedRequests: {} }, 'default')
        const models = await engine.listDshModelsForSession(dshSession.id)
        expect(models.catalogRevision).toBeUndefined()
        expect(models.availableModels?.map((row) => row.modelId)).toEqual([dshModelValue('deepseek-official', 'glm-5.3')])

        // From the company machine the home gateway is in reach, but a process from before the catalog cannot be moved onto it.
        addMachine('m-work', [MACHINE_CAPABILITIES.ModelCatalog])
        await engine.getModelCatalog().collectMachine('m-work')
        const homeSource = (await engine.getModelCatalog().status()).catalog!.sources.find((source) => source.baseUrl === HOME)!.id
        const workSession = engine.getOrCreateSession('started-before-catalog-work', { path: '/tmp/project', host: 'm-work.local', flavor: 'claude', machineId: 'm-work' }, { requests: {}, completedRequests: {} }, 'default')
        ;(engine.getSession(workSession.id) as { active: boolean }).active = true
        const before = calls.configured.length
        await expect(engine.applySessionConfig(workSession.id, { model: `${homeSource}:glm-5.4[1m]` })).rejects.toMatchObject({ reasonCode: 'session-started-before-catalog' })
        expect(calls.configured).toHaveLength(before)

        // The same session, started again by a runner that knows the catalog (its wrapper says so): the pick goes through.
        const metadata = engine.getSession(workSession.id)!.metadata as { capabilities?: Record<string, unknown> }
        metadata.capabilities = { ...metadata.capabilities, modelCatalogLaunch: true }
        await engine.applySessionConfig(workSession.id, { model: `${homeSource}:glm-5.4[1m]` })
        expect(calls.configured[before]?.config).toEqual({ model: 'glm-5.4[1m]' })
        expect((calls.configured[before]?.extra as { launch?: { claude?: { sourceId?: string } } })?.launch?.claude?.sourceId).toBe(homeSource)
    })
})
