import { useIsFetching, useQueryClient } from '@tanstack/react-query'
import type { ModelCallAuditRow, ModelCatalogMachineStatus, ModelCatalogSourceView } from '@hapi/protocol/modelCatalog'
import { formatDuration } from '@/chat/presentation'
import type { ApiClient } from '@/api/client'
import { useModelCatalogCalls } from '@/hooks/queries/useModelCatalog'
import { formatStorageBytes } from '@/lib/machineHealth'
import { useTranslation } from '@/lib/use-translation'

const HINT_CLASS = 'text-[var(--app-hint)]'
const ERROR_CLASS = 'text-red-600 dark:text-red-400'
const REFRESH_BUTTON_CLASS = 'shrink-0 rounded-lg border border-[var(--app-border)] px-3 py-1.5 text-sm font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)] disabled:opacity-50'

/**
 * How a call ended: green when it went through, grey when the session stopped
 * waiting, red when it failed, amber when the hub would not pass it on at all.
 */
const END_CLASS: Record<ModelCallAuditRow['end'], string> = {
    ok: 'border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-400',
    cancelled: 'border-[var(--app-border)] bg-[var(--app-subtle-bg)] text-[var(--app-hint)]',
    error: 'border-red-500/30 bg-red-500/10 text-red-700 dark:text-red-400',
    refused: 'border-amber-500/30 bg-amber-500/10 text-amber-700 dark:text-amber-400',
}

/** A stamp that tells one day's calls from the day before's, on the viewer's own clock: `12-05 14:32:05`. */
export function formatCallTime(at: number): string {
    const date = new Date(at)
    const pad = (value: number) => String(value).padStart(2, '0')
    return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/** Under a second in milliseconds, then as long as it took (`8.2s`, `2m 5s`). */
export function formatCallDuration(ms: number): string {
    return ms < 1000 ? `${ms} ms` : formatDuration(ms)
}

/** One call: when, to which gateway and model, how it ended, and how much went both ways. */
function CallRow(props: { call: ModelCallAuditRow; gatewayName: string }) {
    const { t } = useTranslation()
    const { call } = props
    // A refused call never left the hub: nothing was sent or received, and it took no time.
    const counts = call.end !== 'refused'
    return (
        <li className="py-2" data-testid="model-call-row">
            <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5">
                <span className="font-mono text-xs text-[var(--app-hint)]">{formatCallTime(call.at)}</span>
                <span className="min-w-0 break-all text-sm text-[var(--app-fg)]">
                    <span className="font-medium">{props.gatewayName}</span>
                    <span className={HINT_CLASS}> · </span>
                    <span className="font-medium">{call.model ?? '—'}</span>
                </span>
                <span className={`ml-auto inline-flex shrink-0 items-center rounded-md border px-1.5 py-0.5 text-[11px] leading-tight ${END_CLASS[call.end]}`}>
                    {t(`modelCatalog.calls.end.${call.end}`)}
                </span>
            </div>
            {call.reason || counts ? (
                <div className={`mt-0.5 flex flex-wrap gap-x-2 gap-y-0.5 text-xs leading-snug ${HINT_CLASS}`}>
                    {/* Why it did not end well, in the hub's own few words. */}
                    {call.reason ? <span>{call.reason}</span> : null}
                    {counts ? (
                        <>
                            {/* What the session sent the gateway (its request), and what came back (the answer). */}
                            <span>{t('modelCatalog.calls.sent', { size: formatStorageBytes(call.bytesIn) })}</span>
                            <span>{t('modelCatalog.calls.received', { size: formatStorageBytes(call.bytesOut) })}</span>
                            <span>{formatCallDuration(call.ms)}</span>
                        </>
                    ) : null}
                </div>
            ) : null}
        </li>
    )
}

/** The calls of one machine, newest first; asks again by itself while the page is open. */
function MachineCalls(props: {
    api: ApiClient | null
    machine: ModelCatalogMachineStatus
    sources: readonly ModelCatalogSourceView[]
}) {
    const { t } = useTranslation()
    const { machine } = props
    const query = useModelCatalogCalls(props.api, machine.machineId)
    const calls = query.data?.calls ?? []
    return (
        <div className="px-3 py-3" data-testid={`model-calls-${machine.machineId}`}>
            <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                <span className="text-sm font-medium text-[var(--app-fg)]">{machine.name}</span>
                {/* The dot says online the way the machine list does; grey when away. */}
                <span
                    aria-hidden="true"
                    className={`inline-block h-2 w-2 shrink-0 rounded-full ${machine.online ? 'bg-emerald-500' : 'bg-[var(--app-border)]'}`}
                />
                <span className={`text-xs ${machine.online ? 'text-emerald-700 dark:text-emerald-400' : HINT_CLASS}`}>
                    {t(machine.online ? 'modelCatalog.machineStatus.online' : 'modelCatalog.machineStatus.offline')}
                </span>
            </div>
            {query.isLoading ? (
                <div className={`mt-1 text-sm ${HINT_CLASS}`}>{t('modelCatalog.calls.loading')}</div>
            ) : query.error ? (
                <div role="alert" className={`mt-1 text-sm ${ERROR_CLASS}`}>{t('modelCatalog.calls.loadError')}</div>
            ) : calls.length === 0 ? (
                <div className={`mt-1 text-sm ${HINT_CLASS}`}>{t('modelCatalog.calls.empty')}</div>
            ) : (
                <ul className="mt-1 divide-y divide-[var(--app-divider)]">
                    {calls.map((call, index) => (
                        <CallRow
                            key={`${index}:${call.at}`}
                            call={call}
                            // A gateway the catalog no longer has is still named, by its id.
                            gatewayName={props.sources.find((source) => source.id === call.gateway)?.name ?? call.gateway}
                        />
                    ))}
                </ul>
            )}
        </div>
    )
}

/**
 * "Recent calls" of the settings page: per machine the calls that went
 * through the hub's entry, and how long the hub keeps them. Asks again by
 * itself every 15 s while the page is open, and on request.
 */
export function ModelCatalogCalls(props: {
    api: ApiClient | null
    machines: readonly ModelCatalogMachineStatus[]
    sources: readonly ModelCatalogSourceView[]
}) {
    const { t } = useTranslation()
    const queryClient = useQueryClient()
    const fetching = useIsFetching({ queryKey: ['model-catalog-calls'] }) > 0
    // The hub keeps one record for every machine, so the answer for the first machine says how
    // long. It is the same query that machine's own block runs: no request more.
    const retainedDays = useModelCatalogCalls(props.api, props.machines[0]?.machineId ?? '', { enabled: props.machines.length > 0 })
        .data?.retainedDays ?? null
    return (
        <section aria-label={t('modelCatalog.calls.section')}>
            <div className="mb-2 flex items-start justify-between gap-3">
                <div className="min-w-0 flex-1">
                    <h2 className="text-base font-semibold text-[var(--app-fg)]">{t('modelCatalog.calls.section')}</h2>
                    {retainedDays !== null ? (
                        <div className={`mt-0.5 text-xs leading-snug ${HINT_CLASS}`}>{t('modelCatalog.calls.retained', { days: retainedDays })}</div>
                    ) : null}
                </div>
                <button
                    type="button"
                    disabled={fetching || props.machines.length === 0}
                    onClick={() => void queryClient.invalidateQueries({ queryKey: ['model-catalog-calls'] })}
                    className={REFRESH_BUTTON_CLASS}
                >
                    {fetching ? t('modelCatalog.calls.refreshing') : t('modelCatalog.calls.refresh')}
                </button>
            </div>
            <div className={`mb-2 text-xs leading-snug ${HINT_CLASS}`}>{t('modelCatalog.calls.description')}</div>
            <div className="divide-y divide-[var(--app-divider)] overflow-hidden rounded-xl border border-[var(--app-border)] bg-[var(--app-bg)] shadow-sm">
                {props.machines.length === 0 ? (
                    <div className={`px-3 py-3 text-sm ${HINT_CLASS}`}>{t('modelCatalog.machine.none')}</div>
                ) : props.machines.map((machine) => (
                    <MachineCalls key={machine.machineId} api={props.api} machine={machine} sources={props.sources} />
                ))}
            </div>
        </section>
    )
}
