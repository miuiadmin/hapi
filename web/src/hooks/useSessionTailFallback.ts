import { useCallback, useEffect, useRef } from 'react'
import type { QueryClient } from '@tanstack/react-query'
import type { ApiClient } from '@/api/client'
import type { SessionsResponse, SyncEvent } from '@/types/api'
import {
    activateMessageWindow,
    clearMessageWindow,
    getMessageWindowState,
    ingestIncomingMessages,
    rewindMessageWindow,
    syncTailMessages
} from '@/lib/message-window-store'
import { queryKeys } from '@/lib/query-keys'

/**
 * Poll cadence for the selected session's tail while it is actively thinking
 * and SSE is unavailable (or during the post-wake grace window).
 */
export const SESSION_TAIL_BUSY_TICK_MS = 10_000

/**
 * Minimum gap between fallback tail syncs when the session is not thinking
 * (including online-but-idle `active: true` sessions).
 */
export const SESSION_TAIL_IDLE_MIN_GAP_MS = 30_000

/**
 * Brief grace window after returning to foreground / regaining network during
 * which the fallback ticker stays active until SSE settles.
 */
export const SESSION_TAIL_WAKE_GRACE_MS = 15_000

export function useSessionTailFallback(options: {
    api: ApiClient | null
    sessionId: string | null
    queryClient: QueryClient
    /** When true, SSE is healthy and delivering live frames; skip idle 10s polling outside the wake grace window. */
    sseConnected?: boolean
}): (event: SyncEvent) => void {
    const { api, sessionId, queryClient, sseConnected = false } = options

    // Latest-value refs so the returned handler identity stays stable — the
    // global SSE hook keeps callbacks in refs, but a stable function avoids
    // any re-subscribe churn in consumers that don't.
    const sessionIdRef = useRef(sessionId)
    sessionIdRef.current = sessionId
    const apiRef = useRef(api)
    apiRef.current = api
    const sseConnectedRef = useRef(sseConnected)
    sseConnectedRef.current = sseConnected
    const lastIdleSyncAtRef = useRef(0)
    const wakeGraceUntilRef = useRef(0)

    // B1: ingest the selected session's messages from the global stream.
    const handleGlobalEvent = useCallback((event: SyncEvent) => {
        const selectedId = sessionIdRef.current
        if (!selectedId || !('sessionId' in event) || event.sessionId !== selectedId) {
            return
        }
        if (event.type === 'message-received') {
            // Only extend a window the user has actually opened; seeding a
            // window from one event would race the full page load.
            if (getMessageWindowState(selectedId).epoch !== null) {
                ingestIncomingMessages(selectedId, [event.message])
            }
            return
        }
        if (event.type === 'messages-invalidated') {
            if (event.reason === 'rewind' && event.truncateFromLocalId) {
                rewindMessageWindow(selectedId, event.truncateFromLocalId)
            } else {
                clearMessageWindow(selectedId)
                // The window is rebuilt from its first page's twenty rows; the
                // stream is connected, so no handshake follows to ask for the
                // page behind them. The rebuild is an open, and reconciles as one.
                activateMessageWindow(selectedId, { reconcileAfterFirstPage: true })
            }
            const currentApi = apiRef.current
            if (currentApi) {
                void syncTailMessages(currentApi, selectedId)
            }
        }
    }, [])

    // B2: resync on foreground / network regain and open a short wake grace window.
    useEffect(() => {
        if (!api || !sessionId) {
            return
        }
        const resync = () => {
            if (document.visibilityState !== 'visible') {
                return
            }
            wakeGraceUntilRef.current = Date.now() + SESSION_TAIL_WAKE_GRACE_MS
            void syncTailMessages(api, sessionId, { ensureAfterCurrent: true })
        }
        document.addEventListener('visibilitychange', resync)
        window.addEventListener('online', resync)
        return () => {
            document.removeEventListener('visibilitychange', resync)
            window.removeEventListener('online', resync)
        }
    }, [api, sessionId])

    // B3: visibility- and SSE-gated fallback ticker.
    // While SSE is healthy (and outside the post-wake grace window), skip
    // redundant 10s polling. When fallback polling is needed, only actively
    // `thinking` sessions poll every 10s; online-but-idle (`active && !thinking`)
    // and inactive sessions are throttled to the 30s floor.
    useEffect(() => {
        if (!api || !sessionId) {
            return
        }
        const timer = window.setInterval(() => {
            if (document.visibilityState !== 'visible') {
                return
            }
            const now = Date.now()
            const inWakeGrace = now < wakeGraceUntilRef.current
            if (sseConnectedRef.current && !inWakeGrace) {
                return
            }
            const sessions = queryClient.getQueryData<SessionsResponse>(queryKeys.sessions)
            const row = sessions?.sessions.find((session) => session.id === sessionId)
            const thinking = row?.thinking === true
            if (!thinking && now - lastIdleSyncAtRef.current < SESSION_TAIL_IDLE_MIN_GAP_MS) {
                return
            }
            lastIdleSyncAtRef.current = now
            void syncTailMessages(api, sessionId, { ensureAfterCurrent: true })
        }, SESSION_TAIL_BUSY_TICK_MS)
        return () => {
            window.clearInterval(timer)
        }
    }, [api, sessionId, queryClient])

    return handleGlobalEvent
}
