import type { AttachedJob } from '@hapi/protocol'
import { parseAttachedJob } from '@/lib/protocolLite'
import { ApiError, apiErrorMessage } from '@/api/client'
import { useIsMutating } from '@tanstack/react-query'
import { ConfirmDialog } from '@/components/ui/ConfirmDialog'
import { sessionArchiveMutationKey } from '@/hooks/mutations/useSessionActions'
import { isAttachedJobDeleteConflict } from '@/lib/deleteSessionError'
import { useTranslation } from '@/lib/use-translation'

type DeleteSessionDialogProps = {
    isOpen: boolean
    sessionId: string
    onClose: () => void
    description: string
    onConfirm: () => Promise<void>
    isPending: boolean
}

/** The 409 body as far as it can be read; a malformed one is treated as empty. */
function conflictBody(error: ApiError): Record<string, unknown> {
    try {
        const parsed: unknown = JSON.parse(error.body ?? '{}')
        return parsed !== null && typeof parsed === 'object' ? parsed as Record<string, unknown> : {}
    } catch {
        return {}
    }
}

/**
 * Confirm a session delete, and say the truth when the hub refuses.
 *
 * `DELETE /sessions/:id` answers `409 attached_job_running` while a *live* meter
 * holds the session (`code` + `job`). A `running` row whose heartbeat stopped is
 * not a reason to refuse: the hub cascades it, so this dialog never warns about
 * one and never sweeps one first (2026-12-11 audit, A).
 *
 * The refusal carries no `canClearStale`: the row it names is live by the read
 * that produced it, so "you may clear that stale record and retry" was a branch no
 * hub can reach (2026-12-11 audit, B). Nothing is cleared from a delete flow here —
 * the leftover question ("does this session have a stale record at all?") is
 * `GET /sessions/:id/jobs`'s `primaryState`, and the restart dialog is where a
 * record the plan named is offered for removal. So a refusal only names the meter
 * the operator has to let finish.
 */
export function DeleteSessionDialog(props: DeleteSessionDialogProps) {
    // Closed dialogs (including the header's always-mounted wrapper) must not
    // subscribe to every mutation-cache notification across the session list.
    return props.isOpen ? <OpenDeleteSessionDialog key={props.sessionId} {...props} /> : null
}

function OpenDeleteSessionDialog(props: DeleteSessionDialogProps) {
    const { t } = useTranslation()
    // A row may remount, or the archive may originate in another view. Observe
    // shared progress only while this dialog needs to gate deletion.
    const isArchiving = useIsMutating({ mutationKey: sessionArchiveMutationKey(props.sessionId), exact: true }) > 0
    const confirmDelete = async () => {
        try {
            await props.onConfirm()
            props.onClose()
        } catch (error) {
            // The hub names what got in the way: `attached_job_running` with the job.
            // Say which job it is instead of a generic failure.
            const conflictError = error instanceof ApiError && error.status === 409
                && (error.code === 'attached_job_running' || isAttachedJobDeleteConflict(error))
            if (conflictError) {
                const job: AttachedJob | null = parseAttachedJob(conflictBody(error).job)
                if (job) throw new Error(t('dialog.delete.liveMeter', { job: job.label }))
                throw new Error(t('dialog.delete.attachedJobConflict'))
            }
            throw new Error(apiErrorMessage(error, t('dialog.error.default')))
        }
    }
    return (
        <ConfirmDialog
            isOpen={props.isOpen}
            onClose={props.onClose}
            title={t('dialog.delete.title')}
            description={isArchiving ? t('dialog.delete.waitingForArchiveDescription') : props.description}
            confirmLabel={t(isArchiving ? 'dialog.delete.waitingForArchive' : 'dialog.delete.confirm')}
            confirmingLabel={t('dialog.delete.confirming')}
            onConfirm={confirmDelete}
            keepOpenAfterConfirm
            isPending={props.isPending && !isArchiving}
            isConfirmDisabled={isArchiving}
            destructive
            centerTitle
        />
    )
}
