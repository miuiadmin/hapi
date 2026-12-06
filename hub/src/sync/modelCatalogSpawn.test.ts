import { afterEach, beforeEach, describe, expect, it } from 'bun:test'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { MACHINE_CAPABILITIES } from '@hapi/protocol'
import type { CollectModelSetupV2Response, ModelLaunchPlan, ProbeModelSourcesRequest } from '@hapi/protocol/modelCatalog'
import { __resetSettingsReadCacheForTests } from '../config/settings'
import { readModelCatalog } from '../config/modelCatalog'
import { ModelRelayService } from '../relay/modelRelay'
import { RpcRegistry } from '../socket/rpcRegistry'
import { Store } from '../store'
import type { RpcGateway } from './rpcGateway'
import { SyncEngine } from './syncEngine'

const HOME = 'https://home.example.com'
const WORK = 'https://work.example.com'

/**
 * Two machines, each with a Claude gateway and a dsh gateway of its own. Both Claude gateways offer
 * `shared-model` (the same name on two gateways); each has a model of its own. The home machine's
 * default Claude model is `home-only`.
 */
function report(which: 'home' | 'work', baseUrl: string): CollectModelSetupV2Response {
    return {
        claude: {
            status: 'managed', baseUrl, authEnvName: 'ANTHROPIC_AUTH_TOKEN', hasKey: true,
            seats: { ANTHROPIC_MODEL: `${which}-only`, ANTHROPIC_DEFAULT_SONNET_MODEL: 'shared-model' },
        },
        dsh: { status: 'managed', baseUrl, hasKey: true, defaultModelId: `${which}-dsh-default`, models: [{ id: `${which}-dsh-default` }, { id: 'd-shared' }] },
    }
}
const RELAY_RUNNER = [MACHINE_CAPABILITIES.ModelCatalog, MACHINE_CAPABILITIES.ModelRelay]
const WRAPPER_OF_THIS_BUILD = { modelCatalogLaunch: true, modelRelay: true }

/** What was sent to a machine's runner, in order. */
type Sent = { method: string; params: Record<string, unknown> }

describe('how a session of the model catalog starts, reopens and forks', () => {
    const dirs: string[] = []
    beforeEach(() => { __resetSettingsReadCacheForTests() })
    afterEach(() => {
        __resetSettingsReadCacheForTests()
        while (dirs.length > 0) rmSync(dirs.pop()!, { recursive: true, force: true })
    })

    function make(workAddress = WORK) {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-catalog-spawn-'))
        dirs.push(dir)
        const store = new Store(':memory:')
        const engine = new SyncEngine(store, {} as never, new RpcRegistry(), { broadcast() {} } as never)
        engine.stop()
        engine.setSettingsDataDirForTests(dir)
        engine.setModelRelay(new ModelRelayService({ dataDir: dir }))
        const gateway = (engine as unknown as { rpcGateway: RpcGateway }).rpcGateway
        gateway.collectModelSetup = async (machineId: string) => structuredClone(report(machineId === 'm-work' ? 'work' : 'home', machineId === 'm-work' ? workAddress : HOME)) as never
        gateway.probeModelSources = async (_machineId: string, request: ProbeModelSourcesRequest) => ({
            results: request.sources.map((source) => ({
                id: source.id,
                claude: { state: 'reachable', reasonCode: 'ok' },
                dsh: { state: 'reachable', reasonCode: 'ok' },
            })),
        }) as never
        const sent: Sent[] = []
        const rpcCall = gateway as unknown as { rpcCall: (method: string, params: unknown) => Promise<unknown> }
        rpcCall.rpcCall = (async (method: string, params: unknown) => {
            sent.push({ method, params: params as Record<string, unknown> })
            return { type: 'success', sessionId: (params as { sessionId?: string }).sessionId }
        }) as never
        const configured: Array<{ sessionId: string; config: unknown; extra: unknown }> = []
        gateway.requestSessionConfig = (async (sessionId: string, config: unknown, extra: unknown) => {
            configured.push({ sessionId, config, extra })
            return { applied: { model: (config as { model?: unknown }).model ?? 'as-before' } }
        }) as never
        // No process answers in these tests: a session is taken to be up as soon as the runner said it started one.
        ;(engine as unknown as { waitForSessionActive: (sessionId: string) => Promise<boolean> }).waitForSessionActive = async () => true
        for (const id of ['m-home', 'm-work']) {
            store.machines.getOrCreateMachine(id, { host: `${id}.local`, platform: 'darwin', happyCliVersion: '0.36.7', displayName: id, workspaceRoots: ['/tmp'], capabilities: RELAY_RUNNER }, null, 'default')
            engine.handleMachineAlive({ machineId: id, time: Date.now() })
        }
        const sourceAt = async (baseUrl: string): Promise<string> => (await readModelCatalog(dir))!.sources.find((source) => source.baseUrl === baseUrl)!.id
        /** A session of the home machine whose process is of this build; `capabilities` adds to what it says it can do. */
        const session = (key: string, flavor: 'claude' | 'dsh', metadata: Record<string, unknown> = {}, capabilities: Record<string, unknown> = {}) => {
            const created = engine.getOrCreateSession(key, { path: '/tmp/project', host: 'm-home.local', machineId: 'm-home', flavor, capabilities: { ...WRAPPER_OF_THIS_BUILD, ...capabilities }, ...metadata }, { requests: {}, completedRequests: {} }, 'default')
            return engine.getSession(created.id)!
        }
        /** The company machine goes away; nothing else changes. */
        const workOffline = (): void => {
            ;(engine as unknown as { machineCache: { expireInactive: (now: number) => void } }).machineCache.expireInactive(Date.now() + 60_000)
        }
        const workOnline = (): void => { engine.handleMachineAlive({ machineId: 'm-work', time: Date.now() }) }
        const spawns = (): Sent[] => sent.filter((call) => call.method.endsWith(':spawn-happy-session'))
        return { dir, store, engine, gateway, sent, configured, sourceAt, session, workOffline, workOnline, spawns }
    }

    const lastSpawn = (spawns: Sent[]) => spawns.at(-1)!.params as { model?: string; launch?: ModelLaunchPlan; sessionId?: string }

    it('a new Claude session remembers the gateway it was started on, through its first keepalive and a reopen', async () => {
        const { engine, gateway, sourceAt, spawns } = make()
        await engine.getModelCatalog().collectMachine('m-home')
        await engine.getModelCatalog().collectMachine('m-work')
        const workId = await sourceAt(WORK)

        const spawned = await engine.spawnSession('m-home', '/tmp/project', 'claude', `${workId}:shared-model`,
            undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined,
            undefined, undefined, 'remote', 'default', undefined, { reservedSessionId: 'a0000000-0000-4000-8000-000000000001' })
        expect(spawned.type).toBe('success')
        expect(lastSpawn(spawns()).launch?.claude?.sourceId).toBe(workId)
        // The session's row says which gateway its model is on, as it does after a model switch.
        expect(engine.getSession('a0000000-0000-4000-8000-000000000001')?.metadata?.modelSourceId).toBe(workId)

        // The wrapper's first step is to take the preallocated row over with a snapshot of its own metadata,
        // which knows nothing of the catalog: what the hub wrote for its own account stays.
        engine.adoptPreallocatedSession('a0000000-0000-4000-8000-000000000001', 'cli-tag-of-the-wrapper', {
            path: '/tmp/project', host: 'm-home.local', machineId: 'm-home', flavor: 'claude', startedBy: 'runner',
        }, { requests: {}, completedRequests: {} }, 'default', 'shared-model')
        expect(engine.getSession('a0000000-0000-4000-8000-000000000001')?.metadata?.modelSourceId).toBe(workId)

        // The wrapper's first keepalive reports the model in the agent's own words, which names no gateway.
        engine.handleSessionAlive({ sid: 'a0000000-0000-4000-8000-000000000001', time: Date.now(), model: 'shared-model' })
        expect(engine.getSession('a0000000-0000-4000-8000-000000000001')?.model).toBe('shared-model')
        expect(engine.getSession('a0000000-0000-4000-8000-000000000001')?.metadata?.modelSourceId).toBe(workId)

        // Reopened while the other machine is up: the same gateway, not the home machine's model of the same name.
        const row = engine.getSession('a0000000-0000-4000-8000-000000000001')!
        await gateway.spawnSession('m-home', '/tmp/project', 'claude', row.model ?? undefined,
            undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined,
            row.id, undefined, undefined, undefined, undefined, undefined, undefined)
        expect(lastSpawn(spawns()).launch?.claude).toMatchObject({ sourceId: workId, keyHere: false, env: { ANTHROPIC_MODEL: 'shared-model' } })
    })

    it('a session forked from one on another machine\'s gateway starts on that gateway too', async () => {
        const { engine, gateway, sourceAt, session, spawns } = make()
        await engine.getModelCatalog().collectMachine('m-home')
        await engine.getModelCatalog().collectMachine('m-work')
        const workId = await sourceAt(WORK)
        gateway.forkConversation = (async () => ({ nativeSessionId: 'forked-native-session' })) as never

        const parent = session('fork-parent', 'claude', { startedBy: 'runner' }, { conversationHistory: { forkCurrent: true } })
        ;(engine.getSession(parent.id) as { active: boolean }).active = true
        await engine.applySessionConfig(parent.id, { model: `${workId}:shared-model` })
        expect(engine.getSession(parent.id)?.metadata?.modelSourceId).toBe(workId)

        const forked = await engine.forkConversation(parent.id, 'default')
        expect(forked.type, forked.type === 'error' ? forked.message : undefined).toBe('success')
        if (forked.type !== 'success') return
        // The child's row carries the parent's gateway, and its process is started on it.
        expect(engine.getSession(forked.sessionId)?.metadata?.modelSourceId).toBe(workId)
        const spawn = spawns().at(-1)!.params as { model?: string; launch?: ModelLaunchPlan }
        expect(spawn.model).toBe('shared-model')
        expect(spawn.launch?.claude?.sourceId).toBe(workId)
    })
})
