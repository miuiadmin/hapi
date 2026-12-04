import { afterEach, describe, expect, it } from 'bun:test'
import { mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { CollectModelSetupResponse, ModelCatalog } from '@hapi/protocol/modelCatalog'
import { __resetSettingsReadCacheForTests, getSettingsFile } from './settings'
import {
    claudeModelsInUse,
    disableModelCatalog,
    mergeCollectedSetup,
    mergeProbedModels,
    readModelCatalog,
    readModelCatalogDisabled,
    updateModelCatalog,
} from './modelCatalog'

const HOME = 'https://gw.example.com'
const WORK = 'https://shadow-gw.example.com'

function claudeReport(overrides: Partial<NonNullable<CollectModelSetupResponse['claude']>> = {}): CollectModelSetupResponse['claude'] {
    return {
        status: 'managed',
        baseUrl: HOME,
        authEnvName: 'ANTHROPIC_AUTH_TOKEN',
        apiKey: 'claude-key-0001',
        seats: { ANTHROPIC_MODEL: 'glm-5.4[1m]', ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash[1m]', ANTHROPIC_DEFAULT_OPUS_MODEL: 'opus' },
        ...overrides,
    }
}

function dshReport(overrides: Partial<NonNullable<CollectModelSetupResponse['dsh']>> = {}): CollectModelSetupResponse['dsh'] {
    return {
        status: 'managed',
        baseUrl: HOME,
        apiKey: 'dsh-key-0001',
        defaultModelId: 'glm-5.3',
        models: [
            { id: 'glm-5.4', name: 'GLM-5.4' },
            { id: 'glm-5.3', name: 'GLM-5.3' },
            { id: 'glm-5.3-flash', name: 'GLM-5.3-Flash' },
            { id: 'deepseek-v4-pro', name: 'DeepSeek-V4-Pro' },
        ],
        ...overrides,
    }
}

describe('model catalog store', () => {
    const dirs: string[] = []
    afterEach(() => {
        __resetSettingsReadCacheForTests()
        while (dirs.length > 0) rmSync(dirs.pop()!, { recursive: true, force: true })
    })

    it('names the gateway models a machine\'s Claude Code runs on, without the [1m] marker and without aliases', () => {
        expect(claudeModelsInUse({ ANTHROPIC_MODEL: 'glm-5.4[1m]', ANTHROPIC_DEFAULT_HAIKU_MODEL: 'glm-5.3-flash', ANTHROPIC_DEFAULT_OPUS_MODEL: 'opus', CLAUDE_CODE_SUBAGENT_MODEL: 'glm-5.4[1m]' }))
            .toEqual(['glm-5.4', 'glm-5.3-flash'])
    })

    it('reads a machine into an empty catalog: one gateway with a key per agent, the models in use shown, the rest kept', () => {
        const catalog = mergeCollectedSetup(null, 'm-home', '家里', { claude: claudeReport(), dsh: dshReport() }, 1000)
        expect(catalog.revision).toBe(1)
        expect(catalog.sources).toHaveLength(1)
        const source = catalog.sources[0]!
        expect(source.baseUrl).toBe(HOME)
        expect(source.name).toBe('家里的网关')
        expect(source.claude?.apiKey).toBe('claude-key-0001')
        expect(source.claude?.context1m).toBe(true)
        expect(source.dsh?.apiKey).toBe('dsh-key-0001')

        const row = (model: string) => catalog.models.find((entry) => entry.model === model)
        expect(row('glm-5.4')).toMatchObject({ agents: ['claude', 'dsh'], shownInPicker: true, origin: 'machine', sourceId: source.id })
        // dsh's default model: in dsh's list only.
        expect(row('glm-5.3')).toMatchObject({ agents: ['dsh'], shownInPicker: true })
        expect(row('glm-5.3-flash')).toMatchObject({ agents: ['claude', 'dsh'], shownInPicker: true })
        // In dsh's list but not what a session runs on: kept, not shown until ticked.
        expect(row('deepseek-v4-pro')).toMatchObject({ agents: ['dsh'], shownInPicker: false })
        expect(catalog.models).toHaveLength(4)

        expect(catalog.machines['m-home']).toMatchObject({
            name: '家里',
            claude: { status: 'managed', ownSourceId: source.id },
            dsh: { status: 'managed', ownSourceId: source.id, defaultModelId: 'glm-5.3', ownModels: dshReport()?.models },
        })
        // Nothing was said about the machine's own route configuration: nothing is kept.
        expect(catalog.machines['m-home']?.dsh?.ownLlmConfig).toBeUndefined()
    })

    it('keeps what the machine told dsh about its own route, to repeat it when models are added there', () => {
        const ownLlmConfig = { baseURL: HOME, maxTokens: 256000 }
        const catalog = mergeCollectedSetup(null, 'm1', 'One', { dsh: dshReport({ ownLlmConfig }) }, 1000)
        expect(catalog.machines.m1?.dsh?.ownLlmConfig).toEqual(ownLlmConfig)
        // Only for a route the catalog can hand out.
        const legacy = mergeCollectedSetup(null, 'm2', 'Two', { dsh: dshReport({ status: 'legacy', apiKey: null, ownLlmConfig }) }, 1000)
        expect(legacy.machines.m2?.dsh?.ownLlmConfig).toBeUndefined()
        expect(legacy.machines.m2?.dsh?.ownModels).toBeUndefined()
    })

    it('matches gateways by address; a key follows the machine until the owner replaces it on the hub', () => {
        const first = mergeCollectedSetup(null, 'm1', 'One', { claude: claudeReport() }, 1000)
        const sourceId = first.sources[0]!.id
        // Another machine, same gateway, another Claude key: the catalog follows the machine.
        const second = mergeCollectedSetup(first, 'm2', 'Two', { claude: claudeReport({ apiKey: 'claude-key-0002' }) }, 2000)
        expect(second.sources).toHaveLength(1)
        expect(second.sources[0]!.claude?.apiKey).toBe('claude-key-0002')
        // Trailing slashes and spaces are the same gateway.
        const third = mergeCollectedSetup(second, 'm3', 'Three', { dsh: dshReport({ baseUrl: `${HOME}/ ` }) }, 3000)
        expect(third.sources).toHaveLength(1)
        expect(third.sources[0]!.dsh?.apiKey).toBe('dsh-key-0001')

        // Once the owner replaced the key, reading a machine again leaves it alone.
        const edited: ModelCatalog = { ...third, sources: [{ ...third.sources[0]!, claude: { ...third.sources[0]!.claude!, apiKey: 'owner-key-9999', keyEdited: true } }] }
        const fourth = mergeCollectedSetup(edited, 'm1', 'One', { claude: claudeReport({ apiKey: 'claude-key-0001' }) }, 4000)
        expect(fourth.sources[0]!.claude?.apiKey).toBe('owner-key-9999')
        expect(fourth.sources[0]!.claude?.keyEdited).toBe(true)
        expect(sourceId).toBe(fourth.sources[0]!.id)
    })

    it('gives a second gateway its own source and a name people use', () => {
        const first = mergeCollectedSetup(null, 'm-home', '家里', { claude: claudeReport() }, 1000)
        const second = mergeCollectedSetup(first, 'm-work', '公司', {
            claude: claudeReport({ baseUrl: WORK, apiKey: 'work-key-0001', authEnvName: 'ANTHROPIC_API_KEY', seats: { ANTHROPIC_MODEL: 'qwen4-max' } }),
            dsh: dshReport({ baseUrl: 'https://api.deepseek.com/anthropic', apiKey: 'deepseek-key-0001', defaultModelId: 'deepseek-v4-flash', models: [] }),
        }, 2000)
        expect(second.sources.map((source) => [source.name, source.baseUrl])).toEqual([
            ['家里的网关', HOME],
            ['公司的网关', WORK],
            ['DeepSeek', 'https://api.deepseek.com/anthropic'],
        ])
        expect(second.sources[1]!.claude?.authEnvName).toBe('ANTHROPIC_API_KEY')
        // A gateway with no [1m] anywhere keeps its model names as they are.
        expect(second.sources[1]!.claude?.context1m).toBe(false)
        expect(second.models.find((model) => model.model === 'qwen4-max')?.claudeModel).toBeUndefined()
        expect(second.models.find((model) => model.model === 'deepseek-v4-flash')).toMatchObject({ agents: ['dsh'], shownInPicker: true })
    })

    it('records what it could not read as such, without inventing a gateway', () => {
        const catalog = mergeCollectedSetup(null, 'm1', 'One', {
            claude: claudeReport({ status: 'legacy', apiKey: undefined, note: 'signed in with a Claude account' }),
            dsh: dshReport({ status: 'unconfigured', baseUrl: null, apiKey: null, defaultModelId: null, models: [] }),
        }, 1000)
        expect(catalog.sources).toEqual([])
        expect(catalog.models).toEqual([])
        expect(catalog.machines.m1).toMatchObject({
            claude: { status: 'legacy', note: 'signed in with a Claude account' },
            dsh: { status: 'unconfigured' },
        })
        expect(catalog.machines.m1?.claude?.ownSourceId).toBeUndefined()
    })

    it('folds a gateway\'s model list in without showing anything new, and lets a model gain an agent', () => {
        const base = mergeCollectedSetup(null, 'm1', 'One', { claude: claudeReport() }, 1000)
        const sourceId = base.sources[0]!.id
        const once = mergeProbedModels(base, sourceId, 'claude', ['glm-5.4', 'glm-5.4-air', 'glm-4.6'], 5000)
        expect(once.added).toBe(2)
        expect(once.catalog.models.find((model) => model.model === 'glm-4.6')).toMatchObject({ shownInPicker: false, origin: 'discovered', agents: ['claude'] })
        expect(once.catalog.models.find((model) => model.model === 'glm-5.4')).toMatchObject({ shownInPicker: true, origin: 'machine' })
        expect(once.catalog.sources[0]!.discoveredAt).toBe(5000)
        // The same list seen with dsh's key: the models dsh can reach grow.
        const twice = mergeProbedModels(once.catalog, sourceId, 'dsh', ['glm-5.4', 'glm-5.4-air'], 6000)
        expect(twice.added).toBe(0)
        expect(twice.catalog.models.find((model) => model.model === 'glm-5.4-air')?.agents).toEqual(['claude', 'dsh'])
        expect(twice.catalog.models.find((model) => model.model === 'glm-4.6')?.agents).toEqual(['claude'])
        // The input is not changed in place.
        expect(base.models).toHaveLength(2)
    })

    it('moves the revision only when the catalog changed, and removing it takes the key out of the settings file', async () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-model-catalog-'))
        dirs.push(dir)
        expect(await readModelCatalog(dir)).toBeNull()

        const first = await updateModelCatalog(dir, (current) => ({ catalog: mergeCollectedSetup(current, 'm1', 'One', { claude: claudeReport() }, 1000), result: null }), () => 1000)
        expect(first.changed).toBe(true)
        expect(first.catalog?.revision).toBe(1)

        // Reading the same machine again changes nothing.
        const again = await updateModelCatalog(dir, (current) => ({ catalog: mergeCollectedSetup(current, 'm1', 'One', { claude: claudeReport() }, 9000), result: null }), () => 9000)
        expect(again.changed).toBe(false)
        expect(again.catalog?.revision).toBe(1)

        const ticked = await updateModelCatalog(dir, (current) => {
            expect(current).not.toBeNull()
            return { catalog: { ...current!, models: current!.models.map((model) => ({ ...model, shownInPicker: false })) }, result: 'unticked' }
        }, () => 9000)
        expect(ticked.changed).toBe(true)
        expect(ticked.result).toBe('unticked')
        expect(ticked.catalog?.revision).toBe(2)
        expect(ticked.catalog?.updatedAt).toBe(9000)

        const stored = await readModelCatalog(dir)
        expect(stored?.revision).toBe(2)
        const raw = JSON.parse(readFileSync(getSettingsFile(dir), 'utf8'))
        expect(raw.modelCatalog.revision).toBe(2)
        expect(statSync(getSettingsFile(dir)).mode & 0o777).toBe(0o600)

        // A mutation that returns null leaves everything alone.
        const skipped = await updateModelCatalog(dir, () => null)
        expect(skipped.changed).toBe(false)
        expect(skipped.catalog?.revision).toBe(2)

        const removed = await updateModelCatalog(dir, () => ({ catalog: null, result: null }))
        expect(removed.changed).toBe(true)
        expect(removed.catalog).toBeNull()
        expect(JSON.parse(readFileSync(getSettingsFile(dir), 'utf8')).modelCatalog).toBeUndefined()
        expect(await readModelCatalog(dir)).toBeNull()
    })

    it('stays switched off in the settings file: automatic writes are refused, only the owner\'s read switches it back on', async () => {
        const dir = mkdtempSync(join(tmpdir(), 'hapi-model-catalog-off-'))
        dirs.push(dir)
        await updateModelCatalog(dir, (current) => ({ catalog: mergeCollectedSetup(current, 'm1', 'One', { claude: claudeReport() }, 1000), result: null }), () => 1000)
        expect(await readModelCatalog(dir)).not.toBeNull()
        expect(await readModelCatalogDisabled(dir)).toBe(false)

        // Off: the catalog is gone, and the file remembers why.
        await disableModelCatalog(dir)
        expect(await readModelCatalog(dir)).toBeNull()
        expect(await readModelCatalogDisabled(dir)).toBe(true)
        expect(Object.keys(JSON.parse(readFileSync(getSettingsFile(dir), 'utf8')))).toEqual(['modelCatalogDisabled'])
        expect(statSync(getSettingsFile(dir)).mode & 0o777).toBe(0o600)

        // While off, no automatic write brings a catalog back, and nothing is written.
        const before = readFileSync(getSettingsFile(dir), 'utf8')
        const automatic = await updateModelCatalog(dir, (current) => ({ catalog: mergeCollectedSetup(current, 'm1', 'One', { claude: claudeReport() }, 2000), result: null }), () => 2000)
        expect(automatic.catalog).toBeNull()
        expect(automatic.changed).toBe(false)
        expect(readFileSync(getSettingsFile(dir), 'utf8')).toBe(before)

        // A fresh read (as after a restart of the hub) still says off.
        __resetSettingsReadCacheForTests()
        expect(await readModelCatalogDisabled(dir)).toBe(true)

        // The owner's read from the page switches it back on: catalog there, flag gone.
        const byOwner = await updateModelCatalog(dir, (current) => ({ catalog: mergeCollectedSetup(current, 'm1', 'One', { claude: claudeReport() }, 3000), result: null, switchedOnByOwner: true }), () => 3000)
        expect(byOwner.changed).toBe(true)
        expect(byOwner.catalog?.revision).toBe(1)
        expect(await readModelCatalogDisabled(dir)).toBe(false)
        expect(Object.keys(JSON.parse(readFileSync(getSettingsFile(dir), 'utf8')))).toEqual(['modelCatalog'])

        // Switching off what is already off writes nothing and stays consistent.
        const offAgain = readFileSync(getSettingsFile(dir), 'utf8')
        await disableModelCatalog(dir)
        await disableModelCatalog(dir)
        expect(Object.keys(JSON.parse(readFileSync(getSettingsFile(dir), 'utf8')))).toEqual(['modelCatalogDisabled'])
        expect(await readModelCatalog(dir)).toBeNull()
        expect(offAgain).toContain('modelCatalog')
    })
})
