import { afterEach, describe, expect, it } from 'vitest'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { readDshLastUsedModel } from './dshSessionState'

describe('what dsh keeps of what a session last ran on', () => {
    const dirs: string[] = []
    const home = () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-dsh-state-'))
        dirs.push(dir)
        return dir
    }
    afterEach(() => {
        while (dirs.length) rmSync(dirs.pop()!, { recursive: true, force: true })
    })

    it("is read from the session's project cache, under the home dsh is told of (DSH_HOME)", async () => {
        const dir = home()
        const cache = join(dir, 'storages', 'session_projcache', 'sessions')
        mkdirSync(cache, { recursive: true })
        const lastUsed = { provider: 'hapi-8a1cdb8b', model: 'deepseek-v4-flash-aipm' }
        writeFileSync(join(cache, 'dsh-1.json'), JSON.stringify({
            version: 7,
            record: { identity: { formatVersion: 4 }, rows: { modelSelection: { ver: 3, seq: 1, val: { lastUsed, pending: null } } } },
        }))
        expect(await readDshLastUsedModel('dsh-1', { DSH_HOME: dir })).toEqual(lastUsed)
    })

    it('says nothing of a session it has no record of, of a record that is not as expected, or of a name that is no session id', async () => {
        const dir = home()
        const cache = join(dir, 'storages', 'session_projcache', 'sessions')
        mkdirSync(cache, { recursive: true })
        writeFileSync(join(cache, 'torn.json'), '{ not json')
        writeFileSync(join(cache, 'nameless.json'), JSON.stringify({ record: { rows: { modelSelection: { val: { lastUsed: { provider: '', model: 'x' } } } } } }))
        writeFileSync(join(cache, 'older.json'), JSON.stringify({ record: { rows: {} } }))
        const env = { DSH_HOME: dir }
        expect(await readDshLastUsedModel('never-seen', env)).toBeNull()
        expect(await readDshLastUsedModel('torn', env)).toBeNull()
        expect(await readDshLastUsedModel('nameless', env)).toBeNull()
        expect(await readDshLastUsedModel('older', env)).toBeNull()
        expect(await readDshLastUsedModel('../etc/passwd', env)).toBeNull()
    })
})
