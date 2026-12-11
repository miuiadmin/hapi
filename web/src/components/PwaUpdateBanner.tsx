import { useLayoutEffect, useRef } from 'react'
import { useOnlineStatus } from '@/hooks/useOnlineStatus'
import { usePlatform } from '@/hooks/usePlatform'
import { usePwaUpdateContext } from '@/lib/pwa-update-context'
import { useTranslation } from '@/lib/use-translation'
import { useVoiceOptional } from '@/lib/voice-context'

export function PwaUpdateBanner({
    topClassName,
    inStatusStack = false,
    onHeightChange
}: {
    topClassName?: string
    inStatusStack?: boolean
    /**
     * How much of the top of the screen the banner takes, in pixels: the
     * distance from the viewport's top edge to the banner's bottom one, safe
     * area and offset included. The shell reserves that much above the routes
     * (the same number `ReconnectingBanner` hands over), so no route's header
     * renders underneath a floating card — the settings header used to be
     * covered by this one until it did (2026-12-11 audit, W2).
     *
     * Called with 0 when the banner leaves, and while it is in the status stack
     * instead of floating: there it is a block of the column and takes its space
     * in the flow, not out of the top of the page.
     */
    onHeightChange?: (height: number) => void
} = {}) {
    const { t } = useTranslation()
    const { needRefresh, reload } = usePwaUpdateContext()
    const isOnline = useOnlineStatus()
    const { haptic } = usePlatform()
    const ref = useRef<HTMLDivElement>(null)

    useLayoutEffect(() => {
        if (!needRefresh || inStatusStack || !onHeightChange) return
        const element = ref.current
        if (!element) return
        // Fixed: the box is placed below the safe-area inset, so what it covers is its bottom edge, not its height.
        const measure = () => onHeightChange(element.getBoundingClientRect().bottom)
        measure()
        // Every browser this ships in has it; a test environment without one still gets the measurement above, and the
        // page still gets its band back when the banner leaves.
        const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure)
        observer?.observe(element)
        return () => { observer?.disconnect(); onHeightChange(0) }
    }, [needRefresh, inStatusStack, onHeightChange])

    if (!needRefresh) {
        return null
    }

    const topClass = topClassName ?? (isOnline
        ? 'top-[calc(env(safe-area-inset-top)+0.5rem)]'
        : 'top-[calc(env(safe-area-inset-top)+2.5rem)]')
    const placement = inStatusStack ? 'mx-4 mt-2 shrink-0' : `fixed left-4 right-4 z-50 ${topClass}`

    return (
        <div
            ref={ref}
            data-testid="pwa-update-banner"
            className={`${placement} bg-[var(--app-secondary-bg)] border border-[var(--app-border)] rounded-lg p-4 shadow-lg`}
        >
            <div className="flex items-center justify-between gap-3">
                {/* The words are the status; the Reload button stays outside the
                    live region so the reader does not re-read the card on every
                    focus. */}
                <div role="status" aria-live="polite" className="flex-1 min-w-0">
                    <p className="text-sm font-medium text-[var(--app-fg)]">
                        {t('pwa.update.title')}
                    </p>
                    <p className="text-xs text-[var(--app-hint)] mt-0.5">
                        {t('pwa.update.body')}
                    </p>
                </div>
                <button
                    type="button"
                    onClick={() => {
                        haptic.impact('light')
                        reload()
                    }}
                    className="shrink-0 px-4 py-2 bg-[var(--app-fg)] text-[var(--app-bg)] rounded-lg text-sm font-medium active:opacity-80"
                >
                    {t('pwa.update.reload')}
                </button>
            </div>

            <details className="mt-3 border-t border-[var(--app-border)] pt-2">
                <summary className="cursor-pointer text-xs text-[var(--app-link)] active:opacity-60 list-none [&::-webkit-details-marker]:hidden">
                    {t('pwa.update.whyToggle')}
                </summary>
                <p className="mt-2 text-xs text-[var(--app-hint)] leading-relaxed">
                    {t('pwa.update.whyBody')}
                </p>
            </details>
        </div>
    )
}

export function PwaUpdateBannerWithStatusOffset({
    isSyncing,
    isReconnecting,
    inStatusStack,
    onHeightChange,
}: {
    isSyncing: boolean
    isReconnecting: boolean
    inStatusStack?: boolean
    /** See `PwaUpdateBanner`: the space this banner covers at the top of the page, for the shell to reserve. */
    onHeightChange?: (height: number) => void
}) {
    const voice = useVoiceOptional()
    const hasTopStatusBanner =
        isSyncing ||
        isReconnecting ||
        Boolean(voice && voice.status === 'error' && voice.errorMessage)

    return (
        <PwaUpdateBanner
            inStatusStack={inStatusStack}
            onHeightChange={onHeightChange}
            topClassName={hasTopStatusBanner
                ? 'top-[calc(env(safe-area-inset-top)+3rem)]'
                : undefined}
        />
    )
}
