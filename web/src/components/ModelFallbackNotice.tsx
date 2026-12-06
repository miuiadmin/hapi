import { useState } from 'react'
import { formatModelUnavailableReason } from '@/lib/modelCatalogLabels'
import { sessionModelName } from '@/lib/sessionModelLabel'
import { useTranslation } from '@/lib/use-translation'

/** What the hub records when a session could not be started on the model it was planned on, and runs on another one. */
export type ModelFallback = {
    from: string
    fromSourceId: string | null
    to: string
    toSourceId: string | null
    at: number
    reasonCode: string
}

/**
 * The fallback recorded on a session's metadata, if it carries a whole one.
 * Checked field by field: it is read off the wire, and half a record says nothing.
 */
export function readModelFallback(metadata: unknown): ModelFallback | null {
    const value = (metadata as { modelFallback?: unknown } | null | undefined)?.modelFallback
    if (!value || typeof value !== 'object') return null
    const record = value as Record<string, unknown>
    if (typeof record.from !== 'string' || typeof record.to !== 'string' || typeof record.at !== 'number') return null
    return {
        from: record.from,
        to: record.to,
        at: record.at,
        fromSourceId: typeof record.fromSourceId === 'string' ? record.fromSourceId : null,
        toSourceId: typeof record.toSourceId === 'string' ? record.toSourceId : null,
        reasonCode: typeof record.reasonCode === 'string' ? record.reasonCode : '',
    }
}

/**
 * The notice under the conversation's header while a session runs on another
 * model than the one it was planned on: which one it runs on, which one was
 * planned, and why. It goes away when the owner closes it (for that fallback;
 * a later one is said again) and when the hub clears the record, which it does
 * once the session is switched back or reopened on its planned model.
 */
export function ModelFallbackNotice(props: { metadata: unknown }) {
    const { t } = useTranslation()
    const fallback = readModelFallback(props.metadata)
    const [dismissedAt, setDismissedAt] = useState<number | null>(null)
    if (!fallback || dismissedAt === fallback.at) return null
    return (
        <div className="px-3 pt-3" data-testid="model-fallback-notice">
            <div
                role="status"
                className="mx-auto flex w-full max-w-content items-start gap-3 rounded-md border border-amber-500/40 bg-amber-500/10 p-3 text-sm text-[var(--app-text)]"
            >
                <span aria-hidden="true" className="mt-0.5 shrink-0 text-amber-600 dark:text-amber-400">
                    {'\u26A0'}
                </span>
                <div className="min-w-0 flex-1">
                    <div className="font-semibold text-amber-600 dark:text-amber-400">
                        {t('modelCatalog.fallback.title')}
                    </div>
                    <div className="mt-0.5 break-all text-xs text-[var(--app-hint)]">
                        {t('modelCatalog.fallback.body', {
                            to: sessionModelName(fallback.to),
                            from: sessionModelName(fallback.from),
                            reason: formatModelUnavailableReason(t, fallback.reasonCode),
                        })}
                    </div>
                    <button
                        type="button"
                        onClick={() => setDismissedAt(fallback.at)}
                        className="mt-2 rounded border border-[var(--app-border)] px-2 py-0.5 text-xs font-medium transition-colors hover:bg-[var(--app-subtle-bg)]"
                    >
                        {t('session.modelError.banner.dismiss')}
                    </button>
                </div>
            </div>
        </div>
    )
}
