import { QueryClient, QueryObserver } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'
import { queryKeys } from './query-keys'
import { APP_SSE_STALE_ONLY_PREFIXES, getAppSseResyncQueryKeys } from './sseResync'

/** Mirrors tanstack-query's default prefix match, without standing up a client. */
function matchesPrefix(key: readonly unknown[], prefix: readonly unknown[]): boolean {
    return prefix.every((part, index) => key[index] === part)
}

describe('getAppSseResyncQueryKeys', () => {
    it('scopes session detail and task refreshes to the currently open session after a non-resumed reconnect', () => {
        const keys = getAppSseResyncQueryKeys({ resumed: false }, false, 'session-1')
        expect(keys).toEqual([
            queryKeys.session('session-1'),
            queryKeys.sessions,
            queryKeys.sessionTasks('session-1'),
            queryKeys.scratchlistSessionIds
        ])
        expect(keys.some((prefix) => matchesPrefix(queryKeys.session('session-1'), prefix))).toBe(true)
        expect(keys.some((prefix) => matchesPrefix(queryKeys.session('session-2'), prefix))).toBe(false)
        expect(keys.some((prefix) => matchesPrefix(queryKeys.sessionTasks('session-1'), prefix))).toBe(true)
        expect(keys.some((prefix) => matchesPrefix(queryKeys.sessionTaskHistory('session-1'), prefix))).toBe(true)
        expect(keys.some((prefix) => matchesPrefix(queryKeys.sessionTasks('session-2'), prefix))).toBe(false)
        expect(keys.some((prefix) => matchesPrefix(queryKeys.sessionTaskHistory('session-2'), prefix))).toBe(false)
        // The message window is recovered separately, not by this resync.
        expect(keys.some((prefix) => matchesPrefix(queryKeys.messages('session-1'), prefix))).toBe(false)
    })

    it('omits per-session detail and task keys when no session is open', () => {
        expect(getAppSseResyncQueryKeys({ resumed: false }, false, null)).toEqual([
            queryKeys.sessions,
            queryKeys.scratchlistSessionIds
        ])
        expect(getAppSseResyncQueryKeys({ resumed: false }, false)).toEqual([
            queryKeys.sessions,
            queryKeys.scratchlistSessionIds
        ])
    })

    it('does not force a full resync when a reconnect was replayed', () => {
        expect(getAppSseResyncQueryKeys({ resumed: true }, false, 'session-1')).toEqual([])
        expect(getAppSseResyncQueryKeys({ resumed: true }, false, null)).toEqual([])
    })

    it('still resyncs on the first connection', () => {
        expect(getAppSseResyncQueryKeys({ resumed: true }, true, 'session-1')).toContainEqual(queryKeys.session('session-1'))
        expect(getAppSseResyncQueryKeys({ resumed: true }, true, null)).toContainEqual(queryKeys.scratchlistSessionIds)
    })

    it('refetches only the open session while marking other cached sessions stale without fetching them', async () => {
        const client = new QueryClient({
            defaultOptions: { queries: { staleTime: 30_000, retry: false } }
        })
        const fetchSession1 = vi.fn(async () => ({ id: 'session-1' }))
        const fetchSession2 = vi.fn(async () => ({ id: 'session-2' }))
        const fetchTasks1 = vi.fn(async () => ({ tasks: [] }))
        const fetchTasks2 = vi.fn(async () => ({ tasks: [] }))

        const watchers = [
            new QueryObserver(client, { queryKey: queryKeys.session('session-1'), queryFn: fetchSession1 }),
            new QueryObserver(client, { queryKey: queryKeys.session('session-2'), queryFn: fetchSession2 }),
            new QueryObserver(client, { queryKey: queryKeys.sessionTasks('session-1'), queryFn: fetchTasks1 }),
            new QueryObserver(client, { queryKey: queryKeys.sessionTasks('session-2'), queryFn: fetchTasks2 })
        ].map((observer) => observer.subscribe(() => {}))
        await vi.waitFor(() => {
            expect(client.getQueryState(queryKeys.session('session-1'))?.status).toBe('success')
            expect(client.getQueryState(queryKeys.session('session-2'))?.status).toBe('success')
            expect(client.getQueryState(queryKeys.sessionTasks('session-1'))?.status).toBe('success')
            expect(client.getQueryState(queryKeys.sessionTasks('session-2'))?.status).toBe('success')
        })
        fetchSession1.mockClear()
        fetchSession2.mockClear()
        fetchTasks1.mockClear()
        fetchTasks2.mockClear()

        for (const queryKey of APP_SSE_STALE_ONLY_PREFIXES) {
            await client.invalidateQueries({ queryKey, refetchType: 'none' })
        }
        const keys = getAppSseResyncQueryKeys({ resumed: false }, false, 'session-1')
        await Promise.all(keys.map((queryKey) => client.invalidateQueries({ queryKey })))

        expect(fetchSession1).toHaveBeenCalledTimes(1)
        expect(fetchTasks1).toHaveBeenCalledTimes(1)
        expect(fetchSession2).toHaveBeenCalledTimes(0)
        expect(fetchTasks2).toHaveBeenCalledTimes(0)
        // Cached session-2 detail and tasks are still marked stale so visiting session-2 later refreshes them.
        expect(client.getQueryState(queryKeys.session('session-2'))?.isInvalidated).toBe(true)
        expect(client.getQueryState(queryKeys.sessionTasks('session-2'))?.isInvalidated).toBe(true)

        for (const unsubscribe of watchers) unsubscribe()
        client.clear()
    })
})
