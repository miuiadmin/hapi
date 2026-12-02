import { queryKeys } from './query-keys'

export type SseConnectInfo = { resumed: boolean }
export type QueryKey = readonly unknown[]

/**
 * Broad per-session prefixes marked stale in memory (`refetchType: 'none'`) on a
 * non-resumed reconnect. The open conversation is refetched directly through its
 * scoped keys from `getAppSseResyncQueryKeys`, while other cached conversations
 * trigger zero requests during the reconnect burst and refresh lazily if opened
 * later within their `staleTime`.
 */
export const APP_SSE_STALE_ONLY_PREFIXES: readonly QueryKey[] = [
    ['session'],
    ['session-tasks'],
]

export function getAppSseResyncQueryKeys(
    info: SseConnectInfo,
    isFirstConnect: boolean,
    selectedSessionId?: string | null
): QueryKey[] {
    if (info.resumed && !isFirstConnect) {
        return []
    }

    const sessionId = typeof selectedSessionId === 'string' && selectedSessionId.length > 0
        ? selectedSessionId
        : null

    if (sessionId) {
        return [
            queryKeys.session(sessionId),
            queryKeys.sessions,
            // Tasks (and run history under the same prefix) for the open conversation only.
            queryKeys.sessionTasks(sessionId),
            queryKeys.scratchlistSessionIds,
        ]
    }

    return [
        queryKeys.sessions,
        queryKeys.scratchlistSessionIds,
    ]
}
