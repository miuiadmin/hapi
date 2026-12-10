import { useCallback, useEffect, useRef, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import type { ApiClient, SessionRestartResponse } from '@/api/client'
import { queryKeys } from '@/lib/query-keys'

/**
 * Where the page is with one session's restart: nothing open (`idle`), asking
 * (`confirm`), the ask on its way (`starting`), or the hub has answered
 * (`settled` — `outcome` says what came of it).
 */
export type SingleSessionRestartStage = 'idle' | 'confirm' | 'starting' | 'settled'

export type SingleSessionRestart = {
    stage: SingleSessionRestartStage
    /** What the hub said the restart came to. */
    outcome: SessionRestartResponse | null
    /** Why the page could not ask, in the hub's words: mapped by `restartErrorText` where it has words of its own. */
    error: unknown
    /**
     * A run of "restart every session" is under way in this namespace. The hub
     * refuses a second run (`run_in_progress`) and would make a single restart
     * race the run's own end→resume of this session, so the page does not ask
     * while one is going.
     */
    busy: boolean
    ask: () => void
    start: () => Promise<void>
    dismiss: () => void
}

/**
 * Restart one session in place: `POST /api/sessions/:id/restart`, which ends
 * the session's process and opens it again in a process of the build its
 * machine's runner starts now.
 *
 * The hub's endpoint has been there since the feature shipped and the page had
 * no way to reach it (2026-12-11 audit: `api.restartSession` had zero
 * references in `web/`), so the only way to move one session onto a new build
 * was to restart every online session and then deal with the rest.
 *
 * A restart answers with what came of it rather than with a request that
 * failed: `skipped` carries the gate that left the session alone (`busy`,
 * `permission_needed`, `not_dsh`, …), which is not a failure and is not said as
 * one. Only a refusal the hub threw (403/404/409/429/502/503) reaches `error`.
 */
export function useSessionRestart(api: ApiClient | null, sessionId: string): SingleSessionRestart {
    const queryClient = useQueryClient()
    const [stage, setStage] = useState<SingleSessionRestartStage>('idle')
    const [outcome, setOutcome] = useState<SessionRestartResponse | null>(null)
    const [error, setError] = useState<unknown>(null)
    const [busy, setBusy] = useState(false)
    const mountedRef = useRef(true)
    /** Bumped by every `dismiss`: an answer that belongs to a closed dialog is not the page's. */
    const generationRef = useRef(0)
    const abortRef = useRef<AbortController | null>(null)

    useEffect(() => {
        mountedRef.current = true
        return () => {
            mountedRef.current = false
            generationRef.current += 1
            abortRef.current?.abort()
            abortRef.current = null
        }
    }, [])

    const ask = useCallback(() => {
        setOutcome(null)
        setError(null)
        setBusy(false)
        setStage('confirm')
    }, [])

    const start = useCallback(async () => {
        if (!api) return
        const generation = generationRef.current
        const stale = () => !mountedRef.current || generationRef.current !== generation
        const controller = new AbortController()
        abortRef.current = controller
        setStage('starting')
        setError(null)
        setBusy(false)
        try {
            // One run at a time, and the run's own end→resume of this session is the one a single restart would race.
            // A page cannot know about the run any other way (`GET …/restart-all` answers the namespace's current
            // one), so it is asked here rather than guessed at from a poll.
            const current = await api.getCurrentSessionRestartRun({ signal: controller.signal })
            if (stale()) return
            if (current !== null && current.state === 'running') {
                setBusy(true)
                setStage('confirm')
                return
            }
            const answer = await api.restartSession(sessionId, {}, { signal: controller.signal })
            if (stale()) return
            setOutcome(answer)
            setStage('settled')
            // The session's row (and the list it is on) now say a different process: ask for them again rather than
            // waiting for the next poll to notice.
            void queryClient.invalidateQueries({ queryKey: queryKeys.session(sessionId) })
            void queryClient.invalidateQueries({ queryKey: queryKeys.sessions })
        } catch (thrown) {
            if (stale()) return
            // Said under the question that asked, which stays open (`keepOpenAfterConfirm`) so the reader can try again
            // or close it. Nothing is thrown: `ConfirmDialog` would show the hub's English sentence for a code the page
            // has words for (2026-12-11 audit).
            setError(thrown)
            setStage('confirm')
        } finally {
            if (abortRef.current === controller) abortRef.current = null
        }
    }, [api, queryClient, sessionId])

    const dismiss = useCallback(() => {
        generationRef.current += 1
        abortRef.current?.abort()
        abortRef.current = null
        setStage('idle')
        setOutcome(null)
        setError(null)
        setBusy(false)
    }, [])

    return { stage, outcome, error, busy, ask, start, dismiss }
}
