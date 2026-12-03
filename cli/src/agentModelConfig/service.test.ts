import { afterEach, describe, expect, it } from 'vitest'
import {
    chmodSync,
    existsSync,
    mkdtempSync,
    readdirSync,
    readFileSync,
    rmSync,
    statSync,
    symlinkSync,
    writeFileSync,
} from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { atomicUpdateFile } from './atomicFile'
import { applyClaudeModelConfig } from './claudeWriter'
import { AgentModelConfigService } from './service'

describe('cli agentModelConfig', () => {
    const dirs: string[] = []

    function createTempDir(): string {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-cli-model-cfg-'))
        dirs.push(dir)
        return dir
    }

    afterEach(() => {
        while (dirs.length > 0) {
            rmSync(dirs.pop()!, { recursive: true, force: true })
        }
    })

    it('stays completely inert before first apply and never touches disk', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'claude-settings.json')
        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: {},
        })

        expect(await service.getHeartbeatReport()).toBeUndefined()
        expect(existsSync(settingsPath)).toBe(false)
        expect(existsSync(join(dir, 'agent-model-config'))).toBe(false)
    })

    it('writes only managed keys, preserves token/permissions/hooks/modelSettings, deletes unset keys without null, creates 0600 backup, and invalidates model cache', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        const fakeSecret = 'sk-test-secret-never-touch-123456'
        const original = {
            enabledPlugins: { myPlugin: true },
            env: {
                ANTHROPIC_AUTH_TOKEN: fakeSecret,
                ANTHROPIC_BASE_URL: 'https://old.example.com',
                ANTHROPIC_MODEL: 'old-model',
                CLAUDE_CODE_SUBAGENT_MODEL: 'old-subagent',
                CLAUDE_CODE_EFFORT_LEVEL: 'max',
                CLAUDE_CODE_EXPERIMENTAL_AGENT_TEAMS: '1',
            },
            model: 'sonnet',
            permissions: { allow: ['Bash(ls)'], deny: [] },
            hooks: { PreToolUse: [{ matcher: 'Bash' }] },
            modelSettings: {
                'glm-5.4': { autoCompactWindow: 900000 },
            },
        }
        writeFileSync(settingsPath, JSON.stringify(original, null, 2) + '\n', { mode: 0o600 })
        chmodSync(settingsPath, 0o600)

        let cacheInvalidations = 0
        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: {},
            now: () => 1700000000000,
            onCacheInvalidate: () => { cacheInvalidations += 1 },
        })

        const response = await service.apply({
            revision: 1,
            profile: {
                claude: {
                    baseUrl: 'https://new.example.com',
                    model: 'glm-5.4[1m]',
                    // subagentModel intentionally omitted -> must be deleted, NOT set to null
                    aliases: {
                        opus: { model: 'glm-5.4[1m]', name: 'glm-5.4' },
                        haiku: { model: 'glm-5.3-flash[1m]', name: 'glm-5.3-flash' },
                    },
                },
            },
        })

        expect(response.ok).toBe(true)
        expect(response.flavors.claude?.state).toBe('synced')
        expect(cacheInvalidations).toBe(1)

        // Response and state must NEVER leak the secret token
        const stateText = readFileSync(join(dir, 'agent-model-config', 'state.json'), 'utf8')
        expect(stateText).not.toContain(fakeSecret)
        expect(JSON.stringify(response)).not.toContain(fakeSecret)

        const written = JSON.parse(readFileSync(settingsPath, 'utf8'))
        expect(written.env.ANTHROPIC_AUTH_TOKEN).toBe(fakeSecret)
        expect(written.env.CLAUDE_CODE_EFFORT_LEVEL).toBe('max')
        expect(written.env.CLAUDE_CODE_EXPERIMENTAL_AGENT_TEAMS).toBe('1')
        expect(written.env.ANTHROPIC_BASE_URL).toBe('https://new.example.com')
        expect(written.env.ANTHROPIC_MODEL).toBe('glm-5.4[1m]')
        expect('CLAUDE_CODE_SUBAGENT_MODEL' in written.env).toBe(false)
        expect(written.env.ANTHROPIC_DEFAULT_OPUS_MODEL).toBe('glm-5.4[1m]')
        expect(written.env.ANTHROPIC_DEFAULT_OPUS_MODEL_NAME).toBe('glm-5.4')
        expect(written.env.ANTHROPIC_DEFAULT_HAIKU_MODEL).toBe('glm-5.3-flash[1m]')
        expect(written.env.ANTHROPIC_DEFAULT_HAIKU_MODEL_NAME).toBe('glm-5.3-flash')
        expect(written.permissions).toEqual(original.permissions)
        expect(written.hooks).toEqual(original.hooks)
        expect(written.modelSettings).toEqual(original.modelSettings)
        expect(written.model).toBe('sonnet')
        expect(Object.keys(written)).toEqual(Object.keys(original))

        // Backup created with 0o600
        const backupPath = response.flavors.claude?.backupPath
        expect(backupPath).toBeTruthy()
        expect(statSync(backupPath!).mode & 0o777).toBe(0o600)
        expect(JSON.parse(readFileSync(backupPath!, 'utf8'))).toEqual(original)

        // Heartbeat reports synced at revision 1
        expect(await service.getHeartbeatReport()).toEqual({
            revision: 1,
            appliedAt: 1700000000000,
            flavors: { claude: { state: 'synced' } },
        })
    })

    it('creates settings.json (0600) with only the managed keys when the machine has none, with no backup', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'fresh-home', '.claude', 'settings.json')
        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: {},
        })

        const res = await service.apply({
            revision: 1,
            profile: { claude: { baseUrl: 'https://llm.example.com', model: 'glm-5.4[1m]' } },
        })

        expect(res.ok).toBe(true)
        expect(JSON.parse(readFileSync(settingsPath, 'utf8'))).toEqual({
            env: { ANTHROPIC_BASE_URL: 'https://llm.example.com', ANTHROPIC_MODEL: 'glm-5.4[1m]' },
        })
        expect(statSync(settingsPath).mode & 0o777).toBe(0o600)
        expect(res.flavors.claude?.backupPath).toBeUndefined()
        expect(res.flavors.claude?.changedKeys).toEqual(['ANTHROPIC_BASE_URL', 'ANTHROPIC_MODEL'])

        // Applying nothing for Claude afterwards hands the keys back: the keys
        // are removed and the (now empty) env block stays.
        const cleared = await service.apply({ revision: 2, profile: {} })
        expect(cleared.ok).toBe(true)
        expect(JSON.parse(readFileSync(settingsPath, 'utf8'))).toEqual({ env: {} })
        expect(cleared.flavors.claude?.changedKeys).toEqual(['ANTHROPIC_BASE_URL', 'ANTHROPIC_MODEL'])
    })

    it('does not write, back up, or bump the file when nothing would change', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: {},
        })
        await service.apply({ revision: 1, profile: { claude: { baseUrl: 'https://llm.example.com' } } })
        const before = statSync(settingsPath)
        const beforeText = readFileSync(settingsPath, 'utf8')

        const again = await service.apply({ revision: 2, profile: { claude: { baseUrl: 'https://llm.example.com' } } })

        expect(again.ok).toBe(true)
        expect(again.flavors.claude?.changedKeys).toEqual([])
        expect(readFileSync(settingsPath, 'utf8')).toBe(beforeText)
        expect(statSync(settingsPath).mtimeMs).toBe(before.mtimeMs)
        // The file was created by the first apply, so nothing was ever backed up; the no-op adds none.
        const backupDir = join(dir, 'agent-model-config', 'backups')
        expect(existsSync(backupDir) ? readdirSync(backupDir) : []).toEqual([])
    })

    it('refuses to resolve the real Claude settings path inside a test runner', async () => {
        const dir = createTempDir()
        const service = new AgentModelConfigService({ baseDir: join(dir, 'agent-model-config'), runnerEnv: {} })
        const res = await service.apply({ revision: 1, profile: { claude: { baseUrl: 'https://llm.example.com' } } })
        // Reported as a failed apply for that flavor; nothing was written anywhere.
        expect(res.ok).toBe(false)
        expect(res.flavors.claude?.state).toBe('error')
        expect(res.flavors.claude?.error).toContain('explicit claudeSettingsPath')
        expect(res.flavors.claude?.files).toEqual([])
    })

    it('detects semantic drift on managed keys, ignores unmanaged edits, and flags credential swaps', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        writeFileSync(settingsPath, JSON.stringify({
            env: { ANTHROPIC_AUTH_TOKEN: 'sk-first-token' },
            permissions: { allow: [] },
        }, null, 2))

        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: {},
        })

        await service.apply({
            revision: 1,
            profile: { claude: { baseUrl: 'https://llm.example.com', model: 'glm-5.4[1m]' } },
        })

        // Edit an unmanaged field (like Claude Code updating permissions) -> still synced!
        const after = JSON.parse(readFileSync(settingsPath, 'utf8'))
        after.permissions.allow.push('Read')
        writeFileSync(settingsPath, JSON.stringify(after, null, 2))
        expect((await service.getHeartbeatReport())?.flavors.claude?.state).toBe('synced')

        // Edit a managed key + swap token (like cc-switch switching presets) -> drifted + credentialChanged!
        after.env.ANTHROPIC_BASE_URL = 'https://other-provider.example.com'
        after.env.ANTHROPIC_AUTH_TOKEN = 'sk-second-token'
        writeFileSync(settingsPath, JSON.stringify(after, null, 2))
        const driftReport = await service.getHeartbeatReport()
        expect(driftReport?.flavors.claude).toEqual({
            state: 'drifted',
            driftedKeys: ['ANTHROPIC_BASE_URL'],
            credentialChanged: true,
        })
    })

    it('reports envConflicts when runner process.env has a different value for a managed key', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: { ANTHROPIC_BASE_URL: 'https://legacy-env.example.com' },
        })

        const res = await service.apply({
            revision: 1,
            profile: { claude: { baseUrl: 'https://hub.example.com' } },
        })
        expect(res.ok).toBe(true)
        expect(res.flavors.claude?.state).toBe('conflict')
        expect(res.flavors.claude?.envConflicts).toEqual(['ANTHROPIC_BASE_URL'])
    })

    it('supports dryRun without creating backups or writing to disk', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        writeFileSync(settingsPath, JSON.stringify({ env: { ANTHROPIC_BASE_URL: 'https://old.example.com' } }, null, 2))
        const beforeRaw = readFileSync(settingsPath, 'utf8')

        const service = new AgentModelConfigService({
            baseDir: join(dir, 'agent-model-config'),
            claudeSettingsPath: settingsPath,
            runnerEnv: {},
        })

        const res = await service.apply({
            revision: 1,
            dryRun: true,
            profile: { claude: { baseUrl: 'https://new.example.com' } },
        })
        expect(res.ok).toBe(true)
        expect(res.dryRun).toBe(true)
        expect(res.flavors.claude?.changedKeys).toEqual(['ANTHROPIC_BASE_URL'])
        expect(readFileSync(settingsPath, 'utf8')).toBe(beforeRaw)
        expect(await service.getHeartbeatReport()).toBeUndefined()
    })

    it('fails closed on invalid JSON, non-object env, dangling symlinks, and TOCTOU races', async () => {
        const dir = createTempDir()

        // Invalid JSON
        const badJsonPath = join(dir, 'bad.json')
        writeFileSync(badJsonPath, '{ not json')
        await expect(applyClaudeModelConfig({
            config: { baseUrl: 'https://llm.example.com' },
            backupBaseDir: join(dir, 'backups'),
            settingsPath: badJsonPath,
            runnerEnv: {},
        })).rejects.toThrow('Cannot parse Claude settings.json')

        // Non-object env
        const badEnvPath = join(dir, 'bad-env.json')
        writeFileSync(badEnvPath, JSON.stringify({ env: ['nope'] }))
        await expect(applyClaudeModelConfig({
            config: { baseUrl: 'https://llm.example.com' },
            backupBaseDir: join(dir, 'backups'),
            settingsPath: badEnvPath,
            runnerEnv: {},
        })).rejects.toThrow('"env" field must be an object')

        // Dangling symlink
        const danglingLink = join(dir, 'dangling.json')
        symlinkSync(join(dir, 'does-not-exist.json'), danglingLink)
        await expect(applyClaudeModelConfig({
            config: { baseUrl: 'https://llm.example.com' },
            backupBaseDir: join(dir, 'backups'),
            settingsPath: danglingLink,
            runnerEnv: {},
        })).rejects.toThrow('dangling symlink')

        // Regular symlink -> writes through to target regular file
        const realTarget = join(dir, 'real-settings.json')
        const linkPath = join(dir, 'link-settings.json')
        writeFileSync(realTarget, JSON.stringify({ env: {} }, null, 2))
        symlinkSync(realTarget, linkPath)
        const symlinkOutcome = await applyClaudeModelConfig({
            config: { baseUrl: 'https://symlink.example.com' },
            backupBaseDir: join(dir, 'backups'),
            settingsPath: linkPath,
            runnerEnv: {},
            onCacheInvalidate: () => {},
        })
        expect(symlinkOutcome.result.state).toBe('synced')
        expect(JSON.parse(readFileSync(realTarget, 'utf8')).env.ANTHROPIC_BASE_URL).toBe('https://symlink.example.com')

        // TOCTOU race -> aborts without overwriting concurrent writer
        const toctouPath = join(dir, 'toctou.json')
        writeFileSync(toctouPath, JSON.stringify({ env: { ANTHROPIC_BASE_URL: 'https://v1.example.com' } }))
        await expect(applyClaudeModelConfig({
            config: { baseUrl: 'https://v2.example.com' },
            backupBaseDir: join(dir, 'backups'),
            settingsPath: toctouPath,
            runnerEnv: {},
            beforeToctouCheckForTests: () => {
                writeFileSync(toctouPath, JSON.stringify({ env: { ANTHROPIC_BASE_URL: 'https://concurrent.example.com' } }))
            },
        })).rejects.toThrow('TOCTOU')
        expect(JSON.parse(readFileSync(toctouPath, 'utf8')).env.ANTHROPIC_BASE_URL).toBe('https://concurrent.example.com')
    })

    it('restores original file when post-write verification fails and caps backups at 5', async () => {
        const dir = createTempDir()
        const filePath = join(dir, 'target.json')
        const backupDir = join(dir, 'backups')
        writeFileSync(filePath, '{"keep":true}\n')

        await expect(atomicUpdateFile({
            filePath,
            backupDir,
            transform: () => ({
                nextText: '{"corrupted":true}\n',
                changed: true,
                verify: () => { throw new Error('verify boom') },
                meta: null,
            }),
        })).rejects.toThrow('verify boom')
        expect(readFileSync(filePath, 'utf8')).toBe('{"keep":true}\n')

        // 7 writes -> at most 5 backups retained
        for (let i = 0; i < 7; i++) {
            await atomicUpdateFile({
                filePath,
                backupDir,
                maxBackups: 5,
                transform: () => ({
                    nextText: JSON.stringify({ n: i }) + '\n',
                    changed: true,
                    verify: () => {},
                    meta: null,
                }),
            })
        }
        const baks = readdirSync(backupDir).filter((name) => name.endsWith('.bak'))
        expect(baks.length).toBeLessThanOrEqual(5)
    })
})
