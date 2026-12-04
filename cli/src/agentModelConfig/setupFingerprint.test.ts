import { afterEach, describe, expect, it } from 'vitest'
import { chmodSync, mkdtempSync, rmSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { computeSetupFingerprint, resetSetupFingerprintForTests, setupFiles, startSetupFingerprintWatcher } from './setupFingerprint'

describe('setup fingerprint', () => {
    const dirs: string[] = []
    afterEach(() => {
        resetSetupFingerprintForTests()
        while (dirs.length > 0) rmSync(dirs.pop()!, { recursive: true, force: true })
    })

    it('moves when a file appears, changes, or changes back; stays for a touch that changes neither size nor time', async () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-setup-fingerprint-'))
        dirs.push(dir)
        const a = join(dir, 'a.yml')
        const b = join(dir, 'b.yml')
        const empty = await computeSetupFingerprint([a, b])
        expect(empty).toMatch(/^[0-9a-f]{64}$/)
        // Two different machines with the same files absent do not differ; a file that exists makes them differ.
        writeFileSync(a, '- id: x\n')
        const withA = await computeSetupFingerprint([a, b])
        expect(withA).not.toBe(empty)
        utimesSync(a, 1_700_000_000, 1_700_000_000)
        const touched = await computeSetupFingerprint([a, b])
        expect(touched).not.toBe(withA)
        expect(await computeSetupFingerprint([a, b])).toBe(touched)
        writeFileSync(b, 'refs: {}\n')
        expect(await computeSetupFingerprint([a, b])).not.toBe(touched)
        rmSync(b)
        expect(await computeSetupFingerprint([a, b])).toBe(touched)
        // Permission changes alone do not count: only size and modification time are read.
        chmodSync(a, 0o600)
        expect(await computeSetupFingerprint([a, b])).toBe(touched)
    })

    it('names the files of a machine\'s setup when they are given; nothing real inside a test', () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-setup-files-'))
        dirs.push(dir)
        const files = setupFiles({ claudeSettingsPath: join(dir, 'settings.json'), dshHome: join(dir, 'dsh'), env: { HOME: dir } })
        expect(files).toEqual([
            join(dir, 'settings.json'),
            join(dir, 'dsh', 'profiles', 'acp', 'cordis.patch.yml'),
            join(dir, 'dsh', 'cordis.patch.yml'),
            join(dir, 'dsh', '.credentials.yaml'),
            join(dir, 'dsh', 'profiles', 'acp', 'cordis.yml'),
        ])
        expect(setupFiles({ env: { HOME: dir } })).toEqual([])
    })

    it('keeps the last value computed in the background for the heartbeat, and stops when told', async () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-setup-watcher-'))
        dirs.push(dir)
        const file = join(dir, 'cordis.patch.yml')
        const stop = startSetupFingerprintWatcher([file], 20)
        try {
            let value: string | undefined
            for (let i = 0; i < 100 && !value; i += 1) {
                await new Promise((resolve) => setTimeout(resolve, 10))
                const { currentSetupFingerprint } = await import('./setupFingerprint')
                value = currentSetupFingerprint()
            }
            expect(value).toMatch(/^[0-9a-f]{64}$/)
            expect(value).toBe(await computeSetupFingerprint([file]))
        } finally {
            stop()
        }
    })
})
