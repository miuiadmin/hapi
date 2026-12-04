import { afterEach, describe, expect, it, vi } from 'vitest'
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { parse as parseYaml } from 'yaml'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { CollectModelSetupResponseSchema } from '@hapi/protocol/modelCatalog'
import { configuration } from '@/configuration'
import { DSH_BASE_DUMP, fakeDsh } from '@/test/fakeDsh'
import { DSH_DEFAULT_BASE_URL, DshUnavailableError, type RunDsh } from './dshConfig'
import { collectModelSetup } from './collect'

/** The `llm-pi-ai` row of a dsh configuration as dsh prints it: seven routes over four protocols, written by another tool on that machine. */
const PIAI_ROW = readFileSync(new URL('./__fixtures__/dsh-pi-ai-routes.yml', import.meta.url), 'utf8')
const PIAI_PROVIDERS = (parseYaml(PIAI_ROW) as Array<{ config: { providers: Record<string, unknown> } }>)[0]!.config.providers
const PIAI_ROUTE_IDS = Object.keys(PIAI_PROVIDERS)

/** dsh's print, returned as it is (the shared fake re-serialises, which would drop YAML tags). */
const rawDsh = (stdout: string): RunDsh => async () => ({ code: 0, stdout, stderr: '' })

describe('collectModelSetup', () => {
    const dirs: string[] = []

    function createTempDir(): string {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-collect-test-'))
        dirs.push(dir)
        return dir
    }

    afterEach(() => {
        while (dirs.length > 0) {
            rmSync(dirs.pop()!, { recursive: true, force: true })
        }
    })

    it('refuses default real paths under vitest when not injected', async () => {
        await expect(collectModelSetup({ agents: ['claude'] })).rejects.toThrow(/explicit claudeSettingsPath/i)
        await expect(collectModelSetup({ agents: ['dsh'] })).rejects.toThrow(/injected runDsh/i)
        await expect(collectModelSetup({ agents: ['dsh'] }, { runDsh: fakeDsh() })).rejects.toThrow(/explicit dshHome/i)
    })

    it('collects Claude settings with settings > env precedence, seats, and listed models', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        writeFileSync(settingsPath, JSON.stringify({
            env: {
                ANTHROPIC_BASE_URL: 'https://settings-gw.example.com',
                ANTHROPIC_AUTH_TOKEN: 'sk-settings-auth-token',
                ANTHROPIC_API_KEY: 'sk-settings-api-key',
                ANTHROPIC_MODEL: 'glm-5.4[1m]',
                ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]',
            },
        }), { mode: 0o600 })

        const result = await collectModelSetup(
            { agents: ['claude'] },
            {
                claudeSettingsPath: settingsPath,
                env: {
                    ANTHROPIC_BASE_URL: 'https://env-gw.example.com',
                    ANTHROPIC_AUTH_TOKEN: 'sk-env-token',
                    ANTHROPIC_DEFAULT_OPUS_MODEL: 'glm-5.4[1m]',
                },
                listClaudeModels: async () => ({
                    success: true,
                    availableModels: [{ value: 'default', displayName: 'Default' }, { value: 'opus', displayName: 'Opus' }],
                }),
            }
        )

        expect(CollectModelSetupResponseSchema.parse(result)).toEqual(result)
        expect(result.dsh).toBeUndefined()
        expect(result.claude).toEqual({
            status: 'managed',
            baseUrl: 'https://settings-gw.example.com',
            authEnvName: 'ANTHROPIC_AUTH_TOKEN',
            apiKey: 'sk-settings-auth-token',
            seats: {
                ANTHROPIC_MODEL: 'glm-5.4[1m]',
                ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]',
                ANTHROPIC_DEFAULT_OPUS_MODEL: 'glm-5.4[1m]',
            },
            models: [
                { value: 'default', displayName: 'Default' },
                { value: 'opus', displayName: 'Opus' },
            ],
        })
    })

    it('falls back to env ANTHROPIC_API_KEY when settings.json is absent', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'missing-settings.json')

        const result = await collectModelSetup(
            { agents: ['claude'] },
            {
                claudeSettingsPath: settingsPath,
                env: {
                    ANTHROPIC_BASE_URL: 'https://env-gw.example.com',
                    ANTHROPIC_API_KEY: 'sk-env-api-key',
                },
            }
        )

        expect(result.claude).toEqual({
            status: 'managed',
            baseUrl: 'https://env-gw.example.com',
            authEnvName: 'ANTHROPIC_API_KEY',
            apiKey: 'sk-env-api-key',
            seats: {},
        })
    })

    it('reports Claude unconfigured only when nothing is set up; a set-up machine without a readable key is legacy', async () => {
        const dir = createTempDir()
        const emptyPath = join(dir, 'missing-settings.json')

        const unconfigured = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: emptyPath, env: {} }
        )
        expect(unconfigured.claude).toEqual({ status: 'unconfigured', seats: {} })

        const urlOnly = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: emptyPath, env: { ANTHROPIC_BASE_URL: 'https://gw.example.com' } }
        )
        expect(urlOnly.claude?.status).toBe('legacy')
        expect(urlOnly.claude?.note).toMatch(/base URL/i)

        const oauth = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: emptyPath, env: { CLAUDE_CODE_OAUTH_TOKEN: 'oauth-tok-fake' } }
        )
        expect(oauth.claude?.status).toBe('legacy')
        expect(oauth.claude?.note).toMatch(/OAuth/i)

        // A settings file of its own (permissions only), no key anywhere: set up, so legacy.
        const settingsOnlyPath = join(dir, 'settings-only.json')
        writeFileSync(settingsOnlyPath, JSON.stringify({ permissions: { allow: ['Bash(ls)'] } }), { mode: 0o600 })
        const settingsOnly = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: settingsOnlyPath, env: {} }
        )
        expect(settingsOnly.claude?.status).toBe('legacy')
        expect(settingsOnly.claude?.note).toMatch(/own settings/i)

        // apiKeyHelper: the key is produced by a helper the runner cannot read.
        const helperPath = join(dir, 'helper-settings.json')
        writeFileSync(helperPath, JSON.stringify({ apiKeyHelper: '/usr/local/bin/my-key-helper' }), { mode: 0o600 })
        const helper = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: helperPath, env: {} }
        )
        expect(helper.claude?.status).toBe('legacy')
        expect(helper.claude?.note).toMatch(/apiKeyHelper/i)

        // An OAuth credential file next to settings (Linux/Windows Claude Code).
        const credDir = join(dir, 'with-cred')
        mkdirSync(credDir)
        const credSettingsPath = join(credDir, 'settings.json')
        writeFileSync(credSettingsPath, '{}', { mode: 0o600 })
        writeFileSync(join(credDir, '.credentials.json'), '{}', { mode: 0o600 })
        const withCred = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: credSettingsPath, env: {} }
        )
        expect(withCred.claude?.status).toBe('legacy')
        expect(withCred.claude?.note).toMatch(/login/i)

        // CLAUDE_CONFIG_DIR/.claude.json (set-up state file) with no settings at all.
        const configDir = join(dir, 'config-dir')
        mkdirSync(configDir)
        writeFileSync(join(configDir, '.claude.json'), '{"hasCompletedOnboarding": true}', { mode: 0o600 })
        const stateOnly = await collectModelSetup(
            { agents: ['claude'] },
            { claudeSettingsPath: join(configDir, 'settings.json'), env: { CLAUDE_CONFIG_DIR: configDir } }
        )
        expect(stateOnly.claude?.status).toBe('legacy')
        expect(stateOnly.claude?.note).toMatch(/set up/i)
    })

    it('omits Claude models when listClaudeModels times out', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')

        const result = await collectModelSetup(
            { agents: ['claude'] },
            {
                claudeSettingsPath: settingsPath,
                env: { ANTHROPIC_BASE_URL: 'https://gw.example.com', ANTHROPIC_API_KEY: 'sk-fake' },
                listClaudeModels: () => new Promise(() => {}),
                claudeModelsTimeoutMs: 25,
            }
        )

        expect(result.claude?.status).toBe('managed')
        expect(result.claude?.models).toBeUndefined()
    })

    it('never leaks secret content when Claude settings.json is malformed', async () => {
        const dir = createTempDir()
        const settingsPath = join(dir, 'settings.json')
        const secret = 'sk-super-secret-corrupt-json-999'
        writeFileSync(settingsPath, `{ "env": { "ANTHROPIC_AUTH_TOKEN": "${secret}" `, { mode: 0o600 })

        let thrown: unknown
        try {
            await collectModelSetup({ agents: ['claude'] }, { claudeSettingsPath: settingsPath, env: {} })
        } catch (error) {
            thrown = error
        }
        expect(thrown).toBeInstanceOf(Error)
        expect((thrown as Error).message).toBe('Could not read Claude settings')
        expect((thrown as Error).message).not.toContain(secret)
    })

    it('collects DSH setup with one --dump-config call, envWithoutSecrets, and default base URL', async () => {
        const dir = createTempDir()
        const dshHome = join(dir, 'dsh')
        const seenEnvs: NodeJS.ProcessEnv[] = []
        const baseFake = fakeDsh()
        const runDsh: RunDsh = async (command, args, env) => {
            seenEnvs.push(env)
            return await baseFake(command, args, env)
        }

        const result = await collectModelSetup(
            { agents: ['dsh'] },
            {
                dshHome,
                runDsh,
                env: {
                    DEEPSEEK_API_KEY: 'sk-dsh-env-key',
                    HOME: dir,
                },
            }
        )

        expect(CollectModelSetupResponseSchema.parse(result)).toEqual(result)
        expect(baseFake.calls).toHaveLength(1)
        expect(seenEnvs[0]).not.toHaveProperty('DEEPSEEK_API_KEY')
        expect(result.dsh).toEqual({
            status: 'managed',
            baseUrl: DSH_DEFAULT_BASE_URL,
            apiKey: 'sk-dsh-env-key',
            defaultModelId: 'glm-5.3',
            models: [
                { id: 'glm-5.4', name: 'GLM-5.4', description: 'main', contextWindow: 1000000, maxTokens: 131072 },
                { id: 'glm-5.3', name: 'GLM-5.3', contextWindow: 1000000, maxTokens: 131072 },
            ],
            // What dsh composes for the machine's own route, for the hub to repeat when it adds models there.
            ownLlmConfig: {
                models: [
                    { id: 'glm-5.4', name: 'GLM-5.4', description: 'main', contextWindow: 1000000, maxTokens: 131072 },
                    { id: 'glm-5.3', name: 'GLM-5.3', contextWindow: 1000000, maxTokens: 131072 },
                ],
                baseURL: DSH_DEFAULT_BASE_URL,
            },
        })
    })

    it('reports the own-route configuration dsh runs on today, the older machine overlay included, and never a secret', async () => {
        const dir = createTempDir()
        const dump = [
            '# dump',
            '- id: llm-deepseek',
            '  config:',
            '    baseURL: https://gw.example.com',
            '    apiKeyEnv: DEEPSEEK_API_KEY',
            '    maxTokens: 256000',
            '    models:',
            '      - id: m1',
            '- id: acp',
            '  config:',
            '    provider: deepseek-official',
            '    model: m1',
            '',
        ].join('\n')
        const result = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: async () => ({ code: 0, stdout: dump, stderr: '' }), env: { DEEPSEEK_API_KEY: 'sk-env-key' } }
        )
        expect(result.dsh?.status).toBe('managed')
        // A field that names a key variable is a reference and stays; nothing that could hold a key is in the report.
        expect(result.dsh?.ownLlmConfig).toEqual({
            baseURL: 'https://gw.example.com',
            apiKeyEnv: 'DEEPSEEK_API_KEY',
            maxTokens: 256000,
            models: [{ id: 'm1' }],
        })
        expect(JSON.stringify(result.dsh?.ownLlmConfig)).not.toContain('sk-env-key')
    })

    it('leaves DSH alone when its own-route configuration holds something the hub could not repeat', async () => {
        const dir = createTempDir()
        const dump = [
            '- id: llm-deepseek',
            '  config:',
            '    maxTokens: !!js process.env.X',
            '    models:',
            '      - id: m1',
            '- id: acp',
            '  config:',
            '    provider: deepseek-official',
            '    model: m1',
            '',
        ].join('\n')
        const result = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: async () => ({ code: 0, stdout: dump, stderr: '' }), env: { DEEPSEEK_API_KEY: 'sk-env-key' } }
        )
        // dsh itself refuses the expression in the collect pass (it is reported as not repeatable), so the machine stays its own.
        expect(result.dsh?.status).toBe('legacy')
        expect(result.dsh?.ownLlmConfig).toBeUndefined()
        expect(result.dsh?.note).toMatch(/cannot repeat|inline/)
    })

    it('reads DSH key from 0600 .credentials.yaml and refuses world-readable .credentials.yaml', async () => {
        const dir = createTempDir()
        const credPath = join(dir, '.credentials.yaml')
        writeFileSync(credPath, 'refs:\n  DEEPSEEK_API_KEY: sk-from-cred-file\n', { mode: 0o600 })
        chmodSync(credPath, 0o600)

        const okResult = await collectModelSetup(
            { agents: ['dsh'] },
            {
                dshHome: dir,
                runDsh: fakeDsh(),
                env: { DEEPSEEK_BASE_URL: 'https://dsh-env.example.com' },
            }
        )
        expect(okResult.dsh?.status).toBe('managed')
        expect(okResult.dsh?.baseUrl).toBe('https://dsh-env.example.com')
        expect(okResult.dsh?.apiKey).toBe('sk-from-cred-file')

        // Broaden permissions -> the key is not read, but the machine's dsh is
        // set up, so it is legacy (never unconfigured, which would let the hub
        // pick a gateway for its new sessions).
        chmodSync(credPath, 0o644)
        const refusedResult = await collectModelSetup(
            { agents: ['dsh'] },
            {
                dshHome: dir,
                runDsh: fakeDsh(),
                env: { DEEPSEEK_BASE_URL: 'https://dsh-env.example.com' },
            }
        )
        expect(refusedResult.dsh?.status).toBe('legacy')
        expect(refusedResult.dsh?.apiKey).toBeNull()
        expect(refusedResult.dsh?.note).toMatch(/not owner-only/i)
        expect(refusedResult.dsh?.note).not.toContain('sk-from-cred-file')
    })

    it('reports DSH unconfigured only when the machine has nothing of its own', async () => {
        const dir = createTempDir()
        // What a stock dsh 0.2.2-rc.5 shows on a machine that configured nothing.
        const stockDump = `# == @deepseek-ai/dsh-base
- id: agent-default-model
  name: '@deepseek-ai/dsh-agent-default-model'
  config:
    provider: deepseek-official
    model: deepseek-flash
- id: llm-deepseek
  name: '@deepseek-ai/dsh-llm-deepseek-api-key'
  config:
    models:
      - id: deepseek-flash
      - id: deepseek-v4-pro
- id: acp
  name: '@deepseek-ai/dsh-acp'
  config:
    provider: deepseek-official
    model: deepseek-v4-flash
`

        const nothing = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: fakeDsh({ baseDump: stockDump }), env: {}, listDshModels: async () => ({ success: true, availableModels: [] }) }
        )
        expect(nothing.dsh).toEqual({
            status: 'unconfigured',
            baseUrl: DSH_DEFAULT_BASE_URL,
            apiKey: null,
            // `acp.model` is what a new ACP session starts with.
            defaultModelId: 'deepseek-v4-flash',
            models: [{ id: 'deepseek-flash' }, { id: 'deepseek-v4-pro' }],
        })

        // dsh's own model listing answering: the machine's dsh works on its own.
        const listing = await collectModelSetup(
            { agents: ['dsh'] },
            {
                dshHome: dir,
                runDsh: fakeDsh({ baseDump: stockDump }),
                env: {},
                listDshModels: async () => ({ success: true, availableModels: [{ modelId: '["deepseek-official","deepseek-flash"]' }] }),
            }
        )
        expect(listing.dsh?.status).toBe('legacy')
        expect(listing.dsh?.note).toMatch(/lists models/i)

        // A profile patch that configures a model plugin.
        const patchHome = join(dir, 'patched')
        mkdirSync(join(patchHome, 'profiles', 'acp'), { recursive: true })
        writeFileSync(
            join(patchHome, 'profiles', 'acp', 'cordis.patch.yml'),
            '- id: llm-deepseek\n  config:\n    models:\n      - id: glm-5.4\n',
        )
        const patched = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: patchHome, runDsh: fakeDsh({ baseDump: stockDump }), env: {} }
        )
        expect(patched.dsh?.status).toBe('legacy')
        expect(patched.dsh?.note).toMatch(/configured on this machine/i)

        // A key held in $DSH_HOME/.env, which dsh reads and the runner does not.
        const dotEnvHome = join(dir, 'dotenv')
        mkdirSync(dotEnvHome)
        writeFileSync(join(dotEnvHome, '.env'), 'DEEPSEEK_API_KEY=sk-in-dotenv\n')
        const dotEnv = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dotEnvHome, runDsh: fakeDsh({ baseDump: stockDump }), env: {} }
        )
        expect(dotEnv.dsh?.status).toBe('legacy')
        expect(dotEnv.dsh?.note).toMatch(/\.env/i)
        expect(dotEnv.dsh?.note).not.toContain('sk-in-dotenv')
    })

    it('marks DSH legacy when llm-deepseek has an inline apiKey or an account login is active', async () => {
        const dir = createTempDir()

        const inlineKeyDump = DSH_BASE_DUMP.replace(
            '    models:',
            '    apiKey: sk-inline-secret\n    models:'
        )
        const inlineKeyResult = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: fakeDsh({ baseDump: inlineKeyDump }), env: { DEEPSEEK_API_KEY: 'sk-dsh-key' } }
        )
        expect(inlineKeyResult.dsh?.status).toBe('legacy')
        expect(inlineKeyResult.dsh?.note).toMatch(/credential/i)
        expect(inlineKeyResult.dsh?.note).not.toContain('sk-inline-secret')

        const accountDump = DSH_BASE_DUMP.replaceAll('provider: deepseek-official', 'provider: deepseek-account')
        const accountResult = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: fakeDsh({ baseDump: accountDump }), env: {} }
        )
        expect(accountResult.dsh?.status).toBe('legacy')
        expect(accountResult.dsh?.note).toMatch(/account/i)
    })

    it('reports the machine\'s own dsh routes as they are, each key read by the name it gives, and the fingerprint of its setup files', async () => {
        const dir = createTempDir()
        const dshHome = join(dir, 'dsh')
        mkdirSync(dshHome, { recursive: true })
        writeFileSync(join(dshHome, '.credentials.yaml'), [
            'version: 1',
            'refs:',
            '  GW_B_API_KEY: key-b-from-the-file',
            '  LOCAL_PROXY_API_KEY: key-local-from-the-file',
            '',
        ].join('\n'), { mode: 0o600 })
        const deps = {
            dshHome,
            runDsh: fakeDsh({ baseDump: `${DSH_BASE_DUMP}\n${PIAI_ROW}` }),
            env: { DEEPSEEK_API_KEY: 'sk-fixed-route-key', GW_A_DSH_KEY: 'key-a-from-env', GW_A_DSH_KEY_SECOND: 'key-a-second-from-env' },
        }

        const result = await collectModelSetup({ agents: ['dsh'] }, deps)

        expect(CollectModelSetupResponseSchema.parse(result)).toEqual(result)
        const dsh = result.dsh!
        expect(dsh.status).toBe('routes')
        expect(dsh.note).toBeUndefined()
        expect(PIAI_ROUTE_IDS).toHaveLength(7)
        // Every route exactly as dsh prints it: this is what the hub repeats when it adds one.
        expect(dsh.piAi?.providers).toEqual(PIAI_PROVIDERS)
        // Each key by the name the route gives: the environment first, then the credentials file; null when neither has it.
        expect(dsh.piAi?.keys).toEqual({
            gateway: { apiKey: 'key-a-from-env', machineLocal: false },
            shadow: { apiKey: 'key-b-from-the-file', machineLocal: false },
            'gateway-copy': { apiKey: 'key-a-from-env', machineLocal: false },
            'vendor-c': { apiKey: null, machineLocal: false },
            'local-proxy': { apiKey: 'key-local-from-the-file', machineLocal: true },
            'gateway-copy-2': { apiKey: 'key-a-from-env', machineLocal: false },
            'gateway-copy-3': { apiKey: 'key-a-second-from-env', machineLocal: false },
        })
        // The fixed route is read as before; the hub is not told to add models to it (no `ownLlmConfig`).
        expect(dsh.baseUrl).toBe(DSH_DEFAULT_BASE_URL)
        expect(dsh.apiKey).toBe('sk-fixed-route-key')
        expect(dsh.ownLlmConfig).toBeUndefined()
        // A key is in the answer exactly once: under its route.
        const text = JSON.stringify(result)
        expect(text.split('key-b-from-the-file').length - 1).toBe(1)
        expect(text.split('key-local-from-the-file').length - 1).toBe(1)
        // Nothing an older hub does not know (its checks reject the whole answer then): the
        // fingerprint of the machine's setup files travels with the heartbeat, not with this answer.
        expect(Object.keys(result)).toEqual(['dsh'])
    })

    it('reads no key from a credentials file that is not for its owner alone; keys in the environment are still read', async () => {
        const dir = createTempDir()
        const dshHome = join(dir, 'dsh')
        mkdirSync(dshHome, { recursive: true })
        const file = join(dshHome, '.credentials.yaml')
        writeFileSync(file, 'refs:\n  GW_B_API_KEY: key-b-from-the-file\n', { mode: 0o600 })
        chmodSync(file, 0o644)

        const result = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome, runDsh: fakeDsh({ baseDump: `${DSH_BASE_DUMP}\n${PIAI_ROW}` }), env: { GW_A_DSH_KEY: 'key-a-from-env', GW_A_DSH_KEY_SECOND: 'key-a-second-from-env' } }
        )

        expect(result.dsh?.status).toBe('routes')
        expect(result.dsh?.piAi?.keys.shadow).toEqual({ apiKey: null, machineLocal: false })
        expect(result.dsh?.piAi?.keys.gateway).toEqual({ apiKey: 'key-a-from-env', machineLocal: false })
        expect(JSON.stringify(result)).not.toContain('key-b-from-the-file')
    })

    it('leaves DSH alone when the machine\'s routes cannot be repeated, and says why without the secret', async () => {
        const dir = createTempDir()
        const cases: Array<[string, string, RegExp]> = [
            ['a YAML tag', '- id: llm-pi-ai\n  config:\n    providers:\n      r:\n        baseURL: !!js process.env.X\n', /cannot be repeated/],
            ['an anchor', '- id: llm-pi-ai\n  config:\n    providers:\n      a:\n        baseURL: &u https://a.example.com\n        apiKeyEnv: A_KEY\n      b:\n        baseURL: *u\n        apiKeyEnv: B_KEY\n', /anchor or alias/],
            ['a credential written into a route', '- id: llm-pi-ai\n  config:\n    providers:\n      r:\n        apiKey: sk-inline-route-secret\n        baseURL: https://r.example.com\n', /credential/],
            ['a route that is not a mapping', '- id: llm-pi-ai\n  config:\n    providers:\n      r: https://r.example.com\n', /not a mapping/],
            ['a route under a name the hub gives its own routes', '- id: llm-pi-ai\n  config:\n    providers:\n      hapi-abcdefgh:\n        baseURL: https://r.example.com\n', /name the hub gives/],
        ]
        for (const [what, row, why] of cases) {
            const result = await collectModelSetup(
                { agents: ['dsh'] },
                { dshHome: dir, runDsh: rawDsh(`${DSH_BASE_DUMP}\n${row}`), env: { DEEPSEEK_API_KEY: 'sk-dsh-key' } }
            )
            expect(result.dsh?.status, what).toBe('legacy')
            expect(result.dsh?.note, what).toMatch(why)
            expect(result.dsh?.piAi, what).toBeUndefined()
            expect(JSON.stringify(result), what).not.toContain('sk-inline-route-secret')
        }
    })

    it('reports what dsh uses now, including the hub\'s older per-machine overlay', async () => {
        const dir = createTempDir()
        // The earlier feature's machine-wide overlay (no key in it), which every
        // dsh on this machine is started with.
        const overlayDir = join(configuration.happyHomeDir, 'agent-model-config')
        mkdirSync(overlayDir, { recursive: true })
        const overlayPath = join(overlayDir, 'dsh-overlay.yml')
        writeFileSync(overlayPath, [
            '- id: llm-deepseek',
            '  config:',
            '    baseURL: https://v3-gw.example.com',
            '    models:',
            '      - id: glm-5.4',
            '- id: acp',
            '  config:',
            '    provider: deepseek-official',
            '    model: glm-5.4',
            '',
        ].join('\n'), { mode: 0o600 })

        try {
            const fake = fakeDsh()
            const result = await collectModelSetup(
                { agents: ['dsh'] },
                { dshHome: dir, runDsh: fake, env: { DEEPSEEK_API_KEY: 'sk-dsh-key' } }
            )
            // Asked twice: the machine's own composition, then with the overlay.
            expect(fake.calls).toHaveLength(2)
            expect(fake.calls[0]).toEqual(['--profile', 'acp', '--dump-config'])
            expect(fake.calls[1]).toEqual(['--profile', 'acp', '--patch', overlayPath, '--dump-config'])
            expect(result.dsh).toMatchObject({ status: 'managed', baseUrl: 'https://v3-gw.example.com' })
            expect(result.dsh?.models.map((model) => model.id)).toEqual(['glm-5.4'])
            expect(result.dsh?.defaultModelId).toBe('glm-5.4')
            // The own-route configuration is what dsh runs on with that overlay: the last thing dsh printed.
            expect(result.dsh?.ownLlmConfig).toEqual({ baseURL: 'https://v3-gw.example.com', models: [{ id: 'glm-5.4' }] })
        } finally {
            rmSync(overlayPath, { force: true })
        }
    })

    it('marks DSH unsupported when dsh is missing or uses a custom server command', async () => {
        const dir = createTempDir()
        const missingRunDsh: RunDsh = vi.fn(async () => {
            throw new DshUnavailableError('Could not start dsh: ENOENT')
        })

        const missing = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: missingRunDsh, env: {} }
        )
        expect(missing.dsh?.status).toBe('unsupported')

        const custom = await collectModelSetup(
            { agents: ['dsh'] },
            { dshHome: dir, runDsh: fakeDsh(), env: { HAPI_DSH_ACP_COMMAND: '/opt/custom-dsh' } }
        )
        expect(custom.dsh?.status).toBe('unsupported')
    })
})
