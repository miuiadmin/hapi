import { afterEach, describe, expect, it, spyOn } from 'bun:test'
import { MACHINE_CAPABILITIES } from '@hapi/protocol'
import type { Session } from '@hapi/protocol/types'
import { RpcRegistry } from '../socket/rpcRegistry'
import { Store } from '../store'
import type { Machine } from './machineCache'
import type { RpcGateway } from './rpcGateway'
import { SyncEngine, type RestartRun } from './syncEngine'

/**
 * "Restart all sessions" at the hub's engine: one session's process ended and the session opened again in a process of
 * the build its machine's runner starts now, the same for a batch of them, and what is owed a session whose restart a
 * hub process did not live to finish.
 *
 * Everything the runner would do is a stub: the machine is a row, its runner a set of replaced calls. `hostPid` and
 * `startedCliMtimeMs` are written the way a new CLI writes them — into the store, from where the engine reads them —
 * because that is what tells a process that came from the one that was ended.
 */

const delay = (ms: number): Promise<void> => new Promise((resolve) => setTimeout(resolve, ms))

/** Build the machine's runner started from, installed on it now: the process a restart is to be of. */
const BUILD = 200
/** The build the sessions of most of these tests run in: the one before it. */
const OLD_BUILD = 100

type Internals = {
    rpcGateway: RpcGateway
    sessionCache: { refreshSession(sessionId: string): unknown }
    machineCache: { getMachine(machineId: string): Machine }
    inFlightDshRecycles: Map<string, Promise<boolean>>
    dshProcessesReplaced: Map<string, string>
    dshRecycleAttempts: Map<string, number>
    dshRecycleRetryAt: Map<string, number>
    resumeEndedSession(session: Session, before: { hostPid?: number; hostStartMarker?: string }, opts?: { confirmProcess?: boolean }): Promise<boolean>
    waitForNewProcess(sessionId: string, before: { hostPid?: number; hostStartMarker?: string }, timeoutMs: number): Promise<boolean>
    reopenEarlierDshProcess(session: Session): Promise<boolean>
    resumeInterruptedRestarts(): Promise<void>
}

function make() {
    const store = new Store(':memory:')
    const io = {
        of: () => ({ to: () => ({ emit() {} }), adapter: { rooms: new Map() }, sockets: new Map() }),
        emit() {},
    }
    const engine = new SyncEngine(store, io as never, new RpcRegistry(), { broadcast() {} } as never)
    engine.stop()
    const internals = engine as unknown as Internals

    const addMachine = (machineId: string, options: { capabilities?: string[] } = {}): void => {
        store.machines.getOrCreateMachine(machineId, {
            host: `${machineId}.local`,
            platform: 'darwin',
            happyCliVersion: '0.36.7',
            displayName: machineId,
            workspaceRoots: ['/tmp'],
            capabilities: [...(options.capabilities ?? [MACHINE_CAPABILITIES.StableProcessIdentity])],
        }, { status: 'running' }, 'default')
        engine.handleMachineAlive({ machineId, time: Date.now() })
        const machine = internals.machineCache.getMachine(machineId)
        if (machine?.metadata) {
            machine.metadata.startedCliMtimeMs = BUILD
            machine.metadata.installedCliMtimeMs = BUILD
        }
    }
    addMachine('m-work')
    addMachine('m-gone')
    // A machine that is not there to be asked: its sessions are not ones a restart can reach.
    const gone = internals.machineCache.getMachine('m-gone')!
    ;(gone as { active: boolean }).active = false

    // The runner ending a process, and what the hub asks afterwards: the targets it was asked about, in order.
    const stopped: string[] = []
    internals.rpcGateway.stopRunnerSession = (async (_machineId: string, target: string) => {
        stopped.push(target)
        return 'stopped' as const
    }) as never
    const spawns: Array<{ sessionId?: string; resumeSessionId?: string }> = []
    /** What the spawn of a session does: by default a new process that writes itself into the row. */
    let onSpawn: (params: { sessionId?: string; resumeSessionId?: string }) => Promise<unknown> | unknown = () => ({ type: 'success', sessionId: 'spawned' })
    ;(internals.rpcGateway as unknown as { rpcCall: (method: string, params: unknown) => Promise<unknown> }).rpcCall = (async (method: string, params: unknown) => {
        if (method !== 'm-work:spawn-happy-session') return { type: 'error', message: `not stubbed: ${method}` }
        const spawn = params as { sessionId?: string; resumeSessionId?: string }
        spawns.push(spawn)
        return await onSpawn(spawn)
    }) as never
    engine.forceStopWaits.settleMs = 5
    engine.forceStopWaits.socketLeaveMs = 5
    engine.restartConfig.pollMs = 10
    engine.restartConfig.processCameMs = 400
    ;(engine as unknown as { waitForSessionActive: (sessionId: string) => Promise<boolean> }).waitForSessionActive = async () => true

    /** A dsh session of m-work, active, its process on record as `hostPid` and of `build`. */
    const dshSession = (key: string, options: { hostPid: number; build?: number; machineId?: string } = { hostPid: 4242 }): Session => {
        const created = engine.getOrCreateSession(key, {
            path: '/tmp/project',
            host: 'm-work.local',
            flavor: 'dsh',
            machineId: options.machineId ?? 'm-work',
            startedBy: 'runner',
            startedCliMtimeMs: options.build ?? OLD_BUILD,
            capabilities: { modelCatalogLaunch: true, modelRelay: true },
        }, { requests: {}, completedRequests: {} }, 'default')
        const row = engine.getSession(created.id)!
        store.sessions.updateSessionMetadata(row.id, {
            ...row.metadata!,
            dshSessionId: `dsh-native-${key}`,
            hostPid: options.hostPid,
            hostStartMarker: `marker-${key}`,
        }, row.metadataVersion, 'default')
        internals.sessionCache.refreshSession(row.id)
        ;(engine.getSession(row.id) as { active: boolean }).active = true
        return engine.getSession(row.id)!
    }

    /** The CLI of a process that came writing itself into the row: what a real one does on its way up. */
    const processCame = (sessionId: string, hostPid: number, build: number = BUILD): void => {
        const row = engine.getSession(sessionId)!
        store.sessions.updateSessionMetadata(sessionId, {
            ...row.metadata!,
            hostPid,
            hostStartMarker: `marker-new-${hostPid}`,
            startedCliMtimeMs: build,
        }, row.metadataVersion, 'default')
        internals.sessionCache.refreshSession(sessionId)
        ;(engine.getSession(sessionId) as { active: boolean }).active = true
    }

    return { store, engine, internals, stopped, spawns, setSpawn: (spawn: typeof onSpawn) => { onSpawn = spawn }, dshSession, processCame, addMachine }
}

describe('restarting a session in a process of the build the runner starts now', () => {
    afterEach(() => {
        delete process.env.HAPI_SESSION_RESTART
    })

    it('ends the process, opens the session again, and answers "restarted" only for the process that came', async () => {
        const { engine, internals, stopped, spawns, dshSession, processCame } = make()
        const session = dshSession('restart-plain', { hostPid: 4242 })
        const said: string[] = []
        const info = spyOn(console, 'info').mockImplementation((line: unknown) => { said.push(String(line)) })
        let spawned = 0
        ;(internals.rpcGateway as unknown as { rpcCall: (method: string, params: unknown) => Promise<unknown> }).rpcCall = (async (method: string, params: unknown) => {
            if (method !== 'm-work:spawn-happy-session') return { type: 'error', message: method }
            spawns.push(params as never)
            spawned += 1
            // The process that comes: another number, and of the build the runner starts now.
            processCame(session.id, 7777)
            return { type: 'success', sessionId: (params as { sessionId?: string }).sessionId ?? 'spawned' }
        }) as never

        const outcome = await engine.restartSessionNow(session.id, 'default')
        info.mockRestore()

        expect(outcome).toMatchObject({ outcome: 'restarted', beforeHostPid: 4242, afterHostPid: 7777 })
        expect(stopped).toEqual([session.id])
        expect(spawned).toBe(1)
        expect(spawns[0]!.resumeSessionId).toBe('dsh-native-restart-plain')
        // The session is running in the process that came, and it is of the build installed now.
        expect(engine.getSession(session.id)?.metadata?.hostPid).toBe(7777)
        expect(engine.getSession(session.id)?.metadata?.startedCliMtimeMs).toBe(BUILD)
        // Nothing is owed it any more.
        expect(engine.getSession(session.id)?.metadata?.restartPendingAt).toBeUndefined()
        // What happened, in the three lines of the recycle it stands on.
        const recycled = said.filter((line) => line.startsWith('[dsh-recycle] session'))
        expect(recycled.map((line) => line.replace(/^\[dsh-recycle\] session \S+: /, '').replace(/ \(\d+ ms\)$/, ''))).toEqual([
            'the runner of m-work is asked to end it',
            'its process is ended',
            'opened again on the installed build',
        ])
        expect(said.some((line) => line.startsWith(`[restart-all] session ${session.id}: restarted`))).toBe(true)
    })

    it('takes the mark of "opened again for this build" back, and owes a wait, when the process is ended and the session does not come back', async () => {
        const { engine, internals, dshSession, setSpawn } = make()
        const session = dshSession('restart-comes-not-back', { hostPid: 4242 })
        // The runner starts nothing (its spawn fails): the session is ended and does not come back.
        setSpawn(() => ({ type: 'error', message: 'spawn failed' }))
        const now = Date.now()

        expect(await internals.reopenEarlierDshProcess(session)).toBe(false)

        // The mark the attempt took is gone — the session is not running at all now, and must be looked at again — and the
        // failure is owed a wait, longer than the last one.
        expect(internals.dshProcessesReplaced.has(session.id)).toBe(false)
        expect(internals.dshRecycleAttempts.get(session.id)).toBe(1)
        expect(internals.dshRecycleRetryAt.get(session.id) ?? 0).toBeGreaterThan(now)
        expect(engine.getSession(session.id)?.active).toBe(false)
    })

    it('does not take a report of life from the process that was ended for the session coming back', async () => {
        const { engine, internals, spawns, dshSession } = make()
        const session = dshSession('restart-late-alive', { hostPid: 4242 })
        // The process is ended; the last of its connection says the session is alive, naming that same process. It is
        // what a row left running with no process behind it looks like (2026-12-10, live).
        ;(engine.getSession(session.id) as { active: boolean }).active = true
        const before = { hostPid: 4242 }

        // Not taken for a process that came — waited for, and given up on.
        expect(await internals.waitForNewProcess(session.id, before, 150)).toBe(false)
        // And the session is not reported as opened again on the strength of it: the row is closed here, and the session
        // is opened again for real — the process that comes is what is waited for.
        const info = console.info
        console.info = () => undefined
        try {
            expect(await internals.resumeEndedSession(session, before, { confirmProcess: true })).toBe(false)
        } finally {
            console.info = info
        }
        expect(spawns).toHaveLength(1)
    })

    it('joins a recycle already on its way for the session instead of ending its process twice', async () => {
        const { engine, internals, stopped, dshSession } = make()
        const session = dshSession('restart-joined', { hostPid: 4242 })
        let release: ((came: boolean) => void) | undefined
        const onItsWay = new Promise<boolean>((resolve) => { release = resolve })
        internals.inFlightDshRecycles.set(session.id, onItsWay)

        const restart = engine.restartSessionNow(session.id, 'default')
        await delay(20)
        release!(true)
        const outcome = await restart

        expect(outcome.outcome).toBe('restarted')
        // Nothing was asked of the runner: the recycle that was already running is the one that ended the process.
        expect(stopped).toEqual([])
    })

    it('plans a run of the sessions that can be restarted and says why the rest are left alone', async () => {
        const { engine, internals, dshSession, processCame } = make()
        const healthy = dshSession('run-healthy', { hostPid: 4242, build: BUILD })
        const busy = dshSession('run-busy', { hostPid: 4343, build: BUILD })
        ;(engine.getSession(busy.id) as { thinking: boolean }).thinking = true
        const oddMachine = dshSession('run-offline-machine', { hostPid: 4444, build: BUILD, machineId: 'm-gone' })

        const dry = await engine.startSessionRestartRun('default', { dryRun: true })
        const verdict = (sessionId: string) => dry.plan.decisions.find((decision) => decision.sessionId === sessionId)
        expect(dry.plan.candidates.map((candidate) => candidate.sessionId)).toEqual([healthy.id])
        expect(verdict(healthy.id)).toMatchObject({ status: 'queued' })
        expect(verdict(busy.id)).toMatchObject({ status: 'skipped', reason: 'busy_turn' })
        expect(verdict(oddMachine.id)).toMatchObject({ status: 'skipped', reason: 'machine_offline' })
        // A dry run starts nothing.
        expect(engine.currentSessionRestartRun('default')).toBeNull()
        expect(engine.getSession(healthy.id)?.active).toBe(true)

        // The same plan acted on: the one session is restarted, the others are reported as they were decided.
        ;(internals.rpcGateway as unknown as { rpcCall: (method: string, params: unknown) => Promise<unknown> }).rpcCall = (async (method: string, params: unknown) => {
            if (method !== 'm-work:spawn-happy-session') return { type: 'error', message: method }
            processCame(healthy.id, 9001)
            return { type: 'success', sessionId: (params as { sessionId?: string }).sessionId ?? 'spawned' }
        }) as never
        const started = await engine.startSessionRestartRun('default')
        expect(started.status).toBe('running')
        const run = await untilDone(engine, started.runId)
        expect(run.state).toBe('done')
        expect(run.total).toBe(3)
        expect(run.done).toBe(3)
        const result = (sessionId: string) => run.results.find((row) => row.sessionId === sessionId)
        expect(result(healthy.id)).toMatchObject({ status: 'restarted', beforeHostPid: 4242, afterHostPid: 9001 })
        expect(result(busy.id)).toMatchObject({ status: 'skipped', reason: 'busy_turn' })
        expect(result(oddMachine.id)).toMatchObject({ status: 'skipped', reason: 'machine_offline' })
        expect(engine.currentSessionRestartRun('default')).toBeNull()
    })

    it('refuses a second run for the same namespace, and stops a run from starting anything more', async () => {
        const { engine, internals, dshSession } = make()
        const first = dshSession('run-one', { hostPid: 4242, build: BUILD })
        dshSession('run-two', { hostPid: 4343, build: BUILD })
        // The runner takes its time: the run is still going when the second request comes.
        internals.rpcGateway.stopRunnerSession = (async () => {
            await delay(120)
            return 'stopped' as const
        }) as never

        const started = await engine.startSessionRestartRun('default')
        const refused = await engine.startSessionRestartRun('default').catch((error: unknown) => error)
        expect((refused as { code?: string }).code).toBe('run_in_progress')
        expect(engine.cancelSessionRestartRun(started.runId, 'default')).toBe(true)
        // Nothing more is started; what was in flight is not interrupted.
        const run = await untilDone(engine, started.runId)
        expect(run.state).toBe('cancelled')
        expect(run.results.find((row) => row.sessionId === first.id)?.status).not.toBe('queued')
        // A run of another namespace is another matter.
        expect(engine.cancelSessionRestartRun(started.runId, 'elsewhere')).toBe(false)
    })

    it('is switched off by the hub\'s environment, and answers with the code the route maps', async () => {
        const { engine, dshSession } = make()
        const session = dshSession('restart-off', { hostPid: 4242 })
        process.env.HAPI_SESSION_RESTART = 'off'

        const refused = await engine.restartSessionNow(session.id, 'default').catch((error: unknown) => error)
        expect((refused as { code?: string }).code).toBe('restart_disabled')
        const run = await engine.startSessionRestartRun('default').catch((error: unknown) => error)
        expect((run as { code?: string }).code).toBe('restart_disabled')
        // The session is untouched: nothing was asked of its machine.
        expect(engine.getSession(session.id)?.active).toBe(true)
    })

    it('restarts once more a session a previous hub was in the middle of restarting, and takes the mark off it', async () => {
        const { engine, store, internals, dshSession, processCame } = make()
        const session = dshSession('restart-interrupted', { hostPid: 4242 })
        const row = engine.getSession(session.id)!
        store.sessions.updateSessionMetadata(session.id, {
            ...row.metadata!,
            restartPendingAt: { at: Date.now() - 30_000, runId: 'restart-run', by: 'operator' },
        }, row.metadataVersion, 'default')
        internals.sessionCache.refreshSession(session.id)
        ;(engine.getSession(session.id) as { active: boolean }).active = false
        // The hub has been up longer than the grace it gives its sessions to come back by themselves.
        engine.restartConfig.startedAt = Date.now() - 120_000
        ;(internals.rpcGateway as unknown as { rpcCall: (method: string, params: unknown) => Promise<unknown> }).rpcCall = (async (method: string, params: unknown) => {
            if (method !== 'm-work:spawn-happy-session') return { type: 'error', message: method }
            processCame(session.id, 5150)
            return { type: 'success', sessionId: (params as { sessionId?: string }).sessionId ?? 'spawned' }
        }) as never

        await internals.resumeInterruptedRestarts()

        expect(engine.getSession(session.id)?.active).toBe(true)
        expect(engine.getSession(session.id)?.metadata?.hostPid).toBe(5150)
        expect(engine.getSession(session.id)?.metadata?.restartPendingAt).toBeUndefined()
    })
})

/** A run is delivered by the engine's own promise: its end is when no run is running for the namespace any more. */
async function untilDone(engine: SyncEngine, runId: string): Promise<RestartRun> {
    const started = Date.now()
    for (;;) {
        const run = engine.getSessionRestartRun(runId, 'default')
        if (run && run.state !== 'running') return run
        if (Date.now() - started > 10_000) throw new Error('the run did not end')
        await delay(10)
    }
}
