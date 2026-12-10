import type { ReactNode } from 'react'
import { act, renderHook } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { ApiClient, SessionRestartResponse, SessionRestartRun } from '@/api/client'
import { ApiError } from '@/api/client'
import { useSessionRestart } from './useSessionRestart'

function wrapper() {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    return ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
    )
}

function runningRun(): SessionRestartRun {
    return {
        runId: 'restart-1',
        state: 'running',
        total: 3,
        done: 1,
        startedAt: 1,
        results: []
    }
}

function createApi(over: Partial<ApiClient>): ApiClient {
    return {
        getCurrentSessionRestartRun: vi.fn(async () => null),
        restartSession: vi.fn(async () => ({ ok: true, outcome: 'restarted' as const, ms: 1200 })),
        ...over
    } as unknown as ApiClient
}

afterEach(() => {
    vi.restoreAllMocks()
})

describe('useSessionRestart', () => {
    it('asks first, then restarts the one session and says what came of it', async () => {
        const invalidate = vi.fn()
        const api = createApi({})
        const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
        queryClient.invalidateQueries = invalidate
        const { result: hook } = renderHook(() => useSessionRestart(api, 'session-a'), {
            wrapper: ({ children }: { children: ReactNode }) => (
                <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
            )
        })

        act(() => { hook.current.ask() })
        expect(hook.current.stage).toBe('confirm')
        expect(api.restartSession).not.toHaveBeenCalled()

        await act(async () => { await hook.current.start() })

        expect(api.restartSession).toHaveBeenCalledWith('session-a', {}, expect.objectContaining({ signal: expect.anything() }))
        expect(hook.current.stage).toBe('settled')
        expect(hook.current.outcome).toMatchObject({ outcome: 'restarted' })
        // The row and the list now hold a different process: ask for them again rather than waiting for a poll.
        expect(invalidate).toHaveBeenCalledTimes(2)
    })

    it('does not race a run of restarting sessions', async () => {
        const api = createApi({ getCurrentSessionRestartRun: vi.fn(async () => runningRun()) })
        const { result: hook } = renderHook(() => useSessionRestart(api, 'session-a'), { wrapper: wrapper() })

        act(() => { hook.current.ask() })
        await act(async () => { await hook.current.start() })

        // The hub refuses a second run and would make a single restart race the run's own end→resume of this session.
        expect(api.restartSession).not.toHaveBeenCalled()
        expect(hook.current.busy).toBe(true)
        expect(hook.current.stage).toBe('confirm')
    })

    it('says a refusal under the question that asked', async () => {
        const api = createApi({
            restartSession: vi.fn(async () => {
                throw new ApiError('HTTP 429', 429, 'restart_too_soon', '{"code":"restart_too_soon"}')
            })
        })
        const { result: hook } = renderHook(() => useSessionRestart(api, 'session-a'), { wrapper: wrapper() })

        act(() => { hook.current.ask() })
        await act(async () => { await hook.current.start() })

        // The dialog stays open to say why (and to let the reader try again), rather than closing on a request that
        // did not land.
        expect(hook.current.stage).toBe('confirm')
        expect(hook.current.error).toBeInstanceOf(ApiError)
        expect(hook.current.busy).toBe(false)
    })

    it('says a session the hub left alone as an outcome, not as an error', async () => {
        const api = createApi({
            restartSession: vi.fn(async () => ({
                ok: true,
                outcome: 'skipped' as const,
                code: 'permission_needed',
                reason: 'a process of the installed build has not come up on this machine yet',
                ms: 3
            }))
        })
        const { result: hook } = renderHook(() => useSessionRestart(api, 'session-a'), { wrapper: wrapper() })

        act(() => { hook.current.ask() })
        await act(async () => { await hook.current.start() })

        expect(hook.current.stage).toBe('settled')
        expect(hook.current.error).toBeNull()
        expect(hook.current.outcome?.code).toBe('permission_needed')
    })

    it('does not touch the page when the answer lands after it is gone', async () => {
        let resolveRestart: (value: { ok: boolean; outcome: 'restarted' }) => void = () => {}
        const api = createApi({
            restartSession: vi.fn(() => new Promise<{ ok: boolean; outcome: 'restarted' }>((resolve) => {
                resolveRestart = resolve
            }))
        })
        const { result: hook, unmount } = renderHook(() => useSessionRestart(api, 'session-a'), { wrapper: wrapper() })

        act(() => { hook.current.ask() })
        let started: Promise<void> = Promise.resolve()
        act(() => { started = hook.current.start() })
        expect(hook.current.stage).toBe('starting')

        unmount()
        await act(async () => {
            resolveRestart({ ok: true, outcome: 'restarted' })
            await started
        })

        // Nothing of this is the page's any more: the dialog was closed while the ask was on its way.
        expect(hook.current.outcome).toBeNull()
    })

    it('aborts the request in flight when the dialog is closed', async () => {
        let seen: AbortSignal | undefined
        const api = createApi({
            restartSession: vi.fn((_id: string, _body: object, options?: { signal?: AbortSignal }) => {
                seen = options?.signal
                return new Promise<SessionRestartResponse>(() => {})
            })
        })
        const { result: hook } = renderHook(() => useSessionRestart(api, 'session-a'), { wrapper: wrapper() })

        act(() => { hook.current.ask() })
        act(() => { void hook.current.start() })
        // The current-run probe answers first; the restart itself is the request this is about.
        await act(async () => { await Promise.resolve() })
        expect(seen?.aborted).toBe(false)

        act(() => { hook.current.dismiss() })
        expect(seen?.aborted).toBe(true)
        expect(hook.current.stage).toBe('idle')
    })
})
