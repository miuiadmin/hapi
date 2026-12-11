import { useCallback, useEffect, useState } from 'react'

/**
 * How the top status column sits on the page.
 *
 * `inline` — the column takes its space above the page (what the 2026-12-11 audit settled on: a block in a column
 * can never cover another block, and the route header is never underneath one).
 *
 * `float` — the column is one `fixed` overlay and the page keeps its full height. The blocks still stack in a column,
 * so they cannot cover each other, but the column does cover the first few lines of whatever route is open. That is
 * the price of not moving the page down every time the connection strip appears, and it is the reader's call:
 * `StatusStack` renders both from this one preference.
 *
 * The default stays `inline` because the overlap bug the column was built to fix is the worse of the two.
 */
export type StatusStackMode = 'inline' | 'float'

export const DEFAULT_STATUS_STACK_MODE: StatusStackMode = 'inline'

export const STATUS_STACK_MODE_STORAGE_KEY = 'hapi-status-stack-mode'

export function getStatusStackModeOptions(): ReadonlyArray<{ value: StatusStackMode; labelKey: string }> {
    return [
        { value: 'inline', labelKey: 'settings.display.statusStackMode.inline' },
        { value: 'float', labelKey: 'settings.display.statusStackMode.float' },
    ]
}

function isBrowser(): boolean {
    return typeof window !== 'undefined' && typeof document !== 'undefined'
}

function safeGetItem(key: string): string | null {
    if (!isBrowser()) {
        return null
    }
    try {
        return localStorage.getItem(key)
    } catch {
        return null
    }
}

function safeSetItem(key: string, value: string): void {
    if (!isBrowser()) {
        return
    }
    try {
        localStorage.setItem(key, value)
    } catch {
        // Ignore storage errors
    }
}

function safeRemoveItem(key: string): void {
    if (!isBrowser()) {
        return
    }
    try {
        localStorage.removeItem(key)
    } catch {
        // Ignore storage errors
    }
}

/** Anything that is not a known mode reads as the default, so a stale value cannot leave the column unstyled. */
export function parseStatusStackMode(raw: string | null): StatusStackMode {
    if (raw === 'inline' || raw === 'float') {
        return raw
    }
    return DEFAULT_STATUS_STACK_MODE
}

export function getInitialStatusStackMode(): StatusStackMode {
    return parseStatusStackMode(safeGetItem(STATUS_STACK_MODE_STORAGE_KEY))
}

export function useStatusStackMode(): {
    statusStackMode: StatusStackMode
    setStatusStackMode: (mode: StatusStackMode) => void
} {
    const [statusStackMode, setStatusStackModeState] = useState<StatusStackMode>(getInitialStatusStackMode)

    useEffect(() => {
        if (!isBrowser()) {
            return
        }

        // Another tab is another shell: the column has to move with it, or the two tabs disagree about the top edge.
        const onStorage = (event: StorageEvent) => {
            if (event.key !== STATUS_STACK_MODE_STORAGE_KEY) {
                return
            }
            setStatusStackModeState(parseStatusStackMode(event.newValue))
        }

        window.addEventListener('storage', onStorage)
        return () => window.removeEventListener('storage', onStorage)
    }, [])

    const setStatusStackMode = useCallback((mode: StatusStackMode) => {
        setStatusStackModeState(mode)

        if (mode === DEFAULT_STATUS_STACK_MODE) {
            safeRemoveItem(STATUS_STACK_MODE_STORAGE_KEY)
        } else {
            safeSetItem(STATUS_STACK_MODE_STORAGE_KEY, mode)
        }
    }, [])

    return { statusStackMode, setStatusStackMode }
}
