import { afterEach, describe, expect, it, spyOn } from 'bun:test'
import { Hono } from 'hono'
import { ATTACHED_JOB_STALE_MS, type AttachedJob, type AttachedJobPatch, type AttachedJobUpsert } from '@hapi/protocol'
import { Store } from '../../store'
import { RpcRegistry } from '../../socket/rpcRegistry'
import type { SessionCache } from '../../sync/sessionCache'
import { SyncEngine, type Session } from '../../sync/syncEngine'
import type { WebAppEnv } from '../middleware/auth'
import { createSessionsRoutes } from './sessions'

function createSession(overrides?: Partial<Session>): Session {
    return {
        id: '11111111-1111-1111-1111-111111111111',
        namespace: 'default',
        seq: 1,
        createdAt: 1,
        updatedAt: 1,
        active: false,
        activeAt: 1,
        metadata: { path: '/music', host: 'local', name: 'Lidarr' },
        metadataVersion: 1,
        agentState: null,
        agentStateVersion: 0,
        thinking: false,
        thinkingAt: 0,
        model: null,
        modelReasoningEffort: null,
        effort: null,
        serviceTier: null,
        ...overrides
    }
}

describe('session-attached jobs routes (tiann/hapi#1404)', () => {
    it('lists attachedJob on GET /sessions for inactive session', async () => {
        const session = createSession()
        const jobs = new Map<string, AttachedJob>()

        const engine = {
            resolveSessionAccess: () => ({ ok: true as const, sessionId: session.id, session }),
            resolveAttachedJobSessionId: (id: string) => id,
            resolveAttachedJobKey: (_requested: string, _owner: string, jobKey: string) => jobKey,
            resolveAttachedJobKeyForUpsert: (
                _requested: string,
                _owner: string,
                jobKey: string,
                _ns: string,
                _runId: string | undefined
            ) => jobKey,
            getSessionsByNamespace: () => [session],
            getFutureScheduledMessageCounts: () => new Map(),
            getNextScheduledAtBySessionIds: () => new Map(),
            getSessionTaskSummaries: () => new Map(),
            getPrimaryAttachedJobsBySessionIds: (ids: string[]) => {
                const map = new Map<string, AttachedJob>()
                const primary = [...jobs.values()].find((j) => j.status === 'running')
                if (primary) {
                    for (const id of ids) map.set(id, primary)
                }
                return map
            },
            getPrimaryAttachedJob: () => [...jobs.values()].find((j) => j.status === 'running') ?? null,
            allocateAttachedJobVersion: (() => {
                let n = 0
                return () => {
                    n += 1
                    return Date.now() + n
                }
            })(),
            listSessionJobs: () => [...jobs.values()],
            upsertSessionJob: (_sid: string, key: string, body: AttachedJobUpsert) => {
                const now = Date.now()
                const job: AttachedJob = {
                    key,
                    label: body.label,
                    status: body.status ?? 'running',
                    ...(body.done !== undefined ? { done: body.done } : {}),
                    ...(body.total !== undefined ? { total: body.total } : {}),
                    ...(body.remaining !== undefined ? { remaining: body.remaining } : {}),
                    ...(body.unit !== undefined ? { unit: body.unit } : {}),
                    ...(body.detail !== undefined ? { detail: body.detail } : {}),
                    ...(body.runId !== undefined ? { runId: body.runId } : {}),
                    heartbeatAt: now,
                    startedAt: body.startedAt ?? now,
                    updatedAt: now
                }
                jobs.set(key, job)
                return { outcome: 'upserted' as const, job }
            },
            patchSessionJob: (_sid: string, key: string, patch: AttachedJobPatch) => {
                const existing = jobs.get(key)
                if (!existing) return { outcome: 'not-found' as const }
                if (
                    patch.expectedRunId !== undefined
                    && existing.runId !== patch.expectedRunId
                ) {
                    return { outcome: 'run-mismatch' as const }
                }
                const next: AttachedJob = {
                    ...existing,
                    ...(patch.label !== undefined ? { label: patch.label } : {}),
                    ...(patch.status !== undefined ? { status: patch.status } : {}),
                    ...(patch.done !== undefined && patch.done !== null ? { done: patch.done } : {}),
                    ...(patch.remaining !== undefined && patch.remaining !== null
                        ? { remaining: patch.remaining }
                        : {}),
                    heartbeatAt: Date.now(),
                    updatedAt: Date.now()
                }
                jobs.set(key, next)
                return { outcome: 'patched' as const, job: next }
            },
            deleteSessionJob: (
                _sid: string,
                key: string,
                expectedRunId?: string
            ) => {
                const existing = jobs.get(key)
                if (!existing) return { outcome: 'not-found' as const }
                if (
                    expectedRunId !== undefined
                    && existing.runId !== expectedRunId
                ) {
                    return { outcome: 'run-mismatch' as const }
                }
                jobs.delete(key)
                // The engine hands the route the row it removed: the audit line names
                // what it was (`state=live|stale`), not just that something went.
                return { outcome: 'deleted' as const, job: existing }
            }
        } as unknown as SyncEngine

        const app = new Hono<WebAppEnv>()
        app.use('*', async (c, next) => {
            c.set('namespace', 'default')
            await next()
        })
        app.route('/api', createSessionsRoutes(() => engine))

        const put = await app.request(
            `http://localhost/api/sessions/${session.id}/jobs/beets`,
            {
                method: 'PUT',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    label: 'beets import',
                    remaining: 120,
                    unit: 'tracks',
                    runId: 'run-a'
                })
            }
        )
        expect(put.status).toBe(200)

        const listedWithRun = await app.request(`http://localhost/api/sessions/${session.id}/jobs`)
        expect(listedWithRun.status).toBe(200)
        const listedBody = await listedWithRun.json() as {
            jobs: AttachedJob[]
            primary: AttachedJob | null
        }
        expect(listedBody.jobs[0]?.runId).toBe('run-a')
        expect(listedBody.primary?.runId).toBe('run-a')

        const res = await app.request('http://localhost/api/sessions')
        expect(res.status).toBe(200)
        const body = await res.json() as {
            sessions: Array<{ active: boolean; attachedJob: AttachedJob | null }>
        }
        expect(body.sessions[0]!.active).toBe(false)
        expect(body.sessions[0]!.attachedJob?.key).toBe('beets')
        expect(body.sessions[0]!.attachedJob?.remaining).toBe(120)

        const path = `http://localhost/api/sessions/${session.id}/jobs/beets/clear-stale`
        const clear = (data: object) => app.request(path, { method: 'POST', body: JSON.stringify(data) })
        const { startedAt, heartbeatAt, runId } = jobs.get('beets')!
        expect((await clear({ startedAt, heartbeatAt, runId })).status).toBe(409) // fresh
        jobs.set('beets', { ...jobs.get('beets')!, heartbeatAt: 1 })
        expect((await clear({ startedAt, heartbeatAt, runId })).status).toBe(409) // heartbeat changed
        expect((await clear({ startedAt, heartbeatAt: 1, runId: 'previous' })).status).toBe(409)
        expect((await clear({ startedAt, heartbeatAt: 1, runId })).status).toBe(200)
        expect(jobs.size).toBe(0)
        jobs.set('beets', listedBody.jobs[0]!)

        const staleDel = await app.request(
            `http://localhost/api/sessions/${session.id}/jobs/beets?expectedRunId=run-stale`,
            { method: 'DELETE' }
        )
        expect(staleDel.status).toBe(409)

        const del = await app.request(
            `http://localhost/api/sessions/${session.id}/jobs/beets?expectedRunId=run-a`,
            { method: 'DELETE' }
        )
        expect(del.status).toBe(200)
        const list = await app.request(`http://localhost/api/sessions/${session.id}/jobs`)
        const listed = await list.json() as { jobs: AttachedJob[]; primary: AttachedJob | null }
        expect(listed.jobs).toEqual([])
        expect(listed.primary).toBeNull()
    })

    it('includes attachedJob on content-search session summaries', async () => {
        const session = createSession({ active: false })
        const job: AttachedJob = {
            key: 'beets',
            label: 'beets import',
            status: 'running',
            remaining: 42,
            unit: 'tracks',
            heartbeatAt: 1,
            startedAt: 1,
            updatedAt: 1
        }
        const engine = {
            getSessionsByNamespace: () => [session],
            getFutureScheduledMessageCounts: () => new Map([[session.id, 0]]),
            getNextScheduledAtBySessionIds: () => new Map([[session.id, null]]),
            getSessionTaskSummaries: () => new Map(),
            getPrimaryAttachedJobsBySessionIds: (ids: string[]) => {
                const map = new Map<string, AttachedJob>()
                for (const id of ids) map.set(id, job)
                return map
            },
            allocateAttachedJobVersion: () => 77,
            hasPotentiallyIncompleteSessionContent: () => false,
            searchSessionContent: () => [{
                sessionId: session.id,
                messageId: 'message-1',
                role: 'assistant' as const,
                seq: 1,
                createdAt: 1,
                snippet: 'needle',
                truncated: false
            }]
        } as unknown as SyncEngine

        const app = new Hono<WebAppEnv>()
        app.use('*', async (c, next) => {
            c.set('namespace', 'default')
            await next()
        })
        app.route('/api', createSessionsRoutes(() => engine))

        const res = await app.request('/api/sessions/content-search?query=needle')
        expect(res.status).toBe(200)
        const body = await res.json() as {
            results: Array<{ session: { attachedJob: AttachedJob | null; attachedJobUpdatedAt: number } }>
        }
        expect(body.results[0]!.session.attachedJob?.key).toBe('beets')
        expect(body.results[0]!.session.attachedJob?.remaining).toBe(42)
        expect(body.results[0]!.session.attachedJobUpdatedAt).toBe(77)
    })

    it('follows jobsAccepted redirect when the pre-merge session id 404s', async () => {
        const owner = createSession({ id: '22222222-2222-2222-2222-222222222222' })
        const deletedId = '11111111-1111-1111-1111-111111111111'
        const jobs = new Map<string, AttachedJob>()
        jobs.set('beets', {
            key: 'beets',
            label: 'beets import',
            status: 'running',
            remaining: 3,
            heartbeatAt: 1,
            startedAt: 1,
            updatedAt: 1
        })

        const engine = {
            resolveSessionAccess: (id: string) => {
                if (id === owner.id) {
                    return { ok: true as const, sessionId: owner.id, session: owner }
                }
                return { ok: false as const, reason: 'not-found' as const }
            },
            resolveAttachedJobSessionId: (id: string) => (id === deletedId ? owner.id : id),
            resolveAttachedJobKey: (_requested: string, _owner: string, jobKey: string) => jobKey,
            resolveAttachedJobKeyForUpsert: (
                _requested: string,
                _owner: string,
                jobKey: string
            ) => jobKey,
            listSessionJobs: (sid: string) => (sid === owner.id ? [...jobs.values()] : []),
            getPrimaryAttachedJob: (sid: string) => (sid === owner.id ? jobs.get('beets')! : null),
            upsertSessionJob: () => ({ outcome: 'session-not-found' as const }),
            patchSessionJob: () => ({ outcome: 'not-found' as const }),
            deleteSessionJob: () => ({ outcome: 'not-found' as const })
        } as unknown as SyncEngine

        const app = new Hono<WebAppEnv>()
        app.use('*', async (c, next) => {
            c.set('namespace', 'default')
            await next()
        })
        app.route('/api', createSessionsRoutes(() => engine))

        const res = await app.request(`http://localhost/api/sessions/${deletedId}/jobs`)
        expect(res.status).toBe(200)
        const body = await res.json() as { primary: AttachedJob | null }
        expect(body.primary?.key).toBe('beets')
    })

    it('rejects invalid jobKey and invalid upsert body with 400', async () => {
        const session = createSession()
        const engine = {
            resolveSessionAccess: () => ({ ok: true as const, sessionId: session.id, session }),
            resolveAttachedJobSessionId: (id: string) => id,
            resolveAttachedJobKey: (_requested: string, _owner: string, jobKey: string) => jobKey,
            resolveAttachedJobKeyForUpsert: (
                _requested: string,
                _owner: string,
                jobKey: string
            ) => jobKey,
            listSessionJobs: () => [],
            getPrimaryAttachedJob: () => null,
            upsertSessionJob: () => ({ outcome: 'session-not-found' as const }),
            patchSessionJob: () => ({ outcome: 'not-found' as const }),
            deleteSessionJob: () => ({ outcome: 'not-found' as const })
        } as unknown as SyncEngine

        const app = new Hono<WebAppEnv>()
        app.use('*', async (c, next) => {
            c.set('namespace', 'default')
            await next()
        })
        app.route('/api', createSessionsRoutes(() => engine))

        const badKey = await app.request(
            `http://localhost/api/sessions/${session.id}/jobs/bad key!`,
            {
                method: 'PUT',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ label: 'x' })
            }
        )
        expect(badKey.status).toBe(400)

        const badBody = await app.request(
            `http://localhost/api/sessions/${session.id}/jobs/ok-key`,
            {
                method: 'PUT',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ remaining: 1 })
            }
        )
        expect(badBody.status).toBe(400)

        // Client must not supply heartbeatAt — hub stamps receipt time.
        const clientHeartbeat = await app.request(
            `http://localhost/api/sessions/${session.id}/jobs/ok-key`,
            {
                method: 'PUT',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    label: 'x',
                    heartbeatAt: 9_999_999_999_999
                })
            }
        )
        expect(clientHeartbeat.status).toBe(400)
    })

    /**
     * The route asks the same question the data layer refuses on
     * (`sessionCache.deleteSession` → `getPrimaryLiveRunning`), so the two cannot
     * disagree: a live meter keeps the record, a `running` row whose supervisor
     * stopped reporting does not (2026-12-11 audit, I-8).
     */
    describe('DELETE /sessions/:id', () => {
        function appFor(options: {
            job: AttachedJob | null
            onDelete?: () => void
            deleteError?: string
        }) {
            const session = createSession({ active: false })
            let deleted = false
            const engine = {
                resolveSessionAccess: () => ({ ok: true as const, sessionId: session.id, session }),
                // The live read: the route must not ask the raw row, whose zombie
                // `running` heartbeat the delete then ignores.
                getPrimaryLiveAttachedJob: () => options.job,
                getPrimaryAttachedJob: () => {
                    throw new Error('the route asked for the raw row, not the live one')
                },
                deleteSession: async () => {
                    deleted = true
                    options.onDelete?.()
                    if (options.deleteError !== undefined) throw new Error(options.deleteError)
                }
            } as unknown as SyncEngine

            const app = new Hono<WebAppEnv>()
            app.use('*', async (c, next) => {
                c.set('namespace', 'default')
                await next()
            })
            app.route('/api', createSessionsRoutes(() => engine))
            return { app, session, deleted: () => deleted }
        }

        it('refuses while a live job is running, and says nothing is stale to clear', async () => {
            const liveJob: AttachedJob = {
                key: 'beets',
                label: 'beets import',
                status: 'running',
                // Reporting now: not a zombie, so the meter is real work.
                heartbeatAt: Date.now(),
                startedAt: 1,
                updatedAt: 1
            }
            const { app, session, deleted } = appFor({ job: liveJob })
            const res = await app.request(`http://localhost/api/sessions/${session.id}`, { method: 'DELETE' })
            expect(res.status).toBe(409)
            expect(deleted()).toBe(false)
            const body = await res.json() as { code: string; error: string; job: AttachedJob; canClearStale: boolean }
            expect(body.code).toBe('attached_job_running')
            expect(body.error).toMatch(/attached job is running/i)
            // The shape web and Android parse is unchanged; the value says the truth:
            // a job that got in the way is live, so there is no zombie meter to clear.
            expect(body.job).toEqual(liveJob)
            expect(body.canClearStale).toBe(false)
        })

        it('deletes over a zombie row: a `running` heartbeat that stopped is not work', async () => {
            // The layer below deletes this session (`getPrimaryLiveRunning` is empty), so a
            // route that refused here would promise a 409 the data layer contradicts.
            const { app, session, deleted } = appFor({
                job: null,
                onDelete: () => {}
            })
            const res = await app.request(`http://localhost/api/sessions/${session.id}`, { method: 'DELETE' })
            expect(res.status).toBe(200)
            expect(await res.json()).toEqual({ ok: true })
            expect(deleted()).toBe(true)
        })

        it('answers the race the read cannot close with the guard\'s own body', async () => {
            const session = createSession({ active: false })
            const lateJob: AttachedJob = {
                key: 'beets',
                label: 'beets import',
                status: 'running',
                heartbeatAt: Date.now(),
                startedAt: 1,
                updatedAt: 1
            }
            // Nothing live at the read, a live one by the time the delete ran.
            let reads = 0
            const engine = {
                resolveSessionAccess: () => ({ ok: true as const, sessionId: session.id, session }),
                getPrimaryLiveAttachedJob: () => (reads++ === 0 ? null : lateJob),
                deleteSession: async () => {
                    throw new Error('Cannot delete a session while an attached job is running. Complete or clear it first.')
                }
            } as unknown as SyncEngine
            const raced = new Hono<WebAppEnv>()
            raced.use('*', async (c, next) => {
                c.set('namespace', 'default')
                await next()
            })
            raced.route('/api', createSessionsRoutes(() => engine))
            const res = await raced.request(`http://localhost/api/sessions/${session.id}`, { method: 'DELETE' })
            expect(res.status).toBe(409)
            const body = await res.json() as { code: string; job: AttachedJob; canClearStale: boolean }
            expect(body.code).toBe('attached_job_running')
            expect(body.job).toEqual(lateJob)
            expect(body.canClearStale).toBe(false)
        })
    })
})

/**
 * `primary` is a display projection: the earliest-started `running` row, which
 * may be a zombie whose supervisor stopped reporting. `primaryState` is the
 * same fact stated instead of left to be inferred from `status` — a page or a
 * script must not have to read a timestamp and a 15-minute constant to know
 * whether the session is busy (2026-12-11 audit).
 *
 * Additive on purpose: the `jobs`/`primary` shape is untouched, so clients that
 * only know those two read exactly what they read before.
 */
describe('GET /sessions/:id/jobs primaryState', () => {
    function appFor(primary: AttachedJob | null) {
        const session = createSession()
        const jobs = primary === null ? [] : [primary]
        const engine = {
            resolveSessionAccess: () => ({ ok: true as const, sessionId: session.id, session }),
            resolveAttachedJobSessionId: (id: string) => id,
            listSessionJobs: () => jobs,
            getPrimaryAttachedJob: () => primary
        } as unknown as SyncEngine
        const app = new Hono<WebAppEnv>()
        app.use('*', async (c, next) => {
            c.set('namespace', 'default')
            await next()
        })
        app.route('/api', createSessionsRoutes(() => engine))
        return { app, session }
    }

    async function read(app: Hono<WebAppEnv>, sessionId: string) {
        const res = await app.request(`http://localhost/api/sessions/${sessionId}/jobs`)
        expect(res.status).toBe(200)
        return await res.json() as {
            jobs: AttachedJob[]
            primary: AttachedJob | null
            primaryState: string
        }
    }

    it('says `live` for a row whose heartbeat is inside ATTACHED_JOB_STALE_MS', async () => {
        const job: AttachedJob = {
            key: 'beets', label: 'beets import', status: 'running',
            heartbeatAt: Date.now() - 60_000, startedAt: 1, updatedAt: 1
        }
        const { app, session } = appFor(job)
        const body = await read(app, session.id)
        expect(body.primaryState).toBe('live')
        // The raw projection is untouched: old readers still see the row.
        expect(body.primary).toEqual(job)
        expect(body.jobs).toEqual([job])
    })

    it('says `stale` for a running record whose supervisor stopped reporting', async () => {
        const job: AttachedJob = {
            key: 'r11s', label: 'R11s VM', status: 'running',
            heartbeatAt: Date.now() - ATTACHED_JOB_STALE_MS - 60_000, startedAt: 1, updatedAt: 1
        }
        const { app, session } = appFor(job)
        const body = await read(app, session.id)
        expect(body.primaryState).toBe('stale')
        // Still the same row: `primary` is display, and the record is still shown.
        expect(body.primary).toEqual(job)
        expect(body.jobs).toEqual([job])
    })

    it('says `none` when no job runs, and still answers the two fields old clients read', async () => {
        const { app, session } = appFor(null)
        const body = await read(app, session.id)
        expect(body.primaryState).toBe('none')
        expect(body.primary).toBeNull()
        expect(body.jobs).toEqual([])
    })

    it('counts a reporting sibling as live even when the projected primary row is old', async () => {
        // The list projection carries the newest heartbeat across running jobs;
        // a session with one reporting job is busy whatever the primary row says.
        const job: AttachedJob = {
            key: 'beets', label: 'beets import', status: 'running',
            heartbeatAt: 1, latestRunningHeartbeatAt: Date.now(), startedAt: 1, updatedAt: 1
        }
        const { app, session } = appFor(job)
        expect((await read(app, session.id)).primaryState).toBe('live')
    })
})

/**
 * Before v29.248 the client's `clearRunningAttachedJobs` deleted every `running`
 * meter unconditionally, and the route let it: the session `DELETE` used to
 * refuse zombie rows, so the meters the flow met were the ones it could not get
 * past anyway. Now the session delete goes over a zombie, so the client walks to
 * this route holding meters that are genuinely alive — and this route has to
 * answer for the record of work in progress it would otherwise erase
 * (2026-12-11 audit, I-A).
 *
 * These run against the real engine and the real store: the question under test
 * is which rows the hub actually removes, and a stub would only restate the
 * route's own opinion.
 */
describe('DELETE /sessions/:id/jobs/:key and the meters it must not erase', () => {
    const SESSION_ID = '33333333-3333-4333-8333-333333333333'
    const USER_ID = 42

    let open: Array<{ engine: SyncEngine; store: Store }> = []

    afterEach(() => {
        for (const { engine, store } of open) {
            engine.stop()
            store.close()
        }
        open = []
    })

    function setup(): { store: Store; app: Hono<WebAppEnv>; audit: string[]; restore: () => void } {
        const store = new Store(':memory:')
        const engine = new SyncEngine(store, {} as never, new RpcRegistry(), { broadcast() {} } as never)
        const cache = (engine as unknown as { sessionCache: SessionCache }).sessionCache
        cache.getOrCreateSession(
            'watch', { path: '/music', host: 'local', flavor: 'codex' }, null, 'default', undefined, undefined, undefined, SESSION_ID
        )
        open.push({ engine, store })

        const app = new Hono<WebAppEnv>()
        app.use('*', async (c, next) => {
            c.set('userId', USER_ID)
            c.set('namespace', 'default')
            await next()
        })
        app.route('/api', createSessionsRoutes(() => engine))

        const audit: string[] = []
        const info = spyOn(console, 'info').mockImplementation((line: unknown) => { audit.push(String(line)) })
        return { store, app, audit, restore: () => info.mockRestore() }
    }

    function put(app: Hono<WebAppEnv>, key: string, body: object) {
        return app.request(`http://localhost/api/sessions/${SESSION_ID}/jobs/${key}`, {
            method: 'PUT',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(body)
        })
    }

    function remove(app: Hono<WebAppEnv>, key: string, query = '') {
        return app.request(`http://localhost/api/sessions/${SESSION_ID}/jobs/${key}${query}`, { method: 'DELETE' })
    }

    it('keeps a meter that is still reporting, and answers with the body the dialogs already read', async () => {
        const { app, store, audit, restore } = setup()
        try {
            expect((await put(app, 'beets', { label: 'beets import', remaining: 12, runId: 'run-a' })).status).toBe(200)
            // Reporting right now, so the row the guard sees is alive by the predicate.
            expect(store.sessionJobs.getPrimaryLiveRunning(SESSION_ID)?.key).toBe('beets')

            const res = await remove(app, 'beets')

            expect(res.status).toBe(409)
            const body = await res.json() as {
                code: string
                error: string
                job: AttachedJob
                canClearStale: boolean
            }
            // The same code and job the session-level 409 carries: `DeleteSessionDialog`
            // and the Android dialog parse this shape, and `canClearStale: false` is the
            // truth — the row is alive, so there is no zombie record to offer to clear.
            expect(body.code).toBe('attached_job_running')
            expect(body.canClearStale).toBe(false)
            expect(body.job.key).toBe('beets')
            expect(body.job.runId).toBe('run-a')
            // `isAttachedJobDeleteConflict` reads the message, not the code.
            expect(body.error).toMatch(/attached job/i)

            // The work and its record both survive.
            expect(store.sessionJobs.get(SESSION_ID, 'beets')).not.toBeNull()
            expect(store.sessionJobs.getPrimaryLiveRunning(SESSION_ID)).not.toBeNull()

            // Who was told: one line, naming the actor, the row, and that it was alive.
            const refused = audit.filter((line) => line.startsWith('[session-job-audit] refused-live'))
            expect(refused).toHaveLength(1)
            expect(refused[0]).toContain(`user=${USER_ID}`)
            expect(refused[0]).toContain('ns=default')
            expect(refused[0]).toContain(`session=${SESSION_ID}`)
            expect(refused[0]).toContain('job=beets')
            expect(refused[0]).toContain('run=run-a')
            expect(refused[0]).toContain('state=live')
            expect(refused[0]).toMatch(/heartbeat=\d+(ms|s|min|h)-ago/)
        } finally {
            restore()
        }
    })

    it('removes that live meter when the caller names what it is erasing', async () => {
        const { app, store, audit, restore } = setup()
        try {
            expect((await put(app, 'exports', { label: 'nightly export', runId: 'run-b' })).status).toBe(200)

            const res = await remove(app, 'exports', '?confirm=live')

            expect(res.status).toBe(200)
            expect(await res.json()).toEqual({ ok: true })
            expect(store.sessionJobs.get(SESSION_ID, 'exports')).toBeNull()

            const deleted = audit.filter((line) => line.startsWith('[session-job-audit] deleted'))
            expect(deleted).toHaveLength(1)
            expect(deleted[0]).toContain('job=exports')
            expect(deleted[0]).toContain('state=live')
            expect(deleted[0]).toContain('confirmed=confirm=live')
        } finally {
            restore()
        }
    })

    it('removes a zombie meter without a confirmation, and says it was stale', async () => {
        const { app, store, audit, restore } = setup()
        try {
            // Written when its supervisor was still reporting, and never again: the
            // shape the whole audit is about (a container restarted, a machine slept).
            store.sessionJobs.upsert(
                SESSION_ID,
                'r11s',
                { label: 'R11s VM', status: 'running', runId: 'run-zombie' },
                Date.now() - ATTACHED_JOB_STALE_MS - 60_000
            )

            const res = await remove(app, 'r11s')

            expect(res.status).toBe(200)
            expect(store.sessionJobs.get(SESSION_ID, 'r11s')).toBeNull()

            const deleted = audit.filter((line) => line.startsWith('[session-job-audit] deleted'))
            expect(deleted).toHaveLength(1)
            expect(deleted[0]).toContain('job=r11s')
            expect(deleted[0]).toContain('status=running')
            expect(deleted[0]).toContain('state=stale')
            // It named nothing, and the line says so rather than inventing a confirmation.
            expect(deleted[0]).not.toContain('confirmed=')
        } finally {
            restore()
        }
    })

    it('keeps the answers it gave before: 404 for a key that is gone, 409 for a generation that moved', async () => {
        const { app, audit, restore } = setup()
        try {
            expect((await put(app, 'beets', { label: 'beets import', runId: 'run-a' })).status).toBe(200)

            const gone = await remove(app, 'missing')
            expect(gone.status).toBe(404)
            expect(await gone.json()).toEqual({ error: 'Job not found' })

            const moved = await remove(app, 'beets', '?expectedRunId=run-old')
            expect(moved.status).toBe(409)
            expect(await moved.json()).toEqual({
                error: 'Job run mismatch: expectedRunId does not match the current run (key was reused).'
            })

            // Neither attempt removed anything, so neither is a receipt — a client
            // looping on them must not be able to grow the log.
            expect(audit.filter((line) => line.startsWith('[session-job-audit]'))).toEqual([])
        } finally {
            restore()
        }
    })
})
