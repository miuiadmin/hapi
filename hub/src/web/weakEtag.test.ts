import { describe, expect, it } from 'bun:test'
import { Hono } from 'hono'
import type { Machine, Session, SyncEngine } from '../sync/syncEngine'
import type { WebAppEnv } from './middleware/auth'
import { createMachinesRoutes } from './routes/machines'
import { createSessionsRoutes } from './routes/sessions'
import { computeWeakEtag, ifNoneMatchMatches } from './weakEtag'

function createAuthedApp(): Hono<WebAppEnv> {
    const app = new Hono<WebAppEnv>()
    app.use('/api/*', async (c, next) => {
        c.set('namespace', 'default')
        await next()
    })
    return app
}

describe('weakEtag helpers (OPT-24a)', () => {
    it('generates deterministic weak ETags and performs RFC 9110 weak comparison', () => {
        const tag = computeWeakEtag('{"ok":true}')
        expect(tag).toMatch(/^W\/"[A-Za-z0-9_-]{22}"$/)
        expect(computeWeakEtag('{"ok":true}')).toBe(tag)
        expect(computeWeakEtag('{"ok":false}')).not.toBe(tag)

        expect(ifNoneMatchMatches(undefined, tag)).toBe(false)
        expect(ifNoneMatchMatches(tag, tag)).toBe(true)
        expect(ifNoneMatchMatches(tag.slice(2), tag)).toBe(true)
        expect(ifNoneMatchMatches(`W/"other", ${tag}`, tag)).toBe(true)
        expect(ifNoneMatchMatches('*', tag)).toBe(true)
        expect(ifNoneMatchMatches('W/"different"', tag)).toBe(false)
    })
})

describe('high-frequency read-only JSON routes weak ETag / 304 (OPT-24a)', () => {
    it('returns weak ETag and 304 on GET /api/sessions even though serverTime and attachedJobUpdatedAt advance', async () => {
        let watermark = 1000
        let summaryText = 'Initial summary'
        const session = {
            id: 'session-1',
            namespace: 'default',
            seq: 1,
            createdAt: 100,
            updatedAt: 200,
            active: true,
            activeAt: 200,
            metadata: {
                path: '/tmp/project',
                host: 'mac',
                flavor: 'dsh',
                summary: { text: summaryText, updatedAt: 200 }
            },
            metadataVersion: 1,
            agentState: null,
            agentStateVersion: 1,
            thinking: false,
            thinkingAt: 0
        } as unknown as Session

        const engine = {
            getSessionsByNamespace: () => [{
                ...session,
                metadata: { ...session.metadata, summary: { text: summaryText, updatedAt: 200 } }
            }],
            getFutureScheduledMessageCounts: () => new Map(),
            getNextScheduledAtBySessionIds: () => new Map(),
            getSessionTaskSummaries: () => new Map(),
            allocateAttachedJobVersion: () => ++watermark,
            getPrimaryAttachedJobsBySessionIds: () => new Map()
        } as unknown as SyncEngine

        const app = createAuthedApp()
        app.route('/api', createSessionsRoutes(() => engine))

        const first = await app.request('/api/sessions')
        expect(first.status).toBe(200)
        const etag = first.headers.get('ETag')
        expect(etag).toMatch(/^W\/"/)
        expect(first.headers.get('Cache-Control')).toBe('no-cache')
        const firstJson = await first.json() as { sessions: unknown[]; serverTime: number }
        expect(firstJson.sessions).toHaveLength(1)

        // Second request with matching If-None-Match gets 304 even though watermark + Date.now() changed.
        const second = await app.request('/api/sessions', {
            headers: { 'If-None-Match': etag! }
        })
        expect(second.status).toBe(304)
        expect(second.headers.get('ETag')).toBe(etag)
        expect(second.headers.get('Cache-Control')).toBe('no-cache')
        expect(await second.text()).toBe('')

        // Mutating underlying session state invalidates the ETag and returns fresh 200 JSON.
        summaryText = 'Updated summary'
        const third = await app.request('/api/sessions', {
            headers: { 'If-None-Match': etag! }
        })
        expect(third.status).toBe(200)
        expect(third.headers.get('ETag')).not.toBe(etag)
    })

    it('returns weak ETag and 304 on GET /api/machines and GET /api/machines/:id/dsh-models', async () => {
        const machine = {
            id: 'machine-1',
            namespace: 'default',
            active: true,
            activeAt: 100,
            createdAt: 50,
            updatedAt: 100,
            metadata: { host: 'mac-mini', platform: 'darwin' },
            metadataVersion: 1,
            daemonState: null,
            daemonStateVersion: 1
        } as unknown as Machine

        let models = [{ id: 'deepseek-chat', name: 'DeepSeek Chat' }]
        const engine = {
            getOnlineMachinesByNamespace: () => [machine],
            getMachine: (id: string) => (id === 'machine-1' ? machine : undefined),
            listDshModelsForMachine: async () => ({ success: true, models })
        } as unknown as SyncEngine

        const app = createAuthedApp()
        app.route('/api', createMachinesRoutes(() => engine))

        const machinesFirst = await app.request('/api/machines')
        expect(machinesFirst.status).toBe(200)
        const machinesEtag = machinesFirst.headers.get('ETag')!
        expect(machinesEtag).toMatch(/^W\/"/)
        expect(machinesFirst.headers.get('Cache-Control')).toBe('no-cache')

        const machinesNotModified = await app.request('/api/machines', {
            headers: { 'If-None-Match': machinesEtag }
        })
        expect(machinesNotModified.status).toBe(304)
        expect(machinesNotModified.headers.get('ETag')).toBe(machinesEtag)
        expect(machinesNotModified.headers.get('Cache-Control')).toBe('no-cache')

        const dshFirst = await app.request('/api/machines/machine-1/dsh-models')
        expect(dshFirst.status).toBe(200)
        const dshEtag = dshFirst.headers.get('ETag')!
        expect(dshEtag).toMatch(/^W\/"/)

        const dshNotModified = await app.request('/api/machines/machine-1/dsh-models', {
            headers: { 'If-None-Match': dshEtag }
        })
        expect(dshNotModified.status).toBe(304)

        models = [...models, { id: 'deepseek-reasoner', name: 'DeepSeek R1' }]
        const dshChanged = await app.request('/api/machines/machine-1/dsh-models', {
            headers: { 'If-None-Match': dshEtag }
        })
        expect(dshChanged.status).toBe(200)
        expect(dshChanged.headers.get('ETag')).not.toBe(dshEtag)
    })

    it('returns weak ETag and 304 on skills, slash-commands, and dsh-models while skipping ETag on transient failures', async () => {
        const session = {
            id: 'session-1',
            namespace: 'default',
            active: true,
            metadata: { flavor: 'dsh', path: '/tmp/repo' }
        } as unknown as Session

        let skillsSuccess = true
        const engine = {
            resolveSessionAccess: (id: string) => (
                id === 'session-1'
                    ? { ok: true, sessionId: 'session-1', session }
                    : { ok: false, reason: 'not-found' }
            ),
            getSession: (id: string) => (id === 'session-1' ? session : undefined),
            listSkills: async () => (
                skillsSuccess
                    ? { success: true, skills: [{ name: 'skill-a', description: 'A' }] }
                    : { success: false, error: 'temporary failure' }
            ),
            listSlashCommands: async () => ({
                success: true,
                commands: [{ name: 'help', source: 'builtin' }]
            }),
            listDshModelsForSession: async () => ({
                success: true,
                models: [{ id: 'm1', name: 'Model 1' }]
            })
        } as unknown as SyncEngine

        const app = createAuthedApp()
        app.route('/api', createSessionsRoutes(() => engine))

        for (const path of [
            '/api/sessions/session-1/skills',
            '/api/sessions/session-1/slash-commands',
            '/api/sessions/session-1/dsh-models'
        ]) {
            const first = await app.request(path)
            expect(first.status).toBe(200)
            const etag = first.headers.get('ETag')
            expect(etag).toMatch(/^W\/"/)
            expect(first.headers.get('Cache-Control')).toBe('no-cache')

            const second = await app.request(path, {
                headers: { 'If-None-Match': etag! }
            })
            expect(second.status).toBe(304)
            expect(second.headers.get('ETag')).toBe(etag)
            expect(second.headers.get('Cache-Control')).toBe('no-cache')
            expect(await second.text()).toBe('')
        }

        // Transient { success: false } must not attach an ETag.
        skillsSuccess = false
        const failed = await app.request('/api/sessions/session-1/skills')
        expect(failed.status).toBe(200)
        expect(failed.headers.get('ETag')).toBeNull()
    })
})
