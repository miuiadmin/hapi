import { describe, expect, it } from 'bun:test'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import type { ModelCatalog } from '@hapi/protocol/modelCatalog'
import { canonicalGatewayId, keyHoldersOf, mergeCollectedSetup, readModelCatalog, type MachineReport } from './modelCatalog'
import { __resetSettingsReadCacheForTests, getSettingsFile } from './settings'

/**
 * One gateway is one gateway however its address is spelled; a gateway on a
 * machine's own loopback address is that machine's, and two machines with a
 * gateway on the same loopback address have two gateways. A catalog stored by
 * an earlier version, merged by the string of the address, is put right when
 * it is read.
 */

const claudeOn = (baseUrl: string, model = 'm'): MachineReport => ({
    claude: { status: 'managed', baseUrl, authEnvName: 'ANTHROPIC_AUTH_TOKEN', hasKey: true, seats: { ANTHROPIC_MODEL: model } },
})

describe('gateways by address', () => {
    it('one address spelled five ways is one gateway', () => {
        const spellings = ['https://gw.example.com', 'https://gw.example.com/', 'https://GW.example.com', 'https://gw.example.com:443', 'http://localhost:8787', 'http://127.0.0.1:8787/']
        let catalog: ModelCatalog | null = null
        spellings.forEach((baseUrl, index) => {
            catalog = mergeCollectedSetup(catalog, `m${index}`, `machine-${index}`, claudeOn(baseUrl), index + 1, { readWith: 3 })
        })
        const remote = catalog!.sources.filter((source) => !source.machineId)
        const local = catalog!.sources.filter((source) => source.machineId)
        // The four spellings of the remote address are one gateway; the two of the loopback address are one gateway
        // on each machine that reported them (they were two machines here).
        expect(remote.map((source) => source.baseUrl)).toEqual(['https://gw.example.com'])
        // Each keeps the address as its machine wrote it (plans name it by that); they are told apart by the normalized form.
        expect(local.map((source) => [source.baseUrl, source.machineId])).toEqual([['http://localhost:8787', 'm4'], ['http://127.0.0.1:8787', 'm5']])
        expect(remote[0]!.name).toBe('machine-0的网关')
    })

    it('a gateway on a loopback address belongs to the machine that reported it: two machines, the same address, two gateways', () => {
        let two: ModelCatalog | null = mergeCollectedSetup(null, 'home', 'Home', claudeOn('http://127.0.0.1:3000', 'home-model'), 1, { readWith: 3 })
        two = mergeCollectedSetup(two, 'work', 'Work', claudeOn('http://localhost:3000', 'work-model'), 2, { readWith: 3 })
        expect(two.sources).toHaveLength(2)
        expect(two.sources.map((source) => [source.machineId, keyHoldersOf(two!, source.id, 'claude')])).toEqual([['home', ['home']], ['work', ['work']]])
        expect(two.models.map((row) => [row.model, row.sourceId])).toEqual([['home-model', two.sources[0]!.id], ['work-model', two.sources[1]!.id]])
        // Read again, spelled the other way: still its own gateway.
        const again = mergeCollectedSetup(two, 'work', 'Work', claudeOn('http://127.0.0.1:3000/', 'work-model'), 3, { readWith: 3 })
        expect(again.sources.map((source) => source.id)).toEqual(two.sources.map((source) => source.id))
    })

    it('names the hub gives itself never collide', () => {
        let catalog: ModelCatalog | null = null
        // Three machines with one display name, each with a gateway on its own loopback address.
        ;['m1', 'm2', 'm3'].forEach((machineId, index) => {
            catalog = mergeCollectedSetup(catalog, machineId, 'Mac', claudeOn(`http://127.0.0.1:${3000 + index}`), index + 1, { readWith: 3 })
        })
        expect(catalog!.sources.map((source) => source.name)).toEqual(['Mac的网关', '127.0.0.1', '127.0.0.1 (2)'])
    })
})

describe('a catalog stored by an earlier version, read now', () => {
    const dirs: string[] = []
    /** What the service's load reads: the parse of a settings file, by the same function. */
    const read = (settings: Record<string, unknown>): ModelCatalog | null => {
        const module = require('./modelCatalog') as typeof import('./modelCatalog')
        return module.readModelCatalogFromSettings(settings as never)
    }
    it('merges the spellings of one address, keeping the ticks and the name the owner gave', () => {
        const catalog: ModelCatalog = {
            revision: 7, updatedAt: 1,
            sources: [
                { id: 'src_aaaaaaaa', name: 'My gateway', baseUrl: 'https://gw.example.com', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null },
                { id: 'src_bbbbbbbb', name: 'gw.example.com', baseUrl: 'https://GW.example.com/', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: true }, discoveredAt: null },
            ],
            models: [
                { id: 'm_00000001', sourceId: 'src_aaaaaaaa', model: 'big', agents: ['claude'], shownInPicker: true, tickChosen: true, origin: 'machine', name: 'Big' },
                { id: 'm_00000002', sourceId: 'src_bbbbbbbb', model: 'big', agents: ['claude'], shownInPicker: false, tickChosen: true, origin: 'machine' },
                { id: 'm_00000003', sourceId: 'src_bbbbbbbb', model: 'small', agents: ['claude'], shownInPicker: true, origin: 'machine' },
            ],
            machines: { 'm-old': { name: 'Old', collectedAt: 1 } },
        }
        const merged = read({ modelCatalog: catalog })!
        expect(merged.sources).toHaveLength(1)
        expect(merged.sources[0]).toMatchObject({ baseUrl: 'https://gw.example.com' })
        // The owner's name is kept; the spelling of the address is not a name.
        expect(merged.sources[0]!.name).toBe('My gateway')
        expect(merged.models.map((row) => [row.model, row.shownInPicker, row.tickChosen, row.name])).toEqual([
            ['big', true, true, 'Big'],
            ['small', true, undefined, undefined],
        ])
    })

    it('splits a loopback gateway two machines were merged into, one for each', () => {
        const catalog: ModelCatalog = {
            revision: 7, updatedAt: 1,
            sources: [{ id: 'src_aaaaaaaa', name: 'Home的网关', baseUrl: 'http://127.0.0.1:3000', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null }],
            models: [
                { id: 'm_00000001', sourceId: 'src_aaaaaaaa', model: 'home-model', agents: ['claude'], shownInPicker: true, origin: 'machine' },
                { id: 'm_00000002', sourceId: 'src_aaaaaaaa', model: 'work-model', agents: ['claude'], shownInPicker: true, origin: 'machine' },
            ],
            machines: {
                home: { name: 'Home', collectedAt: 1, claude: { status: 'managed', ownSourceId: 'src_aaaaaaaa', seats: { ANTHROPIC_MODEL: 'home-model' } } },
                work: { name: 'Work', collectedAt: 1, claude: { status: 'managed', ownSourceId: 'src_aaaaaaaa', seats: { ANTHROPIC_MODEL: 'work-model' } } },
            },
        }
        const split = read({ modelCatalog: catalog })!
        expect(split.sources).toHaveLength(2)
        expect(split.sources.map((source) => [source.machineId, source.name])).toEqual([['home', 'Home的网关'], ['work', 'Work的网关']])
        expect(keyHoldersOf(split, split.sources[0]!.id, 'claude')).toEqual(['home'])
        expect(keyHoldersOf(split, split.sources[1]!.id, 'claude')).toEqual(['work'])
        const ofHome = split.sources[0]!.id
        expect(split.models.map((row) => [row.model, row.sourceId === ofHome, row.shownInPicker]).sort()).toEqual([['home-model', true, true], ['work-model', false, true], ['work-model', true, false]])
        // Read again: the same ids — the split does not depend on when it is read.
        const again = read({ modelCatalog: split })!
        expect(again.sources.map((source) => [source.id, source.machineId])).toEqual(split.sources.map((source) => [source.id, source.machineId]))
        // No alias for the id the second machine's gateway was split off: that id is the first machine's gateway still.
        expect(split.sources.every((source) => source.formerIds === undefined)).toBe(true)
    })

    it('keeps the id each spelling was merged away under as a former id of the gateway it became part of, and names the gateway such an id stands for', () => {
        const catalog: ModelCatalog = {
            revision: 7, updatedAt: 1,
            sources: [
                { id: 'src_aaaaaaaa', name: 'My gateway', baseUrl: 'https://gw.example.com', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null },
                { id: 'src_bbbbbbbb', name: 'gw.example.com', baseUrl: 'https://GW.example.com/', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: true }, discoveredAt: null },
                { id: 'src_cccccccc', name: 'gw.example.com (2)', baseUrl: 'https://gw.example.com:443', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null },
                { id: 'src_dddddddd', name: 'Other', baseUrl: 'https://other.example.com', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null, formerIds: ['src_eeeeeeee'] },
            ],
            models: [], machines: {},
        }
        const merged = read({ modelCatalog: catalog })!
        expect(merged.sources.map((source) => source.id)).toEqual(['src_aaaaaaaa', 'src_dddddddd'])
        // The ids merged into the first gateway, in the order they went; a gateway nothing was merged into keeps what it had.
        expect(merged.sources[0]!.formerIds).toEqual(['src_bbbbbbbb', 'src_cccccccc'])
        expect(merged.sources[1]!.formerIds).toEqual(['src_eeeeeeee'])
        // What an id stands for: a former id is the gateway it became part of; anything else is itself.
        for (const former of ['src_bbbbbbbb', 'src_cccccccc']) expect(canonicalGatewayId(merged, former)).toBe('src_aaaaaaaa')
        expect(canonicalGatewayId(merged, 'src_aaaaaaaa')).toBe('src_aaaaaaaa')
        expect(canonicalGatewayId(merged, 'src_eeeeeeee')).toBe('src_dddddddd')
        expect(canonicalGatewayId(merged, 'src_dddddddd')).toBe('src_dddddddd')
        expect(canonicalGatewayId(merged, 'src_zzzzzzzz')).toBe('src_zzzzzzzz')
        // A catalog without former ids: every id is its own.
        const plain = mergeCollectedSetup(null, 'home', 'Home', claudeOn('https://home.example.com'), 1, { readWith: 3 })
        expect(canonicalGatewayId(plain, plain.sources[0]!.id)).toBe(plain.sources[0]!.id)
    })

    it("keeps the owner's untick when two spellings are merged: the other spelling having the model in use does not tick it", () => {
        const catalog: ModelCatalog = {
            revision: 3, updatedAt: 1,
            sources: [
                { id: 'src_aaaaaaaa', name: 'Home GW', baseUrl: 'https://gw.example.com', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null },
                { id: 'src_bbbbbbbb', name: 'Work GW', baseUrl: 'https://GW.example.com/', claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: false }, discoveredAt: null },
            ],
            models: [
                // The owner unticked x on the first spelling.
                { id: 'm_00000001', sourceId: 'src_aaaaaaaa', model: 'x', agents: ['claude'], shownInPicker: false, tickChosen: true, origin: 'machine' },
                // Work runs on x, filed under the other spelling.
                { id: 'm_00000002', sourceId: 'src_bbbbbbbb', model: 'x', agents: ['claude'], shownInPicker: true, origin: 'machine' },
            ],
            machines: {
                'm-home': { name: 'Home', collectedAt: 1, readWith: 3, claude: { status: 'managed', seats: { ANTHROPIC_MODEL: 'x' }, ownSourceId: 'src_aaaaaaaa' } },
                'm-work': { name: 'Work', collectedAt: 1, readWith: 3, claude: { status: 'managed', seats: { ANTHROPIC_MODEL: 'x' }, ownSourceId: 'src_bbbbbbbb' } },
            },
        }
        const merged = read({ modelCatalog: catalog })!
        const row = merged.models.find((model) => model.model === 'x')!
        expect(merged.models.filter((model) => model.model === 'x')).toHaveLength(1)
        expect(row).toMatchObject({ shownInPicker: false, tickChosen: true })
        // And a later read of a machine that runs on it does not tick it either: the tick is the owner's.
        const again = mergeCollectedSetup(merged, 'm-work', 'Work', claudeOn('https://gw.example.com', 'x'), 2, { readWith: 3 })
        expect(again.models.find((model) => model.model === 'x')).toMatchObject({ shownInPicker: false, tickChosen: true })
        // The other way round: ticked by the owner on one side, in use on the other: shown, as the owner decided.
        const ticked: ModelCatalog = { ...catalog, models: [{ ...catalog.models[0]!, shownInPicker: true }, { ...catalog.models[1]!, shownInPicker: false }] }
        expect(read({ modelCatalog: ticked })!.models.find((model) => model.model === 'x')).toMatchObject({ shownInPicker: true, tickChosen: true })
        // Neither side decided: in use on either is enough, as before.
        const undecided: ModelCatalog = { ...catalog, models: [{ ...catalog.models[0]!, tickChosen: undefined }, { ...catalog.models[1]!, shownInPicker: false }] }
        expect(read({ modelCatalog: undecided })!.models.find((model) => model.model === 'x')?.shownInPicker).toBe(false)
    })

})
