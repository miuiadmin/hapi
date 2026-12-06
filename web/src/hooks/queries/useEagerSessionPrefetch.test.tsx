import { act, renderHook } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import type { PropsWithChildren } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { ApiClient } from '@/api/client'
import type { SessionSummary } from '@/types/api'
import { queryKeys } from '@/lib/query-keys'
import {
    EAGER_PREFETCH_TOP_N,
    MAX_PREFETCH_IN_FLIGHT,
    PREFETCH_FAILURE_BACKOFF_MS,
    SLOW_MAX_PREFETCH_IN_FLIGHT,
    prefetchBackoffMs,
    useEagerSessionPrefetch
} from './useEagerSessionPrefetch'
import { recordNetworkRttSample, resetNetworkProfileForTests } from '@/lib/networkProfile'

function row(id: string, active = false): SessionSummary {
    return { id, active } as unknown as SessionSummary
}

function deferred<T>() {
    let resolve!: (value: T) => void
    let reject!: (error: unknown) => void
    const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej })
    return { promise, resolve, reject }
}

const detail = { session: { id: 'x' } }

let queryClient: QueryClient
let getSession: ReturnType<typeof vi.fn>
const api = { getSession: vi.fn() } as unknown as ApiClient

async function flush(ms = 0): Promise<void> {
    await act(async () => { await vi.advanceTimersByTimeAsync(ms) })
}

function setup(sessions: SessionSummary[], options: { eager?: boolean; baseline?: boolean; sseConnected?: boolean } = {}) {
    const wrapper = ({ children }: PropsWithChildren) => (
        <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    )
    return renderHook(
        ({ list, eager, baseline, sseConnected }: { list: SessionSummary[]; eager: boolean; baseline: boolean; sseConnected: boolean }) =>
            useEagerSessionPrefetch(api, list, eager, baseline, sseConnected),
        {
            wrapper,
            initialProps: {
                list: sessions,
                eager: options.eager ?? true,
                baseline: options.baseline ?? false,
                sseConnected: options.sseConnected ?? false
            }
        }
    )
}

beforeEach(() => {
    vi.useFakeTimers()
    resetNetworkProfileForTests()
    queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    getSession = vi.fn().mockResolvedValue(detail)
    Object.defineProperty(api, 'getSession', { value: getSession, configurable: true, writable: true })
})

afterEach(() => {
    resetNetworkProfileForTests()
    vi.restoreAllMocks()
    vi.useRealTimers()
})

describe('prefetchBackoffMs', () => {
    it('steps down the back-off list per consecutive failure and stays at the cap', () => {
        expect(PREFETCH_FAILURE_BACKOFF_MS).toEqual([2_000, 5_000, 15_000, 30_000])
        expect([0, 1, 2, 3, 4, 9].map(prefetchBackoffMs)).toEqual([2_000, 2_000, 5_000, 15_000, 30_000, 30_000])
    })
})

describe('useEagerSessionPrefetch', () => {
    it('prefetches active sessions and the top rows, and leaves a warm cache alone', async () => {
        const list = [row('top-1'), row('top-2'), row('busy-1', true), row('top-3'), row('other-1'), row('busy-2', true), row('other-2')]
        const { rerender } = setup(list)
        await flush(EAGER_PREFETCH_TOP_N * 1000)

        const prefetched = getSession.mock.calls.map(([id]) => id).sort()
        // The first five rows (top-1, top-2, busy-1, top-3, other-1) plus the
        // active ones outside them (busy-2); other-2 is neither.
        expect(prefetched).toEqual(['busy-1', 'busy-2', 'other-1', 'top-1', 'top-2', 'top-3'])
        expect(queryClient.getQueryData(queryKeys.session('top-1'))).toEqual(detail)

        // The list refreshes (new array identity): fresh entries are not re-fetched.
        getSession.mockClear()
        rerender({ list: [...list], eager: true, baseline: false, sseConnected: false })
        await flush(1000)
        expect(getSession).not.toHaveBeenCalled()
    })

    it('skips re-fetching cached active sessions while SSE is healthy', async () => {
        queryClient.setQueryData(queryKeys.session('busy-cached'), detail)
        // Mark cache entry stale (>30s old) to prove SSE health skips the 30s re-fetch.
        const list = [row('busy-cached', true), row('busy-uncached', true)]
        setup(list, { eager: true, sseConnected: true })
        await flush(1000)

        expect(getSession.mock.calls.map(([id]) => id)).toEqual(['busy-uncached'])
    })

    it('is a no-op unless eager or baseline mode is on; baseline covers every row', async () => {
        const off = setup([row('a', true)], { eager: false })
        await flush(1000)
        expect(getSession).not.toHaveBeenCalled()
        off.unmount()

        setup([row('a'), row('b'), row('c')], { eager: false, baseline: true })
        await flush(3000)
        expect(getSession.mock.calls.map(([id]) => id).sort()).toEqual(['a', 'b', 'c'])
    })

    it(`never keeps more than ${MAX_PREFETCH_IN_FLIGHT} prefetches on the wire, however slow the link`, async () => {
        const pending: Array<ReturnType<typeof deferred<typeof detail>>> = []
        getSession.mockImplementation(() => { const d = deferred<typeof detail>(); pending.push(d); return d.promise })
        setup([row('s1', true), row('s2', true), row('s3', true), row('s4', true), row('s5', true), row('s6', true)])

        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(1)
        await flush(200)
        expect(getSession).toHaveBeenCalledTimes(2)
        // A stuck link: ten seconds later nothing else has been queued behind the two.
        await flush(10_000)
        expect(getSession).toHaveBeenCalledTimes(MAX_PREFETCH_IN_FLIGHT)

        // The first one completes: exactly one more follows, 200ms later.
        await act(async () => { pending[0].resolve(detail) })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(MAX_PREFETCH_IN_FLIGHT)
        await flush(200)
        expect(getSession).toHaveBeenCalledTimes(MAX_PREFETCH_IN_FLIGHT + 1)
    })

    it('aborts hung prefetches on watchdog timeout and enters backoff instead of tight-looping', async () => {
        const signals: AbortSignal[] = []
        getSession.mockImplementation((_id: string, opts?: { signal?: AbortSignal }) => {
            if (opts?.signal) signals.push(opts.signal)
            return new Promise((_resolve, reject) => {
                opts?.signal?.addEventListener('abort', () => reject(opts.signal?.reason), { once: true })
            })
        })
        const { rerender } = setup([row('s1', true), row('s2', true), row('s3', true)])
        await flush(200)
        expect(getSession).toHaveBeenCalledTimes(2)
        expect(signals).toHaveLength(2)
        expect(signals.every((s) => !s.aborted)).toBe(true)

        // Watchdog expires at 20s: both hung requests are genuinely aborted and backoff prevents immediate s3.
        await flush(20_000)
        expect(signals.every((s) => s.aborted)).toBe(true)
        expect(getSession.mock.calls.map(([id]) => id)).toEqual(['s1', 's2'])

        // Inside the 2nd-failure 5s backoff window, list refresh does not fire s3.
        rerender({ list: [row('s3', true)], eager: true, baseline: false, sseConnected: false })
        await flush(1_000)
        expect(getSession).toHaveBeenCalledTimes(2)

        // Once backoff clears, prefetch resumes cleanly.
        await flush(4_500)
        rerender({ list: [row('s3', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession.mock.calls.map(([id]) => id)).toEqual(['s1', 's2', 's3'])
    })

    it('backs off after a failure instead of stacking requests on a dead connection', async () => {
        getSession.mockRejectedValue(new TypeError('Failed to fetch'))
        const { rerender } = setup([row('s1', true), row('s2', true), row('s3', true)])

        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(1)
        // The 200ms slot of the stagger arrives inside the back-off window: skipped.
        await flush(200)
        expect(getSession).toHaveBeenCalledTimes(1)

        // The list keeps refreshing (SSE replay, polling); none of it restarts prefetching.
        rerender({ list: [row('s0', true), row('s1', true), row('s2', true)], eager: true, baseline: false, sseConnected: false })
        await flush(1000)
        rerender({ list: [row('s1', true), row('s2', true)], eager: true, baseline: false, sseConnected: false })
        await flush(500)
        expect(getSession).toHaveBeenCalledTimes(1)

        // Back-off over (2s for the first failure): the next refresh tries again…
        await flush(600)
        rerender({ list: [row('s9', true), row('s1', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(2)
        // …and a second consecutive failure waits longer (5s) this time.
        rerender({ list: [row('s8', true)], eager: true, baseline: false, sseConnected: false })
        await flush(3000)
        rerender({ list: [row('s7', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(2)
        await flush(2100)
        rerender({ list: [row('s6', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(3)
    })

    it('starts the back-off over after a success', async () => {
        getSession.mockRejectedValueOnce(new TypeError('Failed to fetch'))
        const { rerender } = setup([row('s1', true)])
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(1)

        await flush(2100)
        getSession.mockResolvedValueOnce(detail)
        rerender({ list: [row('s2', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(2)

        // Next failure is a "first" failure again: 2s, not the third step (15s).
        getSession.mockRejectedValueOnce(new TypeError('Failed to fetch'))
        await flush(2100)
        rerender({ list: [row('s3', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(3)
        await flush(7000)
        rerender({ list: [row('s4', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(getSession).toHaveBeenCalledTimes(4)
    })

    it('prefetches nothing while the browser is offline', async () => {
        const onLine = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false)
        const { rerender } = setup([row('s1', true)])
        await flush(1000)
        expect(getSession).not.toHaveBeenCalled()

        onLine.mockReturnValue(true)
        rerender({ list: [row('s1', true), row('s2', true)], eager: true, baseline: false, sseConnected: false })
        await flush(1000)
        expect(getSession.mock.calls.map(([id]) => id).sort()).toEqual(['s1', 's2'])
    })

    it('does not abort in-flight GETs on SSE list re-renders or targetKey changes; aborts only on unmount', async () => {
        const signals = new Map<string, AbortSignal>()
        const pending = new Map<string, ReturnType<typeof deferred<typeof detail>>>()
        getSession.mockImplementation((id: string, opts?: { signal?: AbortSignal }) => {
            if (opts?.signal) signals.set(id, opts.signal)
            const d = deferred<typeof detail>()
            pending.set(id, d)
            opts?.signal?.addEventListener('abort', () => d.reject(opts.signal?.reason), { once: true })
            return d.promise
        })

        const { rerender, unmount } = setup([row('s1', true), row('s2', true), row('s3', true)])
        await flush(200)
        expect(getSession.mock.calls.map(([id]) => id)).toEqual(['s1', 's2'])
        expect(signals.get('s1')?.aborted).toBe(false)
        expect(signals.get('s2')?.aborted).toBe(false)

        // SSE re-render with reordered / fresh array reference (same targetKey): no abort, no duplicate request.
        rerender({ list: [row('s3', true), row('s2', true), row('s1', true)], eager: true, baseline: false, sseConnected: false })
        await flush(500)
        expect(signals.get('s1')?.aborted).toBe(false)
        expect(signals.get('s2')?.aborted).toBe(false)
        expect(getSession).toHaveBeenCalledTimes(2)

        // Target set changes (s4 added): in-flight s1 and s2 stay alive; only pending queue is replaced.
        rerender({ list: [row('s1', true), row('s2', true), row('s4', true)], eager: true, baseline: false, sseConnected: false })
        await flush(0)
        expect(signals.get('s1')?.aborted).toBe(false)
        expect(signals.get('s2')?.aborted).toBe(false)

        // Completing s1 frees a slot and picks up s4 from the new target set.
        await act(async () => { pending.get('s1')!.resolve(detail) })
        await flush(200)
        expect(getSession.mock.calls.map(([id]) => id)).toEqual(['s1', 's2', 's4'])
        expect(signals.get('s2')?.aborted).toBe(false)
        expect(signals.get('s4')?.aborted).toBe(false)

        // True unmount aborts all remaining in-flight prefetches.
        unmount()
        expect(signals.get('s2')?.aborted).toBe(true)
        expect(signals.get('s4')?.aborted).toBe(true)
    })

    it('respects React Query staleTime and skips sessions fetched within 30s', async () => {
        queryClient.setQueryData(queryKeys.session('fresh-1'), detail)
        const { rerender } = setup([row('fresh-1', true), row('cold-1', true)])
        await flush(500)
        expect(getSession.mock.calls.map(([id]) => id)).toEqual(['cold-1'])

        // Advance past 30s staleTime and change targetKey to trigger a fresh pass.
        await flush(31_000)
        getSession.mockClear()
        rerender({ list: [row('fresh-1', true), row('cold-1', true), row('cold-2', true)], eager: true, baseline: false, sseConnected: false })
        await flush(1000)
        expect(getSession.mock.calls.map(([id]) => id).sort()).toEqual(['cold-1', 'cold-2', 'fresh-1'])
    })

    it('R3-14: drops concurrency to 1 under slow network profile and pauses prefetch under save-data', async () => {
        const originalConn = Object.getOwnPropertyDescriptor(navigator, 'connection')
        try {
            // 1. Slow profile via high sliding p75 RTT -> concurrency capped at SLOW_MAX_PREFETCH_IN_FLIGHT (1).
            recordNetworkRttSample(900)
            recordNetworkRttSample(950)
            recordNetworkRttSample(1000)

            const pending: Array<ReturnType<typeof deferred<typeof detail>>> = []
            getSession.mockImplementation(() => {
                const d = deferred<typeof detail>()
                pending.push(d)
                return d.promise
            })
            const slowHook = setup([row('slow-1', true), row('slow-2', true), row('slow-3', true)])
            await flush(1_000)
            expect(getSession).toHaveBeenCalledTimes(SLOW_MAX_PREFETCH_IN_FLIGHT)
            await act(async () => { pending[0]!.resolve(detail) })
            await flush(250)
            expect(getSession).toHaveBeenCalledTimes(2)
            slowHook.unmount()

            // 2. save-data profile -> pauses prefetch completely.
            getSession.mockClear()
            getSession.mockResolvedValue(detail)
            resetNetworkProfileForTests()
            const listeners = new Set<() => void>()
            const conn = {
                effectiveType: '4g',
                saveData: true,
                addEventListener: (_t: string, cb: () => void) => listeners.add(cb),
                removeEventListener: (_t: string, cb: () => void) => listeners.delete(cb)
            }
            Object.defineProperty(navigator, 'connection', { value: conn, configurable: true, writable: true })

            const saveDataHook = setup([row('sd-1', true), row('sd-2', true)])
            await flush(1_000)
            expect(getSession).not.toHaveBeenCalled()

            // Disabling save-data resumes prefetch.
            act(() => {
                conn.saveData = false
                for (const cb of [...listeners]) cb()
            })
            await flush(1_000)
            expect(getSession.mock.calls.map(([id]) => id).sort()).toEqual(['sd-1', 'sd-2'])
            saveDataHook.unmount()
        } finally {
            if (originalConn) {
                Object.defineProperty(navigator, 'connection', originalConn)
            } else {
                Reflect.deleteProperty(navigator as unknown as Record<string, unknown>, 'connection')
            }
        }
    })
})
