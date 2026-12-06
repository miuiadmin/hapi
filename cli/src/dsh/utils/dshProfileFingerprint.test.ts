import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { chmodSync, mkdirSync, mkdtempSync, renameSync, rmSync, symlinkSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { readDshLaunchFingerprint, readDshProfileFingerprint, resolveDshHomePatchPath, resolveDshProfileDir } from './dshProfileFingerprint'

describe('resolveDshProfileDir', () => {
    it('defaults to the acp profile under the dsh home', () => {
        expect(resolveDshProfileDir({}, '/home/tester')).toBe('/home/tester/.dsh/profiles/acp')
    })

    it('prefers an explicit HAPI_DSH_PROFILE_DIR', () => {
        expect(resolveDshProfileDir({ HAPI_DSH_PROFILE_DIR: ' /custom/profile ' }, '/home/tester')).toBe('/custom/profile')
    })

    it('uses DSH_HOME and the actual CLI profile rather than the inherited DSH_PROFILE', () => {
        expect(resolveDshProfileDir({ DSH_HOME: '~/isolated', DSH_PROFILE: 'wrong', HAPI_DSH_ACP_ARGS_JSON: '["--profile=canary"]' }, '/home/tester'))
            .toBe('/home/tester/isolated/profiles/canary')
    })

    it('finds the home-level overlay under the default dsh home, or under $DSH_HOME', () => {
        expect(resolveDshHomePatchPath({}, '/home/tester')).toBe('/home/tester/.dsh/cordis.patch.yml')
        expect(resolveDshHomePatchPath({ DSH_HOME: ' /opt/dsh-home ' }, '/home/tester')).toBe('/opt/dsh-home/cordis.patch.yml')
    })
})

describe('DshProfileFingerprint', () => {
    let dir = ''
    // The home-level overlay lives outside the profile directory.
    const homePatch = join(mkdtempSync(join(tmpdir(), 'hapi-dsh-home-')), 'cordis.patch.yml')
    beforeEach(() => { dir = mkdtempSync(join(tmpdir(), 'hapi-dsh-profile-')) })
    afterEach(() => { rmSync(dir, { recursive: true, force: true }) })

    it('changes when a tracked file changes, and only then', async () => {
        const before = await readDshProfileFingerprint(dir, homePatch)
        expect(before).toMatch(/^[0-9a-f]{64}$/)

        writeFileSync(join(dir, 'package.json'), '{"name":"a"}')
        expect(await readDshProfileFingerprint(dir, homePatch)).not.toBe(before)
        const withManifest = await readDshProfileFingerprint(dir, homePatch)

        // A rewrite that changed nothing (a sync tool, a checkout, a touch)
        // compares equal: it must not cost a session its child process.
        writeFileSync(join(dir, 'package.json'), '{"name":"a"}')
        utimesSync(join(dir, 'package.json'), new Date(), new Date(Date.now() + 5000))
        expect(await readDshProfileFingerprint(dir, homePatch)).toBe(withManifest)

        writeFileSync(join(dir, 'cordis.patch.yml'), 'id: llm-pi-ai\n')
        const withOverlay = await readDshProfileFingerprint(dir, homePatch)
        expect(withOverlay).not.toBe(withManifest)

        writeFileSync(join(dir, 'cordis.patch.yml'), 'id: llm-pi-ai\nid: acp\n')
        expect(await readDshProfileFingerprint(dir, homePatch)).not.toBe(withOverlay)

        rmSync(join(dir, 'package.json'))
        expect(await readDshProfileFingerprint(dir, homePatch)).not.toBe(withOverlay)
    })

    it('ignores files it does not track', async () => {
        const before = await readDshProfileFingerprint(dir, homePatch)
        writeFileSync(join(dir, 'README.md'), 'notes')
        writeFileSync(join(dir, 'cordis.yml'), 'regenerated empty root')
        expect(await readDshProfileFingerprint(dir, homePatch)).toBe(before)
    })

    it('counts the home-level overlay, which dsh composes after the profile', async () => {
        const before = await readDshProfileFingerprint(dir, homePatch)
        writeFileSync(homePatch, 'id: session-log-deepseek\ndisabled: true\n')
        expect(await readDshProfileFingerprint(dir, homePatch)).not.toBe(before)
    })

    it.skipIf(process.platform === 'win32')('detects an npm upgrade even when the executable and its symlink are unchanged', async () => {
        const root = join(dir, 'lib', 'node_modules', '@deepseek-ai', 'dsh')
        mkdirSync(join(root, 'lib'), { recursive: true })
        mkdirSync(join(dir, 'bin'))
        const executable = join(root, 'lib', 'bin.js')
        writeFileSync(executable, '#!/usr/bin/env node\n')
        chmodSync(executable, 0o755)
        symlinkSync(executable, join(dir, 'bin', 'dsh'))
        const read = () => readDshLaunchFingerprint({ PATH: join(dir, 'bin'), DSH_HOME: dir })
        const manifest = join(root, 'package.json')
        writeFileSync(manifest, '{"name":"@deepseek-ai/dsh","version":"0.2.2-rc.5"}')
        const before = await read()
        expect(await read()).toBe(before)
        writeFileSync(manifest, '{"name":"@deepseek-ai/dsh","version":"0.2.2-rc.6"}')
        const after = await read()
        expect(after).not.toBe(before)
        const replacement = join(root, 'lib', 'bin-next.js')
        writeFileSync(replacement, '#!/usr/bin/env node\n', { mode: 0o755 })
        renameSync(replacement, executable)
        expect(await read()).not.toBe(after)
    })

    it('detects actual CLI overlays and locks out a half-installed graph', async () => {
        const extra = join(dir, 'my.patch.yml')
        const profile = join(dir, 'profiles', 'canary')
        const read = () => readDshLaunchFingerprint({
            DSH_HOME: dir, PATH: '', HAPI_DSH_ACP_ARGS_JSON: JSON.stringify(['--profile=canary', '--patch', extra]),
        })
        mkdirSync(profile, { recursive: true })
        const before = await read()
        writeFileSync(extra, 'v2')
        expect(await read()).not.toBe(before)
        writeFileSync(join(profile, 'package.json.lock'), '1\n')
        expect(await read()).toBeNull()
        rmSync(join(profile, 'package.json.lock'))
        const expected = await read()
        mkdirSync(join(profile, 'node_modules', '.pnpm'), { recursive: true })
        writeFileSync(join(profile, 'node_modules', '.pnpm', 'lock.yaml'), 'new graph')
        const installed = await read()
        expect(installed).not.toBe(expected)
        writeFileSync(join(profile, '.hapi-reload'), 'local build 2\n')
        expect(await read()).not.toBe(installed)
    })

    it('reads a missing file as a value of its own, not as a failure', async () => {
        // present → absent must count as a change; the reader only returns
        // null when it itself fails, and null must never read as "changed".
        writeFileSync(join(dir, 'pnpm-lock.yaml'), 'lockfileVersion: 9')
        const present = await readDshProfileFingerprint(dir, homePatch)
        rmSync(join(dir, 'pnpm-lock.yaml'))
        const absent = await readDshProfileFingerprint(dir, homePatch)
        expect(absent).not.toBe(present)
        expect(absent).not.toBeNull()

        const failing = vi.fn(async () => { throw new Error('EIO') })
        await expect(readDshProfileFingerprint(dir, homePatch, failing)).rejects.toThrow('EIO')
    })
})
