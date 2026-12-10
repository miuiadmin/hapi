import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, type ApiClient, type SessionRestartRun, type SessionRestartRunResult } from '@/api/client'
import { SESSION_RESTART_POLL_MS, useSessionRestartAll } from './useSessionRestartAll'

function result(sessionId: string, status: SessionRestartRunResult['status']): SessionRestartRunResult {
    return { sessionId, machineId: 'machine-a', flavor: 'dsh', status }
}

function run(over: Partial<SessionRestartRun> = {}): SessionRestartRun {
    return {
        runId: 'restart-1',
        state: 'running',
        total: 2,
        done: 0,
        startedAt: 1,
        results: [result('session-a', 'queued'), result('session-b', 'queued')],
        ...over
    }
}

function createApi(over: Partial<ApiClient>): ApiClient {
    return {
        getCurrentSessionRestartRun: vi.fn(async () => null),
        ...over
    } as unknown as ApiClient
}

const refuse = (status: number, code: string, body: Record<string, unknown>) =>
    new ApiError(`HTTP ${status}`, status, code, JSON.stringify({ code, ...body }))

beforeEach(() => {
    vi.useFakeTimers()
})

afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
})

describe('useSessionRestartAll', () => {
    it('watches the run a second at a time until it is done, then stops', async () => {
        const getSessionRestartRun = vi.fn()
            .mockResolvedValueOnce(run({ done: 1, results: [result('session-a', 'restarted'), result('session-b', 'ending')] }))
            .mockResolvedValueOnce(run({ done: 2, state: 'done', results: [result('session-a', 'restarted'), result('session-b', 'restarted')] }))
        const api = createApi({
            runSessionRestartAll: vi.fn(async () => ({ runId: 'restart-1', status: 'queued' as const })),
            getSessionRestartRun
        })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        await act(async () => { await hook.current.start() })
        expect(hook.current.stage).toBe('running')
        // A turn under way is not taken unless the confirm asked for it.
        expect(api.runSessionRestartAll).toHaveBeenCalledWith({ includeBusy: false })
        // The first reading comes with the start, so the page is not blank between the ask and the first tick.
        await act(async () => { await Promise.resolve() })
        expect(hook.current.stage).toBe('running')
        expect(hook.current.run?.done).toBe(1)

        await act(async () => { await vi.advanceTimersByTimeAsync(SESSION_RESTART_POLL_MS) })
        expect(hook.current.stage).toBe('done')
        expect(hook.current.run?.done).toBe(2)

        // A finished run is not asked about again: the page stops as soon as it can say how the run came out.
        await act(async () => { await vi.advanceTimersByTimeAsync(SESSION_RESTART_POLL_MS * 5) })
        expect(getSessionRestartRun).toHaveBeenCalledTimes(2)
    })

    it('takes up the run a 409 points at instead of failing', async () => {
        const getSessionRestartRun = vi.fn(async () => run({ runId: 'restart-running', done: 1 }))
        const api = createApi({
            runSessionRestartAll: vi.fn(async () => {
                throw refuse(409, 'run_in_progress', { runId: 'restart-running' })
            }),
            getSessionRestartRun
        })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        await act(async () => { await hook.current.start() })

        expect(hook.current.stage).toBe('running')
        expect(hook.current.error).toBeNull()
        expect(getSessionRestartRun).toHaveBeenCalledWith('restart-running')
    })

    it('asks again for the failed sessions only', async () => {
        const getSessionRestartRun = vi.fn()
            .mockResolvedValueOnce(run({
                state: 'done',
                done: 3,
                total: 3,
                results: [
                    result('session-a', 'failed'),
                    result('session-b', 'restarted'),
                    result('session-c', 'failed')
                ]
            }))
            .mockResolvedValueOnce(run({ runId: 'restart-2', total: 2, results: [result('session-a', 'queued'), result('session-c', 'queued')] }))
        const runSessionRestartAll = vi.fn()
            .mockResolvedValueOnce({ runId: 'restart-1', status: 'queued' as const })
            .mockResolvedValueOnce({ runId: 'restart-2', status: 'queued' as const })
        const api = createApi({ runSessionRestartAll, getSessionRestartRun })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        await act(async () => { await hook.current.start() })
        await act(async () => { await vi.advanceTimersByTimeAsync(SESSION_RESTART_POLL_MS) })
        expect(hook.current.stage).toBe('done')
        expect(hook.current.failed.map((entry) => entry.sessionId)).toEqual(['session-a', 'session-c'])

        await act(async () => { await hook.current.retryFailed() })

        expect(runSessionRestartAll).toHaveBeenLastCalledWith({ includeBusy: false, sessionIds: ['session-a', 'session-c'] })
        expect(hook.current.stage).toBe('running')
        expect(hook.current.run?.runId).toBe('restart-2')
    })

    it('takes sessions with a turn under way only when the confirm asked for it', async () => {
        const runSessionRestartAll = vi.fn(async () => ({ runId: 'restart-1', status: 'queued' as const }))
        const api = createApi({ runSessionRestartAll, getSessionRestartRun: vi.fn(async () => run({ done: 1 })) })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        await act(async () => { await hook.current.start({ includeBusy: true }) })
        expect(runSessionRestartAll).toHaveBeenCalledWith({ includeBusy: true })
    })

    it('stops watching when the run is cancelled', async () => {
        const getSessionRestartRun = vi.fn(async () => run({ done: 1 }))
        const cancelSessionRestartRun = vi.fn(async () => ({ cancelling: true as const }))
        const api = createApi({
            runSessionRestartAll: vi.fn(async () => ({ runId: 'restart-1', status: 'queued' as const })),
            getSessionRestartRun,
            cancelSessionRestartRun
        })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        await act(async () => { await hook.current.start() })
        await act(async () => { await vi.advanceTimersByTimeAsync(SESSION_RESTART_POLL_MS) })
        const pollsBeforeCancel = getSessionRestartRun.mock.calls.length

        await act(async () => { await hook.current.cancel() })

        expect(cancelSessionRestartRun).toHaveBeenCalledWith('restart-1')
        expect(hook.current.stage).toBe('cancelled')
        await act(async () => { await vi.advanceTimersByTimeAsync(SESSION_RESTART_POLL_MS * 5) })
        expect(getSessionRestartRun).toHaveBeenCalledTimes(pollsBeforeCancel)
    })

    it('picks up a run another page left going when the dialog opens', async () => {
        const getCurrentSessionRestartRun = vi.fn(async () => run({ runId: 'restart-elsewhere', done: 1 }))
        const getSessionRestartRun = vi.fn(async () => run({ runId: 'restart-elsewhere', done: 1 }))
        const api = createApi({ getCurrentSessionRestartRun, getSessionRestartRun })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        act(() => { hook.current.ask() })
        expect(hook.current.stage).toBe('confirm')

        await act(async () => { await Promise.resolve() })
        expect(hook.current.stage).toBe('running')
        expect(getSessionRestartRun).toHaveBeenCalledWith('restart-elsewhere')
    })

    it('stops asking when a poll is refused as unauthorized', async () => {
        const getSessionRestartRun = vi.fn(async () => {
            throw new ApiError('HTTP 401', 401, 'unauthorized', '{}')
        })
        const api = createApi({
            runSessionRestartAll: vi.fn(async () => ({ runId: 'restart-1', status: 'queued' as const })),
            getSessionRestartRun
        })
        const { result: hook } = renderHook(() => useSessionRestartAll(api))

        await act(async () => { await hook.current.start() })
        await act(async () => { await vi.advanceTimersByTimeAsync(SESSION_RESTART_POLL_MS * 10) })

        expect(getSessionRestartRun).toHaveBeenCalledTimes(1)
        expect(hook.current.error).toBeInstanceOf(ApiError)
    })
})
