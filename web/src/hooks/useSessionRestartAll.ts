import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError, type ApiClient, type SessionRestartRun, type SessionRestartRunResult } from '@/api/client'

/** How often the run is asked about. One request a second while a page has the dialog open, and no more. */
export const SESSION_RESTART_POLL_MS = 1000

/** How many times in a row a failed poll is tried again before the page stops asking. */
export const SESSION_RESTART_POLL_RETRIES = 3

/**
 * Where the page is: nothing open (`idle`), asking (`confirm`), the ask is on
 * its way (`starting`), a run is being watched (`running`), or it came to an
 * end (`done`, `cancelled`).
 */
export type SessionRestartStage = 'idle' | 'confirm' | 'starting' | 'running' | 'done' | 'cancelled'

/** What the page asked to be restarted: everything the hub would restart, or only these machines. */
export type SessionRestartTarget = {
    machineIds?: string[]
    /** Take sessions with a turn under way too, ending that turn first. Off unless asked for. */
    includeBusy?: boolean
}

export type SessionRestartAll = {
    stage: SessionRestartStage
    /** The run as last seen; kept after it ends so the page can say what came of it. */
    run: SessionRestartRun | null
    /** Why the page could not start, or could no longer watch, a run. */
    error: unknown
    /** The sessions of the run that failed: the only ones a retry names. */
    failed: SessionRestartRunResult[]
    /** Opens the confirm, and picks up a run another page left going in this namespace. */
    ask: (target?: SessionRestartTarget) => void
    /** Starts the run; a refusal is thrown for the caller's dialog to say, except "one is already running". */
    start: (options?: { includeBusy?: boolean }) => Promise<void>
    /** Asks again for the failed sessions only. */
    retryFailed: () => Promise<void>
    /** Stops the run: what is in flight finishes, nothing further is started. */
    cancel: () => Promise<void>
    dismiss: () => void
}

function stageOf(run: SessionRestartRun | null): SessionRestartStage {
    if (!run || run.state === 'running') return 'running'
    return run.state === 'cancelled' ? 'cancelled' : 'done'
}

/**
 * The run id a "one is already running" refusal points at. The page takes that
 * run up instead of telling the user their click failed: the click's intent —
 * these sessions restarted — is the running run's.
 */
function runInProgressId(error: unknown): string | null {
    if (!(error instanceof ApiError) || error.status !== 409 || error.code !== 'run_in_progress') return null
    try {
        const parsed = JSON.parse(error.body ?? '') as { runId?: unknown }
        return typeof parsed.runId === 'string' && parsed.runId.length > 0 ? parsed.runId : null
    } catch {
        return null
    }
}

function failedOf(run: SessionRestartRun | null): SessionRestartRunResult[] {
    return (run?.results ?? []).filter((result) => result.status === 'failed')
}

/**
 * "Restart all sessions", from the click to the last session of the run. The
 * hub carries the restarts out in its own process and this only asks how it
 * goes; a page that is closed mid-run stops asking, and the run goes on.
 */
export function useSessionRestartAll(api: ApiClient | null): SessionRestartAll {
    const [stage, setStage] = useState<SessionRestartStage>('idle')
    const [run, setRun] = useState<SessionRestartRun | null>(null)
    const [error, setError] = useState<unknown>(null)
    const targetRef = useRef<SessionRestartTarget>({})
    const watchRef = useRef<{ stop: () => void } | null>(null)

    const stopWatching = useCallback(() => {
        watchRef.current?.stop()
        watchRef.current = null
    }, [])

    // Closing the page (or the dialog) ends the watching here; the hub's run is its own and goes on.
    useEffect(() => stopWatching, [stopWatching])

    const watch = useCallback((runId: string) => {
        stopWatching()
        if (!api) return
        let stopped = false
        let timer: ReturnType<typeof setTimeout> | null = null
        let failures = 0
        const poll = async (): Promise<void> => {
            timer = null
            if (stopped) return
            try {
                const next = await api.getSessionRestartRun(runId)
                if (stopped) return
                failures = 0
                setRun(next)
                if (next.state === 'running') {
                    timer = setTimeout(() => void poll(), SESSION_RESTART_POLL_MS)
                    return
                }
                stopWatching()
                setStage(stageOf(next))
            } catch (thrown) {
                if (stopped) return
                // Signed out (401) or the hub cannot say what it is running (503): asking again asks the same.
                if (thrown instanceof ApiError && (thrown.status === 401 || thrown.status === 503)) {
                    setError(thrown)
                    stopWatching()
                    return
                }
                failures += 1
                if (failures >= SESSION_RESTART_POLL_RETRIES) {
                    setError(thrown)
                    stopWatching()
                    return
                }
                timer = setTimeout(() => void poll(), SESSION_RESTART_POLL_MS)
            }
        }
        watchRef.current = {
            stop: () => {
                stopped = true
                if (timer) clearTimeout(timer)
                timer = null
            }
        }
        void poll()
    }, [api, stopWatching])

    const begin = useCallback(async (request: { sessionIds?: string[]; includeBusy?: boolean }): Promise<void> => {
        if (!api) return
        setStage('starting')
        setError(null)
        try {
            // A session with a turn under way is left alone unless the operator asked for it in the confirm: ending a
            // turn is not something a "restart everything" should decide on its own.
            const includeBusy = request.includeBusy ?? targetRef.current.includeBusy === true
            const started = await api.runSessionRestartAll({ ...targetRef.current, includeBusy, ...request })
            setStage('running')
            watch(started.runId)
        } catch (thrown) {
            // A run of this namespace is already going: take it up, it is what the click would have done.
            const runningId = runInProgressId(thrown)
            if (runningId) {
                setStage('running')
                watch(runningId)
                return
            }
            setError(thrown)
            setStage('confirm')
            throw thrown
        }
    }, [api, watch])

    const ask = useCallback((target: SessionRestartTarget = {}) => {
        targetRef.current = target
        setError(null)
        setRun(null)
        setStage('confirm')
        if (!api) return
        // A run another page left going is what this click would start: show its progress rather than a second confirm.
        void (async () => {
            try {
                const current = await api.getCurrentSessionRestartRun()
                if (current && current.state === 'running') {
                    setStage('running')
                    watch(current.runId)
                }
            } catch {
                // The confirm stands on its own; a hub that cannot say falls back to the ask.
            }
        })()
    }, [api, watch])

    const start = useCallback(async (options?: { includeBusy?: boolean }) => {
        await begin(options === undefined ? {} : { includeBusy: options.includeBusy === true })
    }, [begin])

    const retryFailed = useCallback(async () => {
        const sessionIds = failedOf(run).map((result) => result.sessionId)
        if (sessionIds.length === 0) return
        try {
            await begin({ sessionIds })
        } catch {
            // Said under the list the failures are still in, not in a confirm that asks about all of them again.
            setStage(stageOf(run))
        }
    }, [begin, run])

    const cancel = useCallback(async () => {
        const runId = run?.runId ?? null
        // The watching ends with the click: what is left is one answer from the hub, not another second of polls.
        stopWatching()
        if (!api || !runId) {
            setStage('cancelled')
            return
        }
        try {
            await api.cancelSessionRestartRun(runId)
            setStage('cancelled')
        } catch (thrown) {
            // It came to an end between the click and the ask: read once where it came to, and say that instead.
            if (thrown instanceof ApiError && thrown.code === 'run_not_running') {
                try {
                    const next = await api.getSessionRestartRun(runId)
                    setRun(next)
                    setStage(stageOf(next))
                    return
                } catch {
                    // Fall through: the page says it cancelled, which is what it was asked to do.
                }
            }
            setError(thrown)
            setStage('cancelled')
        }
    }, [api, run?.runId, stopWatching])

    const dismiss = useCallback(() => {
        stopWatching()
        targetRef.current = {}
        setStage('idle')
        setRun(null)
        setError(null)
    }, [stopWatching])

    return {
        stage,
        run,
        error,
        failed: failedOf(run),
        ask,
        start,
        retryFailed,
        cancel,
        dismiss
    }
}
