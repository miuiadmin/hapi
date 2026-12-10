import { useOnlineStatus } from '@/hooks/useOnlineStatus'
import { useTranslation } from '@/lib/use-translation'

export function OfflineBanner({
    isHubConnected,
    isReconnecting
}: {
    isHubConnected: boolean
    isReconnecting: boolean
}) {
    const { t } = useTranslation()
    const isOnline = useOnlineStatus()

    if (isOnline || isHubConnected || isReconnecting) {
        return null
    }

    // `role="status"`: the strip appears on its own, so assistive tech says it
    // rather than waiting to be stumbled upon (the Android OfflineBanner is a
    // polite live region for the same reason).
    return (
        <div
            role="status"
            aria-live="polite"
            className="fixed top-0 left-0 right-0 bg-amber-500 text-white text-center pb-2 pt-[calc(env(safe-area-inset-top)+0.5rem)] text-sm font-medium z-50"
        >
            {t('offline.message')}
        </div>
    )
}
