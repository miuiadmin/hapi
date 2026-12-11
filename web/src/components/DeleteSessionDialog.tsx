import { useState } from 'react'
import type { AttachedJob } from '@hapi/protocol'
import { parseAttachedJob } from '@/lib/protocolLite'
import { ApiError, apiErrorMessage, type ApiClient } from '@/api/client'
import { useIsMutating } from '@tanstack/react-query'
import { ConfirmDialog } from '@/components/ui/ConfirmDialog'
import { sessionArchiveMutationKey } from '@/hooks/mutations/useSessionActions'
import { isAttachedJobDeleteConflict } from '@/lib/deleteSessionError'
import { useTranslation } from '@/lib/use-translation'

type DeleteSessionDialogProps = {
    isOpen: boolean
    api?: ApiClient | null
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
    const [blockedJob, setBlockedJob] = useState<AttachedJob | null>(null)
    const [jobChanged, setJobChanged] = useState(false)
    const [clearing, setClearing] = useState(false)
    const api = props.api
    if (blockedJob && api) {
        return <ConfirmDialog key="clear" isOpen onClose={props.onClose} title={t('dialog.delete.clearMeter')}
            description={t('dialog.delete.clearMeterDetail', { job: blockedJob.label })}
            confirmLabel={t('dialog.delete.clearMeter')} confirmingLabel={t('dialog.delete.clearMeter')}
            isPending={clearing || isArchiving || props.isPending} destructive keepOpenAfterConfirm
            onConfirm={async () => {
                setClearing(true)
                try {
                    await api.clearStaleSessionJob(props.sessionId, blockedJob)
                } catch (error) {
                    if (!(error instanceof ApiError) || error.code !== 'job_changed') throw error
                    setJobChanged(true)
                } finally { setClearing(false) }
                setBlockedJob(null)
            }} />
    }
    const confirmDelete = async () => {
        setJobChanged(false)
        try {
            await props.onConfirm()
            props.onClose()
        } catch (error) {
            // The hub names what got in the way: `attached_job_running` with the
            // job and whether its record is a zombie that can be removed. Clear
            // what can be cleared; for a live meter, say which job it is.
            const conflictError = error instanceof ApiError && error.status === 409
                && (error.code === 'attached_job_running' || isAttachedJobDeleteConflict(error))
            if (conflictError) {
                const conflict = conflictBody(error)
                const job = parseAttachedJob(conflict.job)
                if (job) {
                    if (conflict.canClearStale === true && props.api) { setBlockedJob(job); return }
                    throw new Error(t('dialog.delete.liveMeter', { job: job.label }))
                }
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
            description={isArchiving ? t('dialog.delete.waitingForArchiveDescription')
                : jobChanged ? t('dialog.delete.jobChanged') : props.description}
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
