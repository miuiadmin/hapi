import { useState } from 'react'
import { apiErrorMessage, type SessionRestartRunResult } from '@/api/client'
import { Button } from '@/components/ui/button'
import { ConfirmDialog } from '@/components/ui/ConfirmDialog'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import type { SessionRestartAll } from '@/hooks/useSessionRestartAll'
import { useTranslation } from '@/lib/use-translation'

type Translate = (key: string, params?: Record<string, string | number>) => string

/**
 * The hub's codes for a session left alone, in the page's language. A code the
 * page has no words for is said in the hub's own words (or as the code), which
 * is still the reason, where a made-up one would not be.
 */
const SKIP_WORDS: Record<string, string> = {
    archived: 'settings.machines.restartAll.skip.archived',
    busy_turn: 'settings.machines.restartAll.skip.busy_turn',
    machine_offline: 'settings.machines.restartAll.skip.machine_offline',
    not_dsh: 'settings.machines.restartAll.skip.not_dsh',
    not_runner_started: 'settings.machines.restartAll.skip.not_runner_started',
    not_running: 'settings.machines.restartAll.skip.not_running',
    runner_not_on_installed_build: 'settings.machines.restartAll.skip.runner_not_on_installed_build',
    session_job_running: 'settings.machines.restartAll.skip.session_job_running',
    stop_in_flight: 'settings.machines.restartAll.skip.stop_in_flight',
    pty: 'settings.machines.restartAll.skip.pty',
    shared_process: 'settings.machines.restartAll.skip.shared_process',
    no_resume_target: 'settings.machines.restartAll.skip.no_resume_target',
    agent_request_pending: 'settings.machines.restartAll.skip.agent_request_pending',
    derived_tool_work: 'settings.machines.restartAll.skip.derived_tool_work',
    history_action_in_flight: 'settings.machines.restartAll.skip.history_action_in_flight',
    archived_fork_pending: 'settings.machines.restartAll.skip.archived_fork_pending',
    opencode_rewind_pending: 'settings.machines.restartAll.skip.opencode_rewind_pending',
    runner_build_changed: 'settings.machines.restartAll.skip.runner_build_changed',
    over_cap: 'settings.machines.restartAll.skip.over_cap',
    not_idle: 'settings.machines.restartAll.skip.not_idle'
}

/**
 * The hub's code of a session left alone: the code it gave when it ran the
 * restart, or — for a session the plan left alone before the run started — the
 * gate it named as the reason, which is the same word.
 */
function gateOf(result: SessionRestartRunResult): string | undefined {
    return result.code ?? result.reason
}

/**
 * What a row of the run says under its session's name: why it was left alone,
 * or what went wrong. `permission_needed` is not a failure and is not said as
 * one — nothing is broken; this machine has not been told yet that the hub may
 * touch the session's files, and one allowed window on it settles that for all
 * of them.
 */
export function restartResultWords(
    t: Translate,
    result: SessionRestartRunResult,
    machineName: (machineId: string) => string | undefined
): string | null {
    const gate = gateOf(result)
    if (gate === 'permission_needed') {
        return t('settings.machines.restartAll.skip.permission_needed', {
            machine: machineName(result.machineId) ?? result.machineId
        })
    }
    if (result.status === 'skipped') {
        const key = gate ? SKIP_WORDS[gate] : undefined
        if (key) return t(key)
        return result.reason ?? result.code ?? t('settings.machines.restartAll.skip.other')
    }
    if (result.status === 'failed') return result.reason ?? result.code ?? null
    return null
}

function statusClass(result: SessionRestartRunResult): string {
    if (gateOf(result) === 'permission_needed') return 'text-[var(--app-hint)]'
    if (result.status === 'failed') return 'text-red-600 dark:text-red-400'
    if (result.status === 'restarted') return 'text-emerald-700 dark:text-emerald-400'
    return 'text-[var(--app-hint)]'
}

/** The session the run is on now: the one whose process is being ended or opened again. */
function currentResult(run: SessionRestartAll['run']): SessionRestartRunResult | null {
    return run?.results.find((result) => result.status === 'ending' || result.status === 'resuming') ?? null
}

/**
 * "Restart all sessions": one confirm that says how many sessions it takes and
 * that a turn in flight goes with them, then the run itself, session by
 * session, until it ends. The hub does the restarting; this only asks how it
 * goes and offers the two things a page can do about it — cancel the rest, or
 * ask again for what failed.
 */
export function RestartSessionsDialog(props: {
    restart: SessionRestartAll
    /** How many sessions this ask would restart: the page's online ones, or one machine's. */
    onlineCount: number
    machineName?: (machineId: string) => string | undefined
    sessionName?: (sessionId: string) => string | undefined
}) {
    const { t } = useTranslation()
    const { restart } = props
    const [cancelling, setCancelling] = useState(false)
    const [interruptBusy, setInterruptBusy] = useState(false)
    const machineName = props.machineName ?? (() => undefined)
    const sessionName = (sessionId: string) => props.sessionName?.(sessionId) ?? sessionId.slice(0, 8)

    const confirming = restart.stage === 'confirm' || restart.stage === 'starting'

    const progressLine = (() => {
        const run = restart.run
        if (!run) return t('settings.machines.restartAll.starting')
        const current = currentResult(run)
        if (!current) return t('settings.machines.restartAll.progressCount', { done: run.done, total: run.total })
        return t('settings.machines.restartAll.progress', {
            done: run.done,
            total: run.total,
            name: sessionName(current.sessionId)
        })
    })()

    return (
        <>
            <ConfirmDialog
                isOpen={confirming}
                onClose={restart.dismiss}
                title={t('settings.machines.restartAll.title')}
                description={t('settings.machines.restartAll.description', { count: props.onlineCount })}
                confirmLabel={t('settings.machines.restartAll.confirm')}
                confirmingLabel={t('settings.machines.restartAll.confirming')}
                isPending={restart.stage === 'starting'}
                keepOpenAfterConfirm
                destructive
                onConfirm={() => restart.start({ includeBusy: interruptBusy })}
            >
                <label className="flex items-start gap-2 text-sm text-[var(--app-fg)]">
                    <input
                        type="checkbox"
                        className="mt-0.5"
                        checked={interruptBusy}
                        onChange={(event) => setInterruptBusy(event.target.checked)}
                    />
                    <span>{t('settings.machines.restartAll.interruptBusy')}</span>
                </label>
            </ConfirmDialog>

            <Dialog
                open={!confirming && restart.stage !== 'idle'}
                onOpenChange={(open) => {
                    if (!open) restart.dismiss()
                }}
            >
                <DialogContent className="max-w-md">
                    <DialogHeader>
                        <DialogTitle>{t('settings.machines.restartAll.progressTitle')}</DialogTitle>
                        <DialogDescription className="mt-1">
                            <span role="status" aria-live="polite">{progressLine}</span>
                        </DialogDescription>
                    </DialogHeader>

                    <div className="mt-3 max-h-64 overflow-y-auto">
                        {(restart.run?.results ?? []).map((result) => {
                            const detail = restartResultWords(t, result, machineName)
                            return (
                                <div
                                    key={result.sessionId}
                                    data-testid="restart-session-row"
                                    className="flex items-start justify-between gap-3 px-2 py-1.5"
                                >
                                    <div className="min-w-0">
                                        <div className="truncate text-sm text-[var(--app-fg)]">{sessionName(result.sessionId)}</div>
                                        {detail ? (
                                            <div className={`mt-0.5 text-xs leading-snug ${statusClass(result)}`}>{detail}</div>
                                        ) : null}
                                    </div>
                                    <span className={`shrink-0 text-xs ${statusClass(result)}`}>
                                        {t(`settings.machines.restartAll.status.${result.status}`)}
                                    </span>
                                </div>
                            )
                        })}
                    </div>

                    {restart.stage === 'cancelled' ? (
                        <div role="status" className="mt-2 text-xs leading-snug text-[var(--app-hint)]">
                            {t('settings.machines.restartAll.cancelledNote')}
                        </div>
                    ) : null}

                    {restart.error ? (
                        <div role="alert" className="mt-2 text-sm leading-snug text-red-600 dark:text-red-400">
                            {apiErrorMessage(restart.error, t('settings.machines.restartAll.error'))}
                        </div>
                    ) : null}

                    <div className="mt-4 flex justify-end gap-2">
                        {restart.stage === 'running' ? (
                            <Button
                                type="button"
                                variant="secondary"
                                disabled={cancelling}
                                onClick={() => {
                                    setCancelling(true)
                                    void restart.cancel().finally(() => setCancelling(false))
                                }}
                            >
                                {t(cancelling ? 'settings.machines.restartAll.cancelling' : 'settings.machines.restartAll.cancel')}
                            </Button>
                        ) : null}
                        {restart.stage !== 'running' && restart.failed.length > 0 ? (
                            <Button type="button" variant="outline" onClick={() => void restart.retryFailed()}>
                                {t('settings.machines.restartAll.retryFailed', { count: restart.failed.length })}
                            </Button>
                        ) : null}
                        {restart.stage !== 'running' ? (
                            <Button type="button" variant="secondary" onClick={restart.dismiss}>
                                {t('button.close')}
                            </Button>
                        ) : null}
                    </div>
                </DialogContent>
            </Dialog>
        </>
    )
}
