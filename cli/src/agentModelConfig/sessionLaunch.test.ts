import { afterEach, describe, expect, it } from 'vitest'
import { mkdtempSync, readFileSync, rmSync, statSync, utimesSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { parse as parseYaml } from 'yaml'
import type { SessionLaunchPlan } from '@hapi/protocol/modelCatalog'
import { withCatalogDshOverlayEnv } from './dshEnv'
import {
    HAPI_MODEL_LAUNCH_ENV,
    applyCatalogRouteKeysToEnv,
    buildCatalogDshOverlayYaml,
    catalogDshOverlayPath,
    filterClaudeLaunchEnv,
    readSessionLaunchFromEnv,
    writeCatalogDshOverlay,
} from './sessionLaunch'

describe('sessionLaunch', () => {
    const dirs: string[] = []

    function createTempDir(): string {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-session-launch-'))
        dirs.push(dir)
        return dir
    }

    afterEach(() => {
        while (dirs.length > 0) {
            rmSync(dirs.pop()!, { recursive: true, force: true })
        }
    })

    const samplePlan: SessionLaunchPlan = {
        catalogRevision: 3,
        claude: {
            sourceId: 'src_aaaaaaaa',
            env: {
                ANTHROPIC_BASE_URL: 'https://gw.example.com',
                ANTHROPIC_AUTH_TOKEN: 'sk-claude-secret',
                ANTHROPIC_MODEL: 'glm-5.4[1m]',
            },
        },
        dsh: {
            routes: [{
                route: 'hapi-bbbbbbbb',
                displayName: 'Other Gateway',
                baseUrl: 'https://other.example.com',
                apiKeyEnv: 'HAPI_DSH_KEY_bbbbbbbb',
                apiKey: 'sk-dsh-secret-never-on-disk',
                models: [{ id: 'm1', name: 'Model 1', contextWindow: 1000000 }],
            }],
        },
    }

    it('reads, validates, and deletes HAPI_MODEL_LAUNCH from the environment', () => {
        const env: NodeJS.ProcessEnv = {
            [HAPI_MODEL_LAUNCH_ENV]: JSON.stringify(samplePlan),
            OTHER: 'keep',
        }
        const plan = readSessionLaunchFromEnv(env)
        expect(plan).toEqual(samplePlan)
        expect(HAPI_MODEL_LAUNCH_ENV in env).toBe(false)
        expect(env.OTHER).toBe('keep')
    })

    it('deletes invalid or unparseable HAPI_MODEL_LAUNCH and returns null', () => {
        const badJsonEnv: NodeJS.ProcessEnv = { [HAPI_MODEL_LAUNCH_ENV]: '{bad' }
        expect(readSessionLaunchFromEnv(badJsonEnv)).toBeNull()
        expect(HAPI_MODEL_LAUNCH_ENV in badJsonEnv).toBe(false)

        const badSchemaEnv: NodeJS.ProcessEnv = { [HAPI_MODEL_LAUNCH_ENV]: JSON.stringify({ catalogRevision: 0 }) }
        expect(readSessionLaunchFromEnv(badSchemaEnv)).toBeNull()
        expect(HAPI_MODEL_LAUNCH_ENV in badSchemaEnv).toBe(false)

        const emptyEnv: NodeJS.ProcessEnv = {}
        expect(readSessionLaunchFromEnv(emptyEnv)).toBeNull()
    })

    it('filters Claude launch env to whitelisted keys only', () => {
        expect(filterClaudeLaunchEnv({
            ANTHROPIC_BASE_URL: 'https://gw.example.com',
            ANTHROPIC_AUTH_TOKEN: 'sk-tok',
            PATH: '/evil',
            LD_PRELOAD: '/evil.so',
        })).toEqual({
            ANTHROPIC_BASE_URL: 'https://gw.example.com',
            ANTHROPIC_AUTH_TOKEN: 'sk-tok',
        })
    })

    it('writes a non-secret 0600 catalog DSH overlay and skips unchanged rewrites', async () => {
        const dir = createTempDir()
        const overlayPath = catalogDshOverlayPath(dir)
        const routes = samplePlan.dsh!.routes

        const first = await writeCatalogDshOverlay(routes, { overlayPath })
        expect(first).toEqual({ path: overlayPath, changed: true })
        if (process.platform !== 'win32') {
            expect(statSync(overlayPath).mode & 0o777).toBe(0o600)
        }

        const raw = readFileSync(overlayPath, 'utf8')
        expect(raw).not.toContain('sk-dsh-secret-never-on-disk')
        const parsed = parseYaml(raw) as Array<{ id: string; config: { providers: Record<string, unknown> } }>
        expect(parsed).toEqual([{
            id: 'llm-pi-ai',
            config: {
                providers: {
                    'hapi-bbbbbbbb': {
                        displayName: 'Other Gateway',
                        api: 'anthropic-messages',
                        baseURL: 'https://other.example.com',
                        apiKeyEnv: 'HAPI_DSH_KEY_bbbbbbbb',
                        models: [{ id: 'm1', name: 'Model 1', contextWindow: 1000000 }],
                    },
                },
            },
        }])

        // Backdate mtime to prove an unchanged call does not rewrite the file.
        utimesSync(overlayPath, 1_700_000_000, 1_700_000_000)
        const mtimeBefore = statSync(overlayPath).mtimeMs
        const second = await writeCatalogDshOverlay(routes, { overlayPath })
        expect(second).toEqual({ path: overlayPath, changed: false })
        expect(statSync(overlayPath).mtimeMs).toBe(mtimeBefore)

        // Changing routes rewrites the file.
        const third = await writeCatalogDshOverlay(
            [{ ...routes[0], models: [{ id: 'm1', inputModalities: ['text', 'image', 'pdf'] }, { id: 'm2' }] }],
            { overlayPath }
        )
        expect(third).toEqual({ path: overlayPath, changed: true })
        const parsedThird = parseYaml(readFileSync(overlayPath, 'utf8')) as Array<{ id: string; config: { providers: Record<string, { models: Array<Record<string, unknown>> }> } }>
        // llm-pi-ai only accepts text/image under `input`; pdf is stripped so the block stays valid.
        expect(parsedThird[0].config.providers['hapi-bbbbbbbb'].models[0]).toEqual({ id: 'm1', input: ['text', 'image'] })
    })

    it('applies route keys to env and wires withCatalogDshOverlayEnv (machine overlay first, then the catalog one)', async () => {
        const dir = createTempDir()
        const overlayPath = catalogDshOverlayPath(dir)
        const machineOverlayPath = join(dir, 'dsh-overlay.yml')
        const routes = samplePlan.dsh!.routes
        await writeCatalogDshOverlay(routes, { overlayPath })
        writeFileSync(machineOverlayPath, '- id: llm-deepseek\n  config: {}\n', { mode: 0o600 })

        const env: NodeJS.ProcessEnv = {}
        applyCatalogRouteKeysToEnv(routes, env)
        expect(env.HAPI_DSH_KEY_bbbbbbbb).toBe('sk-dsh-secret-never-on-disk')

        // Both overlays present: the machine's own first, the catalog's after it.
        const withBoth = withCatalogDshOverlayEnv(env, overlayPath, machineOverlayPath)
        expect(JSON.parse(withBoth.HAPI_DSH_ACP_ARGS_JSON!)).toEqual([
            '--profile', 'acp',
            '--patch', machineOverlayPath,
            '--patch', overlayPath,
        ])

        // Catalog overlay only (no machine overlay given, or missing on disk).
        const catalogOnly = withCatalogDshOverlayEnv(env, overlayPath)
        expect(JSON.parse(catalogOnly.HAPI_DSH_ACP_ARGS_JSON!)).toEqual(['--profile', 'acp', '--patch', overlayPath])
        const missingMachine = withCatalogDshOverlayEnv(env, overlayPath, join(dir, 'no-machine-overlay.yml'))
        expect(JSON.parse(missingMachine.HAPI_DSH_ACP_ARGS_JSON!)).toEqual(['--profile', 'acp', '--patch', overlayPath])

        // Machine overlay only: the catalog file is gone, the machine's own values are kept.
        const machineOnly = withCatalogDshOverlayEnv(env, join(dir, 'nope.yml'), machineOverlayPath)
        expect(JSON.parse(machineOnly.HAPI_DSH_ACP_ARGS_JSON!)).toEqual(['--profile', 'acp', '--patch', machineOverlayPath])

        // Neither exists: the environment is returned untouched.
        const missingOverlay = withCatalogDshOverlayEnv(env, join(dir, 'nope.yml'))
        expect(missingOverlay).toBe(env)
    })
})

describe('catalog DSH overlay: the machine\'s own route', () => {
    const route = {
        route: 'hapi-bbbbbbbb',
        displayName: 'Company',
        baseUrl: 'https://work.example.com',
        apiKeyEnv: 'HAPI_DSH_KEY_bbbbbbbb',
        apiKey: 'sk-route-key-never-on-disk',
        models: [{ id: 'b-m1' }],
    }
    const own = {
        config: { baseURL: 'https://home.example.com', maxTokens: 256000, apiKeyEnv: 'DEEPSEEK_API_KEY', models: [{ id: 'old-only' }] },
        models: [{ id: 'old-only', name: 'Old', contextWindow: 1000000 }, { id: 'newly-ticked' }],
    }

    it('repeats the own configuration whole with the catalog\'s models in place of the list, before the extra routes', () => {
        const entries = parseYaml(buildCatalogDshOverlayYaml([route], own)) as Array<{ id: string; config: Record<string, unknown> }>
        expect(entries.map((entry) => entry.id)).toEqual(['llm-deepseek', 'llm-pi-ai'])
        expect(entries[0]?.config).toEqual({
            baseURL: 'https://home.example.com',
            maxTokens: 256000,
            apiKeyEnv: 'DEEPSEEK_API_KEY',
            models: [{ id: 'old-only', name: 'Old', contextWindow: 1000000 }, { id: 'newly-ticked' }],
        })
        // The extra routes are unchanged by it.
        expect(Object.keys((entries[1]?.config.providers as Record<string, unknown>) ?? {})).toEqual(['hapi-bbbbbbbb'])
    })

    it('without an own route the file holds the extra routes only', () => {
        const entries = parseYaml(buildCatalogDshOverlayYaml([route])) as Array<{ id: string }>
        expect(entries.map((entry) => entry.id)).toEqual(['llm-pi-ai'])
    })

    it('writes it (no key on disk) and rewrites when the hub adds a model', async () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-session-launch-own-'))
        try {
            const path = join(dir, 'catalog-dsh-overlay.yml')
            const first = await writeCatalogDshOverlay([route], { overlayPath: path, own })
            expect(first.changed).toBe(true)
            expect(statSync(path).mode & 0o777).toBe(0o600)
            expect(readFileSync(path, 'utf8')).not.toContain('sk-route-key-never-on-disk')
            expect(readFileSync(path, 'utf8')).toContain('newly-ticked')

            const again = await writeCatalogDshOverlay([route], { overlayPath: path, own })
            expect(again.changed).toBe(false)
            const grown = await writeCatalogDshOverlay([route], { overlayPath: path, own: { ...own, models: [...own.models, { id: 'later' }] } })
            expect(grown.changed).toBe(true)
            expect(readFileSync(path, 'utf8')).toContain('id: later')
        } finally {
            rmSync(dir, { recursive: true, force: true })
        }
    })
})
