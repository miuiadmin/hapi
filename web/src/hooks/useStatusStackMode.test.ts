import { describe, expect, it, beforeEach, vi, afterEach } from 'vitest'
import {
    DEFAULT_STATUS_STACK_MODE,
    STATUS_STACK_MODE_STORAGE_KEY,
    getInitialStatusStackMode,
    getStatusStackModeOptions,
    parseStatusStackMode,
    useStatusStackMode,
} from '@/hooks/useStatusStackMode'
import { act, renderHook } from '@testing-library/react'

describe('parseStatusStackMode', () => {
    it('reads the two modes the column can be laid out in', () => {
        expect(parseStatusStackMode('inline')).toBe('inline')
        expect(parseStatusStackMode('float')).toBe('float')
    })

    it('reads anything else as the default, so a stale value cannot leave the column unstyled', () => {
        // A mode from a build that had three of them (`hidden` was considered and dropped) would otherwise render a
        // column with no class at all.
        for (const raw of [null, '', 'hidden', 'FLOAT', 'float ', 'undefined']) {
            expect(parseStatusStackMode(raw)).toBe(DEFAULT_STATUS_STACK_MODE)
        }
    })
})

describe('getStatusStackModeOptions', () => {
    it('offers exactly the modes the stack renders, default first', () => {
        const options = getStatusStackModeOptions()
        expect(options.map((option) => option.value)).toEqual(['inline', 'float'])
        expect(options[0]?.value).toBe(DEFAULT_STATUS_STACK_MODE)
        // Every option has to resolve to a sentence; a label key the locale files do not carry renders as the key.
        for (const option of options) {
            expect(option.labelKey.startsWith('settings.display.statusStackMode.')).toBe(true)
        }
    })
})

describe('useStatusStackMode', () => {
    beforeEach(() => {
        localStorage.clear()
    })

    afterEach(() => {
        localStorage.clear()
        vi.restoreAllMocks()
    })

    it('starts on the default when nothing is stored', () => {
        expect(getInitialStatusStackMode()).toBe('inline')
    })

    it('does not write the default back to storage', () => {
        const { result } = renderHook(() => useStatusStackMode())
        act(() => result.current.setStatusStackMode('inline'))
        expect(localStorage.getItem(STATUS_STACK_MODE_STORAGE_KEY)).toBeNull()
    })

    it('persists a non-default choice and reads it back', () => {
        const { result } = renderHook(() => useStatusStackMode())
        act(() => result.current.setStatusStackMode('float'))
        expect(result.current.statusStackMode).toBe('float')
        expect(localStorage.getItem(STATUS_STACK_MODE_STORAGE_KEY)).toBe('float')
        expect(getInitialStatusStackMode()).toBe('float')
    })

    it('follows another tab, or the two tabs disagree about the top edge', () => {
        const { result } = renderHook(() => useStatusStackMode())
        act(() => {
            window.dispatchEvent(new StorageEvent('storage', { key: STATUS_STACK_MODE_STORAGE_KEY, newValue: 'float' }))
        })
        expect(result.current.statusStackMode).toBe('float')
        act(() => {
            window.dispatchEvent(new StorageEvent('storage', { key: STATUS_STACK_MODE_STORAGE_KEY, newValue: null }))
        })
        expect(result.current.statusStackMode).toBe('inline')
    })

    it('ignores storage events for other keys', () => {
        const { result } = renderHook(() => useStatusStackMode())
        act(() => {
            window.dispatchEvent(new StorageEvent('storage', { key: 'some-other-preference', newValue: 'float' }))
        })
        expect(result.current.statusStackMode).toBe('inline')
    })

    it('survives a storage that throws', () => {
        // Safari in private mode throws on write; the preference is a convenience, not a dependency.
        vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
            throw new Error('QuotaExceededError')
        })
        const { result } = renderHook(() => useStatusStackMode())
        expect(() => act(() => result.current.setStatusStackMode('float'))).not.toThrow()
        expect(result.current.statusStackMode).toBe('float')
    })
})
