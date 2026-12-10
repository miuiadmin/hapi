import type { SessionRestartRunResult } from '@/api/client'
import { ConfirmDialog } from '@/components/ui/ConfirmDialog'
import type { SingleSessionRestart } from '@/hooks/useSessionRestart'
import { useTranslation } from '@/lib/use-translation'
import { restartErrorText, restartResultWords } from '@/lib/restartWords'

/**
 * "Restart this session": the question, then what the hub said came of it.
 *
 * A restart is not a request that failed when the session was left alone — the
 * hub answers `skipped` with the gate that left it (`busy`, `permission_needed`,
 * `not_dsh`, …) — so the answer is said with the same words the run's rows use
 * (`restartResultWords`), not as an error.
 */
export function RestartSessionDialog(props: {
    restart: SingleSessionRestart
    sessionId: string
    sessionName: string
    machineId?: string
    machineName?: string
    /** What the hub said, as a row of a run would carry it: the same words, from one table. */
}) {
    const { t } = useTranslation()
    const { restart } = props

    const asResult: SessionRestartRunResult | null = restart.outcome === null
        ? null
        : {
            sessionId: props.sessionId,
            machineId: props.machineId ?? '',
            flavor: '',
            status: restart.outcome.outcome,
            ...(restart.outcome.code === undefined ? {} : { code: restart.outcome.code }),
            ...(restart.outcome.reason === undefined ? {} : { reason: restart.outcome.reason })
        }
    const outcomeWords = asResult === null
        ? null
        : restartResultWords(t, asResult, () => props.machineName)
            ?? t(`settings.machines.restartAll.status.${asResult.status}`)

    return (
        <ConfirmDialog
            isOpen={restart.stage !== 'idle'}
            onClose={restart.dismiss}
            title={t('dialog.sessionRestart.title')}
            description={t('dialog.sessionRestart.description', { name: props.sessionName })}
            confirmLabel={t('dialog.sessionRestart.confirm')}
            confirmingLabel={t('dialog.sessionRestart.confirming')}
            isPending={restart.stage === 'starting'}
            isConfirmDisabled={restart.busy}
            keepOpenAfterConfirm
            destructive
            onConfirm={restart.start}
        >
            {restart.busy ? (
                <p className="text-sm leading-snug text-[var(--app-hint)]">
                    {t('dialog.sessionRestart.busy')}
                </p>
            ) : null}
            {restart.error ? (
                <p role="alert" className="text-sm leading-snug text-red-600 dark:text-red-400">
                    {restartErrorText(t, restart.error)}
                </p>
            ) : null}
            {outcomeWords ? (
                <p
                    role="status"
                    className={`text-sm leading-snug ${asResult?.status === 'failed'
                        ? 'text-red-600 dark:text-red-400'
                        : asResult?.status === 'restarted'
                            ? 'text-emerald-700 dark:text-emerald-400'
                            : 'text-[var(--app-hint)]'}`}
                >
                    {outcomeWords}
                </p>
            ) : null}
        </ConfirmDialog>
    )
}
