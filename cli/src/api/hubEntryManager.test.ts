import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import {
    DEFAULT_FAILOVER_AFTER,
    DEFAULT_FLAP_FAILOVER_THRESHOLD,
    DEFAULT_FLAP_MAX_LIFETIME_MS,
    DEFAULT_FLAP_WINDOW_MS,
    DEFAULT_PRIMARY_PROBE_INTERVAL_MS,
    DEFAULT_PRIMARY_PROBE_SUCCESS_THRESHOLD,
    DEFAULT_PRIMARY_PROBE_TIMEOUT_MS,
    DEFAULT_SOCKET_CONNECT_TIMEOUT_MS,
    HubEntryManager,
    buildHubEntryRotation,
    isNetworkFailoverError,
    normalizeHubEntryUrl,
    readActiveHubEntryFile,
    resolveDynamicModelRelayUrl,
    resolveFailoverThreshold,
    setSharedHubEntryManager,
    resetSharedHubEntryManagerForTests,
    writeActiveHubEntryFile,
    HUB_ENTRY_ENV_VAR,
    type HubEntryChangeReason,
} from './hubEntryManager'

describe('normalizeHubEntryUrl & buildHubEntryRotation', () => {
    it('strictly strips trailing slashes from primary and all fallback entries and deduplicates', () => {
        expect(normalizeHubEntryUrl('  https://primary.example///  ')).toBe('https://primary.example')
        expect(
            buildHubEntryRotation(
                'https://primary.example///',
                ' https://primary.example/ , https://fallback-a.example/ , , https://fallback-a.example///, https://fallback-b.example/ '
            )
        ).toEqual([
            'https://primary.example',
            'https://fallback-a.example',
            'https://fallback-b.example',
        ])
    })

    it('returns only the normalized primary when fallback env is unset or blank', () => {
        expect(buildHubEntryRotation('https://primary.example/', undefined)).toEqual(['https://primary.example'])
        expect(buildHubEntryRotation('https://primary.example/', ' , , ')).toEqual(['https://primary.example'])
    })

    it('defaults failover threshold to 3 and socket connect timeout to 8s (<25s per hop)', () => {
        expect(DEFAULT_FAILOVER_AFTER).toBe(3)
        expect(DEFAULT_SOCKET_CONNECT_TIMEOUT_MS).toBe(8_000)
        expect(DEFAULT_FAILOVER_AFTER * DEFAULT_SOCKET_CONNECT_TIMEOUT_MS).toBeLessThan(25_000)
        expect(resolveFailoverThreshold(undefined)).toBe(3)
        expect(resolveFailoverThreshold('0')).toBe(3)
        expect(resolveFailoverThreshold('-2')).toBe(3)
        expect(resolveFailoverThreshold('abc')).toBe(3)
        expect(resolveFailoverThreshold(' 4 ')).toBe(4)
    })
})

describe('HubEntryManager', () => {
    beforeEach(() => {
        vi.useFakeTimers()
    })

    afterEach(() => {
        vi.clearAllTimers()
        vi.useRealTimers()
        vi.restoreAllMocks()
    })

    it('rotates around the ring after 3 consecutive connect failures and broadcasts to listeners', () => {
        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example/',
            fallbackUrlsEnv: 'https://fallback-a.example/,https://fallback-b.example/',
            enablePrimaryProbe: false,
        })
        const events: Array<{ entry: string; reason: HubEntryChangeReason; prev: string }> = []
        const unsubscribe = manager.onChange((entry, reason, prev) => {
            events.push({ entry, reason, prev })
        })

        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')
        expect(manager.recordConnectError()).toBe(false)
        expect(manager.recordConnectError()).toBe(false)
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')

        expect(manager.recordConnectError()).toBe(true)
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(events).toEqual([
            { entry: 'https://fallback-a.example', reason: 'connect-failure', prev: 'https://primary.example' },
        ])

        for (let i = 0; i < 3; i++) manager.recordConnectError()
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-b.example')

        unsubscribe()
        for (let i = 0; i < 3; i++) manager.recordConnectError()
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')
        // Unsubscribed listener did not receive the third rotation.
        expect(events).toHaveLength(2)

        manager.dispose()
    })

    it('detects short-lived disconnect flaps inside the 5-minute sliding window even when connect resets failure streak', () => {
        let clock = 1_000_000
        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example',
            fallbackUrlsEnv: 'https://fallback-a.example',
            enablePrimaryProbe: false,
            now: () => clock,
        })
        const reasons: HubEntryChangeReason[] = []
        manager.onChange((_entry, reason) => reasons.push(reason))

        // Flap 1: connect then drop after 1s
        manager.recordConnect()
        clock += 1_000
        expect(manager.recordDisconnect('transport close')).toBe(false)
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')

        // Flap 2: connect then drop after 2s
        clock += 10_000
        manager.recordConnect()
        clock += 2_000
        expect(manager.recordDisconnect('ping timeout')).toBe(false)
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')

        // Intentional client disconnect does NOT count as a flap
        clock += 5_000
        manager.recordConnect()
        clock += 500
        expect(manager.recordDisconnect('io client disconnect')).toBe(false)

        // Flap 3 (within 5 min window): triggers rotation with reason 'flap'
        clock += 10_000
        manager.recordConnect()
        clock += 1_500
        expect(manager.recordDisconnect('transport error')).toBe(true)
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(reasons).toEqual(['flap'])

        manager.dispose()
    })

    it('does not trigger flap failover for long-lived connections or flaps outside the sliding window', () => {
        let clock = 1_000_000
        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example',
            fallbackUrlsEnv: 'https://fallback-a.example',
            enablePrimaryProbe: false,
            flapWindowMs: DEFAULT_FLAP_WINDOW_MS,
            flapMaxLifetimeMs: DEFAULT_FLAP_MAX_LIFETIME_MS,
            flapThreshold: DEFAULT_FLAP_FAILOVER_THRESHOLD,
            now: () => clock,
        })

        // Two short flaps
        for (let i = 0; i < 2; i++) {
            manager.recordConnect()
            clock += 1_000
            expect(manager.recordDisconnect('transport close')).toBe(false)
            clock += 5_000
        }

        // Advance past the 5-minute window: older flaps expire
        clock += DEFAULT_FLAP_WINDOW_MS + 10_000
        manager.recordConnect()
        clock += 1_000
        expect(manager.recordDisconnect('transport close')).toBe(false)
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')

        // Long-lived connection (> 60s) dropping never counts as a flap
        manager.recordConnect()
        clock += DEFAULT_FLAP_MAX_LIFETIME_MS + 10_000
        expect(manager.recordDisconnect('transport close')).toBe(false)
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')

        manager.dispose()
    })

    it('uses Make-Before-Break /health probing: switches back only after 2 consecutive healthy probes and never breaks fallback on failure', async () => {
        const probeUrls: string[] = []
        const responses: Array<'ok' | 'unhealthy' | 'throw' | 'hang'> = [
            'unhealthy', // probe 1: 503 -> streak 0, stay on fallback
            'ok',        // probe 2: 200 -> streak 1, stay on fallback
            'throw',     // probe 3: network error -> streak reset to 0, stay on fallback
            'ok',        // probe 4: 200 -> streak 1, stay on fallback
            'ok',        // probe 5: 200 -> streak 2 -> failback to primary!
        ]
        const fetchMock = vi.fn(async (input: string | URL, init?: RequestInit) => {
            probeUrls.push(String(input))
            const next = responses.shift() ?? 'ok'
            if (next === 'throw') throw new TypeError('connect ECONNREFUSED')
            if (next === 'hang') {
                return await new Promise<Response>((_resolve, reject) => {
                    init?.signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
                })
            }
            return new Response(JSON.stringify({ ok: next === 'ok' }), {
                status: next === 'ok' ? 200 : 503,
            })
        })

        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example/',
            fallbackUrlsEnv: 'https://fallback-a.example',
            enablePrimaryProbe: true,
            primaryProbeIntervalMs: DEFAULT_PRIMARY_PROBE_INTERVAL_MS,
            primaryProbeTimeoutMs: DEFAULT_PRIMARY_PROBE_TIMEOUT_MS,
            primaryProbeSuccessThreshold: DEFAULT_PRIMARY_PROBE_SUCCESS_THRESHOLD,
            fetchImpl: fetchMock as unknown as typeof globalThis.fetch,
        })

        const changes: Array<{ entry: string; reason: HubEntryChangeReason }> = []
        manager.onChange((entry, reason) => changes.push({ entry, reason }))

        // Fail over to fallback-a
        for (let i = 0; i < 3; i++) manager.recordConnectError()
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(manager.isPrimaryProbeArmed()).toBe(false)

        // Connected on fallback -> arm primary /health probe
        manager.recordConnect()
        expect(manager.isPrimaryProbeArmed()).toBe(true)

        // Probe 1 (unhealthy 503) at +3 min
        await vi.advanceTimersByTimeAsync(DEFAULT_PRIMARY_PROBE_INTERVAL_MS)
        expect(probeUrls).toEqual(['https://primary.example/health'])
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(manager.getPrimaryHealthyStreak()).toBe(0)

        // Probe 2 (200 OK -> 1/2): must NOT switch back yet!
        await vi.advanceTimersByTimeAsync(DEFAULT_PRIMARY_PROBE_INTERVAL_MS)
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(manager.getPrimaryHealthyStreak()).toBe(1)

        // Probe 3 (network throw -> resets streak to 0): fallback still untouched!
        await vi.advanceTimersByTimeAsync(DEFAULT_PRIMARY_PROBE_INTERVAL_MS)
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(manager.getPrimaryHealthyStreak()).toBe(0)

        // Probe 4 (200 OK -> 1/2): still on fallback
        await vi.advanceTimersByTimeAsync(DEFAULT_PRIMARY_PROBE_INTERVAL_MS)
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(manager.getPrimaryHealthyStreak()).toBe(1)

        // Probe 5 (200 OK -> 2/2): smooth failback to primary!
        await vi.advanceTimersByTimeAsync(DEFAULT_PRIMARY_PROBE_INTERVAL_MS)
        expect(manager.getActiveBaseUrl()).toBe('https://primary.example')
        expect(manager.isPrimaryProbeArmed()).toBe(false)
        expect(changes).toEqual([
            { entry: 'https://fallback-a.example', reason: 'connect-failure' },
            { entry: 'https://primary.example', reason: 'primary-recovered' },
        ])

        // No further probes after returning to primary
        await vi.advanceTimersByTimeAsync(DEFAULT_PRIMARY_PROBE_INTERVAL_MS * 3)
        expect(fetchMock).toHaveBeenCalledTimes(5)

        manager.dispose()
    })

    it('aborts hanging /health probe after 5s timeout without disrupting fallback', async () => {
        const fetchMock = vi.fn((_input: string | URL, init?: RequestInit) => {
            return new Promise<Response>((_resolve, reject) => {
                init?.signal?.addEventListener('abort', () => {
                    reject(Object.assign(new Error('Aborted'), { name: 'AbortError' }))
                })
            })
        })

        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example',
            fallbackUrlsEnv: 'https://fallback-a.example',
            primaryProbeIntervalMs: 10_000,
            primaryProbeTimeoutMs: 5_000,
            fetchImpl: fetchMock as unknown as typeof globalThis.fetch,
        })

        for (let i = 0; i < 3; i++) manager.recordConnectError()
        manager.recordConnect()

        // Trigger first probe at 10s
        await vi.advanceTimersByTimeAsync(10_000)
        expect(fetchMock).toHaveBeenCalledTimes(1)

        // Timeout at +5s aborts probe and re-arms next probe without switching
        await vi.advanceTimersByTimeAsync(5_000)
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(manager.getPrimaryHealthyStreak()).toBe(0)
        expect(manager.isPrimaryProbeArmed()).toBe(true)

        manager.dispose()
    })

    it('fails over REST calls on network errors, promotes working entry, and does not fail over on 4xx/AbortError', async () => {
        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example',
            fallbackUrlsEnv: 'https://fallback-a.example,https://fallback-b.example',
            enablePrimaryProbe: false,
        })
        const changes: Array<{ entry: string; reason: HubEntryChangeReason }> = []
        manager.onChange((entry, reason) => changes.push({ entry, reason }))

        expect(manager.getCandidateUrls()).toEqual([
            'https://primary.example',
            'https://fallback-a.example',
            'https://fallback-b.example',
        ])

        const attempted: string[] = []
        const result = await manager.executeRestWithFailover(async (baseUrl) => {
            attempted.push(baseUrl)
            if (baseUrl === 'https://primary.example') {
                throw Object.assign(new Error('connect ECONNREFUSED'), { isAxiosError: true, code: 'ECONNREFUSED' })
            }
            return { ok: true, from: baseUrl }
        })

        expect(result).toEqual({ ok: true, from: 'https://fallback-a.example' })
        expect(attempted).toEqual(['https://primary.example', 'https://fallback-a.example'])
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(changes).toEqual([{ entry: 'https://fallback-a.example', reason: 'rest-failover' }])
        expect(manager.getCandidateUrls()).toEqual([
            'https://fallback-a.example',
            'https://fallback-b.example',
            'https://primary.example',
        ])

        // 401 should NOT trigger failover to another entry
        const authAttempts: string[] = []
        await expect(
            manager.executeRestWithFailover(async (baseUrl) => {
                authAttempts.push(baseUrl)
                throw { isAxiosError: true, response: { status: 401 } }
            })
        ).rejects.toMatchObject({ response: { status: 401 } })
        expect(authAttempts).toEqual(['https://fallback-a.example'])

        // AbortError must NOT trigger failover
        expect(isNetworkFailoverError(Object.assign(new Error('aborted'), { name: 'AbortError' }))).toBe(false)
        expect(isNetworkFailoverError({ isAxiosError: true, code: 'ERR_CANCELED' })).toBe(false)
        expect(isNetworkFailoverError({ isAxiosError: true, response: { status: 502 } })).toBe(true)
        expect(isNetworkFailoverError({ isAxiosError: true, response: { status: 503 } })).toBe(false)

        manager.dispose()
    })

    it('does not put the entry back when the entry a call started on answers after the entry was moved elsewhere meanwhile', async () => {
        // The entry is moved while calls are in flight all the time: the runner's record arrives (SIGUSR2), the
        // socket gives up on an entry, a connection flaps, the primary probe brings the primary back. A call sent
        // on the old entry before that is still in flight, and it can still succeed.
        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example',
            fallbackUrlsEnv: 'https://fallback-a.example',
            enablePrimaryProbe: false,
        })
        const changes: Array<{ entry: string; reason: HubEntryChangeReason }> = []
        manager.onChange((entry, reason) => changes.push({ entry, reason }))

        let answerFromPrimary!: (value: unknown) => void
        const primaryAnswer = new Promise((resolve) => { answerFromPrimary = resolve })
        const asked: string[] = []
        const callMadeOnThePrimary = manager.executeRestWithFailover(async (baseUrl) => {
            asked.push(baseUrl)
            return await primaryAnswer
        })
        expect(asked).toEqual(['https://primary.example'])

        // The entry moves to the fallback while that call is in flight; a call made on the fallback is in flight too.
        expect(manager.selectEntry('https://fallback-a.example', 'external-sync')).toBe(true)
        let answerFromFallback!: (value: unknown) => void
        const fallbackAnswer = new Promise((resolve) => { answerFromFallback = resolve })
        const callMadeOnTheFallback = manager.executeRestWithFailover(async (baseUrl) => {
            asked.push(baseUrl)
            return await fallbackAnswer
        })
        expect(asked).toEqual(['https://primary.example', 'https://fallback-a.example'])

        // The primary answers first and the fallback after it. Both answers are returned to their callers; neither
        // is news about which entry to be on. Before, the primary's answer put the primary back and the
        // fallback's put the fallback back, and a socket rebuilt on each switch asked again, so two entries
        // answering took turns at moving the entry for good.
        answerFromPrimary({ ok: true, from: 'https://primary.example' })
        answerFromFallback({ ok: true, from: 'https://fallback-a.example' })
        expect(await callMadeOnThePrimary).toEqual({ ok: true, from: 'https://primary.example' })
        expect(await callMadeOnTheFallback).toEqual({ ok: true, from: 'https://fallback-a.example' })

        expect(manager.getActiveBaseUrl()).toBe('https://fallback-a.example')
        expect(changes).toEqual([{ entry: 'https://fallback-a.example', reason: 'external-sync' }])

        manager.dispose()
    })

    it('promotes the entry a call failed over to only while the entry the call started on is still the active one', async () => {
        const manager = new HubEntryManager({
            primaryUrl: 'https://primary.example',
            fallbackUrlsEnv: 'https://fallback-a.example,https://fallback-b.example',
            enablePrimaryProbe: false,
        })
        const changes: Array<{ entry: string; reason: HubEntryChangeReason }> = []
        manager.onChange((entry, reason) => changes.push({ entry, reason }))

        // The primary fails with a network error, so the call goes on to fallback-a, which takes its time.
        let answerFromA!: (value: unknown) => void
        const answerA = new Promise((resolve) => { answerFromA = resolve })
        const attempted: string[] = []
        const call = manager.executeRestWithFailover(async (baseUrl) => {
            attempted.push(baseUrl)
            if (baseUrl === 'https://primary.example') {
                throw Object.assign(new Error('connect ECONNREFUSED'), { isAxiosError: true, code: 'ECONNREFUSED' })
            }
            return await answerA
        })
        await vi.waitFor(() => expect(attempted).toEqual(['https://primary.example', 'https://fallback-a.example']))

        // Meanwhile the entry is moved to fallback-b (the runner's record, say). fallback-a's answer then arrives:
        // the call gets its answer, and the entry stays where that newer decision put it.
        expect(manager.selectEntry('https://fallback-b.example', 'external-sync')).toBe(true)
        answerFromA({ ok: true, from: 'https://fallback-a.example' })
        expect(await call).toEqual({ ok: true, from: 'https://fallback-a.example' })
        expect(manager.getActiveBaseUrl()).toBe('https://fallback-b.example')
        expect(changes).toEqual([{ entry: 'https://fallback-b.example', reason: 'external-sync' }])

        manager.dispose()
    })

    it('atomically persists active-hub-entry.json and syncs newer runner updates without reverting local failover on stale files', () => {
        const tmpDir = mkdtempSync(join(tmpdir(), 'hapi-hub-entry-'))
        const stateFile = join(tmpDir, 'active-hub-entry.json')
        let clock = 2_000_000

        try {
            const runnerManager = new HubEntryManager({
                primaryUrl: 'https://primary.example/',
                fallbackUrlsEnv: 'https://fallback-a.example,https://fallback-b.example',
                enablePrimaryProbe: false,
                stateFilePath: stateFile,
                persistState: true,
                now: () => clock,
            })

            runnerManager.persistCurrentEntry()
            expect(readActiveHubEntryFile(stateFile)).toEqual({
                url: 'https://primary.example',
                primaryUrl: 'https://primary.example',
                fallbackUrls: ['https://fallback-a.example', 'https://fallback-b.example'],
                updatedAt: 2_000_000,
                runnerPid: process.pid,
            })

            // Session starts while primary is active
            const sessionManager = new HubEntryManager({
                primaryUrl: 'https://primary.example',
                fallbackUrlsEnv: 'https://fallback-a.example,https://fallback-b.example',
                enablePrimaryProbe: false,
                stateFilePath: stateFile,
                watchStateFile: false,
            })
            const sessionEvents: Array<{ entry: string; reason: HubEntryChangeReason }> = []
            sessionManager.onChange((entry, reason) => sessionEvents.push({ entry, reason }))

            // Runner fails over to fallback-a at a later timestamp
            clock += 5_000
            for (let i = 0; i < 3; i++) runnerManager.recordConnectError()
            expect(runnerManager.getActiveBaseUrl()).toBe('https://fallback-a.example')

            // Session syncs and adopts fallback-a
            expect(sessionManager.syncFromStateFile()).toBe(true)
            expect(sessionManager.getActiveBaseUrl()).toBe('https://fallback-a.example')
            expect(sessionEvents).toEqual([{ entry: 'https://fallback-a.example', reason: 'external-sync' }])

            // Session locally fails over to fallback-b before runner updates the file:
            // re-reading the unchanged state file must NOT revert session back to fallback-a.
            for (let i = 0; i < 3; i++) sessionManager.recordConnectError()
            expect(sessionManager.getActiveBaseUrl()).toBe('https://fallback-b.example')
            expect(sessionManager.syncFromStateFile()).toBe(false)
            expect(sessionManager.getActiveBaseUrl()).toBe('https://fallback-b.example')

            // A state file for a DIFFERENT logical primaryUrl is ignored (security + test isolation)
            writeActiveHubEntryFile({
                url: 'https://evil.example',
                primaryUrl: 'https://other-hub.example',
                fallbackUrls: [],
                updatedAt: clock + 10_000,
                runnerPid: 999,
            }, stateFile)
            expect(sessionManager.syncFromStateFile()).toBe(false)
            expect(sessionManager.getActiveBaseUrl()).toBe('https://fallback-b.example')

            runnerManager.dispose()
            sessionManager.dispose()
        } finally {
            rmSync(tmpDir, { recursive: true, force: true })
        }
    })
})

describe('resolveDynamicModelRelayUrl', () => {
    const primary = 'https://primary.example'
    const fallback = 'https://fallback-a.example'
    const CALL = '/cli/model-call/claude/src_aaaaaaaa/v1/messages'
    let previousEntry: string | undefined

    beforeEach(() => {
        previousEntry = process.env[HUB_ENTRY_ENV_VAR]
        resetSharedHubEntryManagerForTests()
    })

    afterEach(() => {
        resetSharedHubEntryManagerForTests()
        if (previousEntry === undefined) delete process.env[HUB_ENTRY_ENV_VAR]
        else process.env[HUB_ENTRY_ENV_VAR] = previousEntry
    })

    /** This process's view of the hub: the primary and one fallback, with nothing on disk. */
    function knowTheRing(): HubEntryManager {
        const manager = new HubEntryManager({ primaryUrl: primary, fallbackUrlsEnv: fallback, enablePrimaryProbe: false, stateFilePath: null })
        setSharedHubEntryManager(manager)
        return manager
    }

    it('puts a relayed address on the entry the runner is on now, when the entry the address was built on is one of the ring\'s', () => {
        const manager = knowTheRing()
        process.env[HUB_ENTRY_ENV_VAR] = primary
        // The runner is on the primary, as the address was built.
        expect(resolveDynamicModelRelayUrl(`${primary}${CALL}`)).toBe(`${primary}${CALL}`)
        // The runner moves to the fallback: the next call goes on there, from whichever entry it was built, with the rest as it was.
        manager.selectEntry(fallback, 'external-sync')
        expect(resolveDynamicModelRelayUrl(`${primary}${CALL}?beta=true`)).toBe(`${fallback}${CALL}?beta=true`)
        expect(resolveDynamicModelRelayUrl(`${fallback}${CALL}`)).toBe(`${fallback}${CALL}`)
        // The runner is back on the primary.
        manager.selectEntry(primary, 'primary-recovered')
        expect(resolveDynamicModelRelayUrl(`${fallback}${CALL}`)).toBe(`${primary}${CALL}`)
    })

    it('leaves alone an address that is not on one of the ring\'s entries: a gateway reached directly, or an entry only the environment names', () => {
        const manager = knowTheRing()
        manager.selectEntry(fallback, 'external-sync')
        // A gateway this machine holds the key for: not the hub's address at all.
        expect(resolveDynamicModelRelayUrl('https://gw.example.com/v1/messages')).toBe('https://gw.example.com/v1/messages')
        expect(resolveDynamicModelRelayUrl('/cli/model-call/claude/src_aaaaaaaa/v1/messages')).toBe('/cli/model-call/claude/src_aaaaaaaa/v1/messages')

        // The environment names the entry the session's addresses were built on, and it is not one of this process's ring.
        // The hub entry manager does not adopt such an entry as its own; the address is not moved to another hub either.
        process.env[HUB_ENTRY_ENV_VAR] = 'https://elsewhere.example'
        expect(manager.getEntries()).not.toContain('https://elsewhere.example')
        expect(resolveDynamicModelRelayUrl('https://elsewhere.example/cli/model-call/claude/src_aaaaaaaa/v1/messages'))
            .toBe('https://elsewhere.example/cli/model-call/claude/src_aaaaaaaa/v1/messages')
    })

    it('follows a resolver given outright, and leaves the address alone when it has nothing to say', () => {
        knowTheRing()
        expect(resolveDynamicModelRelayUrl(`${primary}${CALL}`, () => fallback)).toBe(`${fallback}${CALL}`)
        expect(resolveDynamicModelRelayUrl(`${primary}${CALL}`, () => null)).toBe(`${primary}${CALL}`)
        // Only a hub relay address is ever rewritten.
        expect(resolveDynamicModelRelayUrl('https://gw.example.com/v1/messages', () => fallback)).toBe('https://gw.example.com/v1/messages')
    })
})
