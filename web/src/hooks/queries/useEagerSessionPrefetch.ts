import { useEffect, useRef } from 'react'
import { useQueryClient, type QueryClient } from '@tanstack/react-query'
import type { ApiClient } from '@/api/client'
import type { SessionSummary } from '@/types/api'
import { queryKeys } from '@/lib/query-keys'
import { useNetworkProfile } from '@/lib/networkProfile'
import { SESSION_DETAIL_STALE_TIME_MS } from './useSession'

/** How many of the topmost sessions (after the list's own sort) get their
 *  detail prefetched in eager mode. Clicking any of these renders from cache
 *  instantly — the "点进去才发现在加载" gap disappears. */
export const EAGER_PREFETCH_TOP_N = 5

/** Stagger between individual prefetch requests: keeps the hub from absorbing
 *  a burst of detail GETs at the exact same instant the list poll returns. */
const PREFETCH_STAGGER_MS = 200

/**
 * Prefetch requests allowed on the wire at once, across every batch. The list
 * of a busy hub has dozens of active sessions; prefetching them all on a fixed
 * 200ms stagger queued 50+ GETs on one connection, and on a slow link they
 * piled up faster than they completed — ahead of the foreground requests of
 * the session the user had just opened. Two outstanding keeps the 200ms
 * cadence on a healthy link and backs off by itself when the link is slow.
 */
export const MAX_PREFETCH_IN_FLIGHT = 2
/** Reduced prefetch concurrency when the network profile degrades to `'slow'` (R3-14). */
export const SLOW_MAX_PREFETCH_IN_FLIGHT = 1

/**
 * A failed prefetch pauses the next one for this long. Each consecutive
 * failure steps down the list, a success starts over. Without it a dead
 * connection collected one hanging GET every 200ms — measured as 115 requests
 * in 13 seconds, each failing only at the browser's 10s HTTP/2 ping timeout.
 */
export const PREFETCH_FAILURE_BACKOFF_MS = [2_000, 5_000, 15_000, 30_000] as const

/** A slot is handed back even if its request never settles (black-holed connection). */
const PREFETCH_SLOT_TIMEOUT_MS = 20_000

export function prefetchBackoffMs(failureCount: number): number {
    const index = Math.min(Math.max(failureCount, 1), PREFETCH_FAILURE_BACKOFF_MS.length) - 1
    return PREFETCH_FAILURE_BACKOFF_MS[index]
}

function isOnline(): boolean {
    return typeof navigator === 'undefined' || navigator.onLine !== false
}

function isSessionFresh(queryClient: QueryClient, sessionId: string): boolean {
    const queryState = queryClient.getQueryState(queryKeys.session(sessionId))
    if (!queryState || queryState.data === undefined || queryState.isInvalidated) {
        return false
    }
    return queryState.dataUpdatedAt > 0
        && (Date.now() - queryState.dataUpdatedAt) < SESSION_DETAIL_STALE_TIME_MS
}

/**
 * Eager-mode session detail prefetch. While enabled, whenever the set of
 * target sessions changes the hook prefetches details for:
 *
 *  1. sessions with `active === true` (currently running — most likely to
 *     have new content the user wants to see),
 *  2. the top {@link EAGER_PREFETCH_TOP_N} sessions by list order (most
 *     likely to be clicked next).
 *
 * Prefetches use the same `queryKeys.session(id)` cache entries as
 * `useSession`, and respect `SESSION_DETAIL_STALE_TIME_MS`, so a warm cache
 * is not re-fetched on every poll cycle. The effect depends on a stable
 * sorted `targetKey` rather than the `sessions` array reference so SSE updates
 * that leave the target set intact do not restart the queue or abort in-flight
 * GETs; in-flight requests are only aborted on true unmount. No-op when `eager`
 * and `baseline` are both false.
 *
 * Background work only: nothing is prefetched while the browser is offline or
 * while a failure back-off is running, and at most
 * {@link MAX_PREFETCH_IN_FLIGHT} prefetches are outstanding.
 */
export function useEagerSessionPrefetch(
    api: ApiClient | null,
    sessions: SessionSummary[],
    eager: boolean,
    baseline: boolean = false,
    sseConnected: boolean = false
): void {
    const queryClient = useQueryClient()
    const networkProfile = useNetworkProfile()
    const maxInFlight = networkProfile === 'save-data'
        ? 0
        : networkProfile === 'slow'
            ? SLOW_MAX_PREFETCH_IN_FLIGHT
            : MAX_PREFETCH_IN_FLIGHT
    // Outlives one effect run: requests started by an earlier batch keep
    // their slot until they settle, so target-set updates cannot stack up
    // more of them or trigger an abort storm.
    const inFlightRef = useRef(0)
    const inFlightIdsRef = useRef(new Set<string>())
    const inFlightControllersRef = useRef(new Set<AbortController>())
    const watchdogTimersRef = useRef(new Set<ReturnType<typeof setTimeout>>())
    const pausedUntilRef = useRef(0)
    const failuresRef = useRef(0)
    const unmountedRef = useRef(false)
    const kickRef = useRef<(() => void) | null>(null)

    const targets = new Map<string, boolean>()
    if ((eager || baseline) && api && sessions.length > 0) {
        if (baseline) {
            // Baseline mode: every session in the list gets its detail
            // prefetched. The 200ms stagger and 30s staleTime keep the hub
            // load bounded even with a large list.
            for (const session of sessions) {
                targets.set(session.id, session.active === true)
            }
        } else {
            for (const session of sessions) {
                if (session.active) {
                    targets.set(session.id, true)
                }
            }
            for (const session of sessions.slice(0, EAGER_PREFETCH_TOP_N)) {
                if (!targets.has(session.id)) {
                    targets.set(session.id, session.active === true)
                }
            }
        }
    }
    const targetsRef = useRef(targets)
    targetsRef.current = targets
    const targetKey = targets.size === 0 ? '' : [...targets.keys()].sort().join('\0')

    // Only abort in-flight GET /api/sessions/:id requests on true unmount,
    // never on targetKey changes or SSE session-list re-renders.
    useEffect(() => {
        unmountedRef.current = false
        return () => {
            unmountedRef.current = true
            kickRef.current = null
            for (const timer of watchdogTimersRef.current) clearTimeout(timer)
            watchdogTimersRef.current.clear()
            for (const controller of inFlightControllersRef.current) {
                controller.abort(new DOMException('Prefetch cancelled', 'AbortError'))
            }
            inFlightControllersRef.current.clear()
            inFlightIdsRef.current.clear()
        }
    }, [])

    useEffect(() => {
        if ((!eager && !baseline) || !api || targetKey === '' || maxInFlight <= 0) return
        if (!isOnline()) return

        const ids = [...targetsRef.current.entries()]
            .filter(([sessionId, isActive]) => {
                // While SSE is healthy, `patchSessionDetail` keeps cached active
                // session details fresh in real time — skip re-fetching them every
                // 30s staleTime cycle (avoids ~44% redundant GET /sessions/:id).
                if (sseConnected && isActive && queryClient.getQueryData(queryKeys.session(sessionId)) !== undefined) {
                    return false
                }
                if (isSessionFresh(queryClient, sessionId)) {
                    return false
                }
                if (inFlightIdsRef.current.has(sessionId)) {
                    return false
                }
                return true
            })
            .map(([sessionId]) => sessionId)
        if (ids.length === 0) return

        let stopped = false
        let nextIndex = 0
        const staggerTimers = new Set<ReturnType<typeof setTimeout>>()

        const scheduleNext = (delay: number) => {
            if (stopped || unmountedRef.current) return
            const timer = setTimeout(() => {
                staggerTimers.delete(timer)
                startNext()
            }, delay)
            staggerTimers.add(timer)
        }

        const startNext = () => {
            if (stopped || unmountedRef.current) return
            // Full: a releasing slot schedules the continuation. Offline or
            // backing off: this batch pauses until conditions clear.
            if (inFlightRef.current >= maxInFlight) return
            if (!isOnline() || Date.now() < pausedUntilRef.current) return

            let sessionId: string | null = null
            while (nextIndex < ids.length) {
                const candidate = ids[nextIndex]
                nextIndex += 1
                if (inFlightIdsRef.current.has(candidate)) continue
                if (isSessionFresh(queryClient, candidate)) continue
                sessionId = candidate
                break
            }
            if (sessionId === null) return

            inFlightRef.current += 1
            inFlightIdsRef.current.add(sessionId)
            let released = false
            let timedOut = false
            const controller = new AbortController()
            inFlightControllersRef.current.add(controller)
            const release = () => {
                if (released) return
                released = true
                inFlightControllersRef.current.delete(controller)
                inFlightIdsRef.current.delete(sessionId)
                inFlightRef.current = Math.max(0, inFlightRef.current - 1)
            }
            const recordFailure = () => {
                failuresRef.current += 1
                pausedUntilRef.current = Date.now() + prefetchBackoffMs(failuresRef.current)
            }
            const watchdog = setTimeout(() => {
                // The request never settled (black-holed connection): abort it
                // on the wire, count it toward failure back-off so we do not
                // tight-loop hanging GETs, and release the slot.
                watchdogTimersRef.current.delete(watchdog)
                timedOut = true
                recordFailure()
                controller.abort(new DOMException('Prefetch timed out', 'TimeoutError'))
                release()
            }, PREFETCH_SLOT_TIMEOUT_MS)
            watchdogTimersRef.current.add(watchdog)

            void queryClient.prefetchQuery({
                queryKey: queryKeys.session(sessionId),
                queryFn: async ({ signal }) => {
                    if (!api) throw new Error('API unavailable')
                    const onQueryAbort = () => controller.abort(signal.reason)
                    if (signal.aborted) {
                        onQueryAbort()
                    } else {
                        signal.addEventListener('abort', onQueryAbort, { once: true })
                    }
                    try {
                        const detail = await api.getSession(sessionId, { signal: controller.signal })
                        failuresRef.current = 0
                        pausedUntilRef.current = 0
                        return detail
                    } catch (error) {
                        // Watchdog already recorded this failure when it aborted.
                        if (!timedOut && !unmountedRef.current && !controller.signal.aborted) {
                            recordFailure()
                        }
                        throw error
                    } finally {
                        signal.removeEventListener('abort', onQueryAbort)
                    }
                },
                staleTime: SESSION_DETAIL_STALE_TIME_MS
            }).catch(() => {
                // Prefetch is best-effort; failures surface through the
                // normal useSession error path when the user clicks in.
            }).finally(() => {
                clearTimeout(watchdog)
                watchdogTimersRef.current.delete(watchdog)
                release()
                if (!timedOut && !unmountedRef.current) {
                    kickRef.current?.()
                }
            })
        }

        const startBatch = () => {
            if (stopped || unmountedRef.current) return
            const slots = Math.min(maxInFlight, ids.length)
            for (let i = 0; i < slots; i++) {
                scheduleNext(i * PREFETCH_STAGGER_MS)
            }
        }

        const kick = () => {
            scheduleNext(PREFETCH_STAGGER_MS)
        }
        kickRef.current = kick

        const backoffRemaining = pausedUntilRef.current - Date.now()
        if (backoffRemaining > 0) {
            const resumeTimer = setTimeout(() => {
                staggerTimers.delete(resumeTimer)
                startBatch()
            }, backoffRemaining)
            staggerTimers.add(resumeTimer)
        } else {
            startBatch()
        }

        return () => {
            // Stop dispatching further queued items; in-flight requests run to
            // completion unless the component itself unmounts.
            stopped = true
            if (kickRef.current === kick) {
                kickRef.current = null
            }
            for (const timer of staggerTimers) clearTimeout(timer)
            staggerTimers.clear()
        }
    }, [eager, baseline, sseConnected, maxInFlight, api, targetKey, queryClient])
}
