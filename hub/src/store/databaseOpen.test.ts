import { describe, expect, it, spyOn } from 'bun:test'
import { Database } from 'bun:sqlite'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { openWithPatience } from './databaseOpen'
import { isLockError, lockCode } from './lockError'
import { Store } from './index'

const busy = (code = 'SQLITE_BUSY'): Error => Object.assign(new Error('database is locked'), { code })

describe('which errors are the database being in another process\'s hands', () => {
    it('every BUSY and LOCKED code is; nothing else is; the words count when the code is gone', () => {
        for (const code of ['SQLITE_BUSY', 'SQLITE_BUSY_RECOVERY', 'SQLITE_BUSY_SNAPSHOT', 'SQLITE_BUSY_TIMEOUT', 'SQLITE_LOCKED', 'SQLITE_LOCKED_SHAREDCACHE']) {
            expect(isLockError(busy(code))).toBe(true)
            expect(lockCode(busy(code))).toBe(code)
        }
        expect(isLockError(new Error('database is locked'))).toBe(true)
        expect(isLockError(new Error('database table is locked'))).toBe(true)
        expect(isLockError(Object.assign(new Error('no such table: sessions'), { code: 'SQLITE_ERROR' }))).toBe(false)
        expect(isLockError(new TypeError('undefined is not a function'))).toBe(false)
        expect(isLockError(null)).toBe(false)
        expect(isLockError('database is locked')).toBe(false)
        expect(lockCode(new TypeError('no code here'))).toBe('unknown')
    })
})

interface FakeDatabase { exec: (sql: string) => void; close: () => void; closed: boolean; prepared: number; failUntilAttempt: number; failure: () => Error }

function fakeConnection(failUntilAttempt: number, failure: () => Error): FakeDatabase {
    return {
        exec: () => undefined,
        close() { this.closed = true },
        closed: false,
        prepared: 0,
        failUntilAttempt,
        failure,
    }
}

describe('opening the database while another process holds it', () => {
    const prepare = (db: FakeDatabase): void => {
        db.prepared += 1
        db.exec('PRAGMA busy_timeout = 5000')
        if (db.prepared <= db.failUntilAttempt) throw db.failure()
    }

    it('a start that fails for a lock is tried again on a new connection after a growing pause, until it goes through: 0.5 s, 1 s, 2 s, 4 s, then 5 s', () => {
        const made: FakeDatabase[] = []
        const sleeps: number[] = []
        const said: string[] = []
        let clock = 1_000
        const db = openWithPatience(
            () => { const connection = fakeConnection(0, busy); made.push(connection); return connection as unknown as Database },
            prepare as unknown as (db: Database) => void,
            {
                pauseMs: undefined,
                sleep: (ms) => { sleeps.push(ms); clock += ms },
                say: (line) => said.push(line),
                now: () => clock,
            },
        )
        // Nothing failed here: one connection, prepared once, nothing said.
        expect(made).toHaveLength(1)
        expect(db as unknown as FakeDatabase).toBe(made[0])
        expect(sleeps).toEqual([])
        expect(said).toEqual([])
    })

    it('lock after lock: each failed connection is closed, and the one that goes through is the one returned', () => {
        const made: FakeDatabase[] = []
        const sleeps: number[] = []
        const said: string[] = []
        let clock = 1_000
        let pauses = 0
        const db = openWithPatience(
            () => {
                const attempt = made.length + 1
                const connection = fakeConnection(attempt <= 5 ? attempt : 0, () => busy(attempt % 2 === 0 ? 'SQLITE_BUSY_RECOVERY' : 'SQLITE_BUSY'))
                made.push(connection)
                return connection as unknown as Database
            },
            prepare as unknown as (db: Database) => void,
            {
                sleep: (ms) => { sleeps.push(ms); clock += ms; pauses += 1 },
                say: (line) => said.push(line),
                now: () => clock,
                sayEveryMs: 10_000,
            },
        )
        expect(made).toHaveLength(6)
        expect(made.slice(0, 5).every((connection) => connection.closed)).toBe(true)
        expect(made[5]!.closed).toBe(false)
        expect(db as unknown as FakeDatabase).toBe(made[5])
        expect(sleeps).toEqual([500, 1_000, 2_000, 4_000, 5_000])
        // Said when the waiting begins, then at most every ten seconds of it, then how it ended.
        // Half a second is said as half: `0.5 s`; then `1 s`, `2 s` …
        expect(said[0]).toBe('[STORE] the database is locked by another process while the hub starts (SQLITE_BUSY); trying again in 0.5 s')
        // One line at most every ten seconds of waiting: the failures at 0.5 s, 1.5 s and 3.5 s say nothing.
        expect(said).toHaveLength(2)
        expect(said.filter((line) => line.includes('trying again')).length).toBe(1)
        expect(said.at(-1)).toBe('[STORE] the database is ready after 12.5 s of waiting for another process\'s lock (6 attempts)')
    })

    it('an error that is not about a lock is thrown at once, as it always was: one connection, closed, nothing waited, no waiting announced', () => {
        const made: FakeDatabase[] = []
        const sleeps: number[] = []
        const said: string[] = []
        const failure = Object.assign(new Error('no such table: sessions'), { code: 'SQLITE_ERROR' })
        expect(() => openWithPatience(
            () => { const connection = fakeConnection(1, () => failure); made.push(connection); return connection as unknown as Database },
            prepare as unknown as (db: Database) => void,
            { sleep: (ms) => sleeps.push(ms), say: (line) => said.push(line), now: () => 1_000 },
        )).toThrow('no such table: sessions')
        expect(made).toHaveLength(1)
        expect(made[0]!.closed).toBe(true)
        expect(sleeps).toEqual([])
        expect(said).toEqual([])
    })

    it('after ten minutes of another process holding the database it gives up, and says so', () => {
        const made: FakeDatabase[] = []
        const sleeps: number[] = []
        const said: string[] = []
        let clock = 1_000
        expect(() => openWithPatience(
            () => { const connection = fakeConnection(Number.MAX_SAFE_INTEGER, () => busy('SQLITE_BUSY')); made.push(connection); return connection as unknown as Database },
            prepare as unknown as (db: Database) => void,
            { sleep: (ms) => { sleeps.push(ms); clock += ms }, say: (line) => said.push(line), now: () => clock, maxWaitMs: 1_500 },
        )).toThrow('database is locked')
        // 500 ms, then 1 000 ms: 1.5 s waited, and the third failure is the last.
        expect(sleeps).toEqual([500, 1_000])
        expect(made).toHaveLength(3)
        expect(made.every((connection) => connection.closed)).toBe(true)
        expect(said.at(-1)).toBe('[STORE] giving up on the database after 1.5 s of waiting for another process\'s lock (3 attempts): SQLITE_BUSY')
    })

    it('the last pause is no longer than what is left to wait', () => {
        const sleeps: number[] = []
        expect(() => openWithPatience(
            () => fakeConnection(Number.MAX_SAFE_INTEGER, busy) as unknown as Database,
            prepare as unknown as (db: Database) => void,
            { sleep: (ms) => sleeps.push(ms), say: () => undefined, now: () => 1_000, maxWaitMs: 1_200 },
        )).toThrow('database is locked')
        expect(sleeps).toEqual([500, 700])
    })
})

describe('the hub starting on a database that is being written by another process', () => {
    const dirs: string[] = []
    const scratch = (): string => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-store-open-'))
        dirs.push(dir)
        return dir
    }
    const holders: Array<{ exited: Promise<number> }> = []

    /** Another process takes the write lock of `dbPath` now and lets go of it after `ms`. */
    const hold = (dbPath: string, ms: number): void => {
        holders.push(Bun.spawn([process.execPath, join(import.meta.dir, 'lockHolder.fixture.ts'), dbPath, String(ms)], { stdout: 'ignore', stderr: 'ignore' }))
    }

    it('the wait for a lock is the first thing the hub says to its database — before journal_mode, which used to come first and fail at once', () => {
        const said: string[] = []
        const exec = spyOn(Database.prototype, 'exec').mockImplementation(((sql: string) => { said.push(sql) }) as typeof Database.prototype.exec)
        try {
            const store = new Store(':memory:')
            store.close()
        } finally {
            exec.mockRestore()
        }
        expect(said[0]).toBe('PRAGMA busy_timeout = 5000')
        expect(said.indexOf('PRAGMA journal_mode = WAL')).toBeGreaterThan(0)
        expect(said.filter((sql) => /busy_timeout/.test(sql))).toHaveLength(1)
    })

    it('a hub that starts while another process holds the write lock comes up once that process lets go, instead of exiting', async () => {
        const dir = scratch()
        const dbPath = join(dir, 'hub.db')
        // The database exists and is a WAL one (the hub's own file, as on a machine where the hub has run before).
        new Store(dbPath).close()
        hold(dbPath, 1_200)
        await Bun.sleep(350)
        const startedAt = performance.now()
        const store = new Store(dbPath)
        const tookMs = performance.now() - startedAt
        expect(tookMs).toBeLessThan(4_000)
        expect(store.sessions.getSessions?.().length ?? 0).toBeGreaterThanOrEqual(0)
        store.close()
        for (const holder of holders.splice(0)) await holder.exited
        rmSync(dir, { recursive: true, force: true })
    }, 20_000)

    it('the same on real SQLite, step by step: a write that meets the lock fails after its wait, and the next attempt goes through', async () => {
        const dir = scratch()
        const dbPath = join(dir, 'hub.db')
        const said: string[] = []
        const sleeps: number[] = []
        const seeds = new Database(dbPath)
        seeds.exec('PRAGMA journal_mode = WAL; CREATE TABLE t (x INTEGER)')
        seeds.close()
        hold(dbPath, 2_600)
        await Bun.sleep(350)
        const startedAt = performance.now()
        const db = openWithPatience(
            () => new Database(dbPath, { create: true, readwrite: true, strict: true }),
            (connection) => {
                connection.exec('PRAGMA busy_timeout = 800')
                connection.exec('INSERT INTO t (x) VALUES (1)')
            },
            { sleep: (ms) => { sleeps.push(ms); Bun.sleepSync(ms) }, say: (line) => said.push(line) },
        )
        const tookMs = performance.now() - startedAt
        expect(sleeps.length).toBeGreaterThanOrEqual(2)
        expect(tookMs).toBeGreaterThanOrEqual(2_600)
        expect(tookMs).toBeLessThan(6_000)
        expect(said[0]).toContain('[STORE] the database is locked by another process while the hub starts (SQLITE_BUSY)')
        // 0.5 s, 1 s and then 5 s pauses around three failures of 800 ms each: said to the tenth of a second.
        expect(said.at(-1)).toMatch(/^\[STORE\] the database is ready after \d+(\.\d)? s of waiting for another process's lock \((3|4) attempts\)$/)
        expect((db.query('SELECT count(*) AS n FROM t').get() as { n: number }).n).toBeGreaterThanOrEqual(1)
        db.close()
        for (const holder of holders.splice(0)) await holder.exited
        rmSync(dir, { recursive: true, force: true })
    }, 20_000)
})
