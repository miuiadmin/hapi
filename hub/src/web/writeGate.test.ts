import { afterAll, afterEach, beforeAll, describe, expect, it } from 'bun:test'
import { Database } from 'bun:sqlite'
import { randomBytes } from 'node:crypto'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { _resetConfigurationForTests, createConfiguration } from '../configuration'
import { Store } from '../store'
import { createWebApp, WRITE_GATE_RETRY_AFTER_S } from './server'

const JWT_SECRET = new Uint8Array(randomBytes(32))

let home: string | null = null
let previousHome: string | undefined

beforeAll(async () => {
    previousHome = process.env.HAPI_HOME
    home = mkdtempSync(join(tmpdir(), 'hapi-web-gate-home-'))
    process.env.HAPI_HOME = home
    _resetConfigurationForTests()
    await createConfiguration()
})

afterAll(() => {
    _resetConfigurationForTests()
    if (previousHome === undefined) delete process.env.HAPI_HOME
    else process.env.HAPI_HOME = previousHome
})

/** A hub whose database is a file, so that another connection can hold it as a maintenance job would. */
function hubOnAFile(): { store: Store; other: Database; dir: string; app: ReturnType<typeof createWebApp> } {
    const dir = mkdtempSync(join(tmpdir(), 'hapi-web-gate-'))
    const path = join(dir, 'hub.db')
    const store = new Store(path)
    const other = new Database(path, { create: true, readwrite: true, strict: true })
    const app = createWebApp({
        getSyncEngine: () => null,
        getSseManager: () => null,
        getVisibilityTracker: () => null,
        jwtSecret: JWT_SECRET,
        store,
        vapidPublicKey: 'test-vapid-public-key',
        embeddedAssetMap: null
    })
    return { store, other, dir, app }
}

async function until(what: () => boolean, ms = 5_000): Promise<void> {
    const deadline = Date.now() + ms
    while (!what()) {
        if (Date.now() > deadline) throw new Error('not in time')
        await Bun.sleep(10)
    }
}

describe('HTTP while the write gate is paused', () => {
    const made: Array<ReturnType<typeof hubOnAFile>> = []
    const make = (): ReturnType<typeof hubOnAFile> => {
        const hub = hubOnAFile()
        made.push(hub)
        return hub
    }
    afterEach(() => {
        for (const hub of made.splice(0)) {
            hub.store.close()
            hub.other.close()
            rmSync(hub.dir, { recursive: true, force: true })
        }
    })

    it('a write is refused at once with 503 and Retry-After; reads and /health go on; and everything is as before once the database answers', async () => {
        const { store, other, app } = make()
        const post = () => app.request('/api/sessions', { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{}' })
        // Before: the request reaches the hub (it says something about the body or the login, not about the database).
        const before = await post()
        expect(before.status).not.toBe(503)
        expect(store.writeGate.current).toBe('open')

        other.exec('BEGIN IMMEDIATE')
        // Refused from the first write after the lock, lock taken a moment ago or not: the gate asks the database for each write.
        const refused = await post()
        expect(refused.status).toBe(503)
        expect(refused.headers.get('Retry-After')).toBe(String(WRITE_GATE_RETRY_AFTER_S))
        expect(await refused.json()).toEqual({ error: 'database_busy', message: "The hub's database is being worked on by another process; write again in a few seconds.", retryAfterSeconds: WRITE_GATE_RETRY_AFTER_S })
        expect(store.writeGate.current).toBe('hesitating')
        // Half a second of the lock makes it a pause; the answer is the same all along.
        for (let i = 0; i < 70; i += 1) {
            expect((await post()).status).toBe(503)
            await Bun.sleep(10)
        }
        expect(store.writeGate.isPaused()).toBe(true)
        expect((await app.request('/api/sessions', { method: 'DELETE' })).status).toBe(503)
        // A read is answered, not refused; so is /health, whatever its method.
        const read = await app.request('/api/machines')
        expect(read.status).not.toBe(503)
        const health = await app.request('/health', { method: 'POST' })
        expect(health.status).not.toBe(503)

        other.exec('COMMIT')
        await until(() => store.writeGate.current === 'open')
        const after = await post()
        expect(after.status).toBe(before.status)
        // The lock lasted about a second: a pause, but under the two seconds it takes to be said.
        expect(store.writeGate.stats()).toMatchObject({ pauses: 0, shortPauses: 1, dropped: 0, redone: 0 })
    }, 20_000)
})
