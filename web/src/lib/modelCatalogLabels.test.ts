import { describe, expect, it } from 'vitest'
import { ApiError } from '@/api/client'
import { zhCN } from '@/lib/locales'
import { formatChipUnavailableReason, formatModelUnavailableReason, modelSwitchRefusalMessage } from './modelCatalogLabels'

const t = (key: string) => key

describe('model catalog reason codes in words', () => {
    it('says a refused key, a machine that cannot connect, and otherwise a model the machine cannot use', () => {
        expect(formatModelUnavailableReason(t, 'http-401')).toBe('modelCatalog.reason.badKey')
        expect(formatModelUnavailableReason(t, 'http-403')).toBe('modelCatalog.reason.badKey')
        expect(formatModelUnavailableReason(t, 'network')).toBe('modelCatalog.reason.unreachable')
        expect(formatModelUnavailableReason(t, 'timeout')).toBe('modelCatalog.reason.unreachable')
        expect(formatModelUnavailableReason(t, 'bad-response')).toBe('modelCatalog.reason.unavailable')
        expect(formatModelUnavailableReason(t, undefined)).toBe('modelCatalog.reason.unavailable')
    })

    it('says so in its own words when the machine holding the gateway\'s key is away', () => {
        // Not "this machine can't connect": the gateway is out of reach because nobody who holds its key is online.
        expect(formatModelUnavailableReason(t, 'machine-offline')).toBe('modelCatalog.reason.machineOffline')
        expect(formatChipUnavailableReason(t, 'machine-offline')).toBe('modelCatalog.chip.machineOffline')
        // Connected, but its hapi is too old to make the call: said so.
        expect(formatModelUnavailableReason(t, 'machine-old-runner')).toBe('modelCatalog.reason.machineOldRunner')
        expect(formatChipUnavailableReason(t, 'machine-old-runner')).toBe('modelCatalog.chip.machineOldRunner')
    })

    it('says so when the session was resumed from a terminal, which cannot call through the hub', () => {
        // Its own reason, not "started before the model list existed": the list is there, this session's process just has no plan.
        expect(formatModelUnavailableReason(t, 'session-started-locally')).toBe('modelCatalog.reason.startedLocally')
        expect(formatModelUnavailableReason(t, 'session-started-locally')).not.toBe('modelCatalog.reason.startedBeforeCatalog')
    })

    it('says so when the gateway did not list a ticked model the last time it was read', () => {
        // Not "this machine can't use it": the model is the owner's own tick, the gateway just stopped listing it.
        expect(formatModelUnavailableReason(t, 'model-missing')).toBe('modelCatalog.reason.modelMissing')
    })

    it('has shorter words for the chips, and names a missing key', () => {
        expect(formatChipUnavailableReason(t, 'http-401')).toBe('modelCatalog.chip.badKey')
        expect(formatChipUnavailableReason(t, 'timeout')).toBe('modelCatalog.chip.unreachable')
        expect(formatChipUnavailableReason(t, 'no-key')).toBe('modelCatalog.chip.noKey')
        expect(formatChipUnavailableReason(t, 'http-404')).toBe('modelCatalog.chip.unavailable')
    })

    it('puts the offline machine into the words the owner asked for, in Chinese', () => {
        const chinese: Record<string, string> = zhCN
        const words = (key: string) => {
            const template = chinese[key]
            if (template === undefined) throw new Error(`missing key ${key}`)
            return template
        }
        expect(formatModelUnavailableReason(words, 'machine-offline')).toBe('那台机器不在线')
        expect(formatChipUnavailableReason(words, 'machine-offline')).toBe('机器不在线')
        expect(formatModelUnavailableReason(words, 'machine-old-runner')).toBe('那台机器的 hapi 要升级')
        expect(formatChipUnavailableReason(words, 'machine-old-runner')).toBe('hapi 要升级')
        expect(formatModelUnavailableReason(words, 'http-401')).toBe('钥匙不对')
    })
})

describe('modelSwitchRefusalMessage', () => {
    const refusal = (reasonCode: string) => new ApiError('HTTP 409', 409, 'model_unavailable', JSON.stringify({
        error: 'Model x is not available on this machine',
        code: 'model_unavailable',
        reasonCode,
    }))

    it('says a refused model switch in the page\'s words, by the hub\'s reason', () => {
        expect(modelSwitchRefusalMessage(t, refusal('http-401'))).toBe('modelCatalog.reason.badKey')
        expect(modelSwitchRefusalMessage(t, refusal('network'))).toBe('modelCatalog.reason.unreachable')
        expect(modelSwitchRefusalMessage(t, refusal('machine-offline'))).toBe('modelCatalog.reason.machineOffline')
        expect(modelSwitchRefusalMessage(t, refusal('anything-else'))).toBe('modelCatalog.reason.unavailable')
        expect(modelSwitchRefusalMessage(t, refusal('session-started-before-catalog'))).toBe('modelCatalog.reason.startedBeforeCatalog')
    })

    it('leaves every other error to the caller', () => {
        expect(modelSwitchRefusalMessage(t, new ApiError('HTTP 500', 500, 'internal', '{"error":"boom"}'))).toBeNull()
        // Not a hub answer at all: a line that failed, or a page that stopped waiting.
        expect(modelSwitchRefusalMessage(t, new TypeError('Failed to fetch'))).toBeNull()
        expect(modelSwitchRefusalMessage(t, new ApiError('HTTP 409', 409, 'model_unavailable', 'not json'))).toBe('modelCatalog.reason.unavailable')
    })
})
