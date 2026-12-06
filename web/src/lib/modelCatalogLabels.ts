import { ApiError, apiErrorMessage } from '@/api/client'

type Translate = (key: string, params?: Record<string, string | number>) => string

/**
 * Turns a hub reachability / unavailability reason code into plain words for
 * the model picker rows: a refused key, a machine that cannot connect, the
 * machine that holds the gateway's key being away, and anything else as a
 * model this machine cannot use.
 */
export function formatModelUnavailableReason(t: Translate, reasonCode?: string): string {
    if (reasonCode === 'http-401' || reasonCode === 'http-403') {
        return t('modelCatalog.reason.badKey')
    }
    if (reasonCode === 'network' || reasonCode === 'timeout') {
        return t('modelCatalog.reason.unreachable')
    }
    // The gateway's key is on another machine, and no machine that holds one is connected.
    if (reasonCode === 'machine-offline') {
        return t('modelCatalog.reason.machineOffline')
    }
    // A machine that holds the key is connected, but its hapi is of a build that cannot make the call.
    if (reasonCode === 'machine-old-runner') {
        return t('modelCatalog.reason.machineOldRunner')
    }
    // Resumed from a terminal on the machine: its process started without a launch plan, so it cannot call another gateway through the hub.
    if (reasonCode === 'session-started-locally') {
        return t('modelCatalog.reason.startedLocally')
    }
    // Ticked by the owner, so it is listed, but the gateway did not offer it the last time it was read.
    if (reasonCode === 'model-missing') {
        return t('modelCatalog.reason.modelMissing')
    }
    return t('modelCatalog.reason.unavailable')
}

/**
 * Shorter reason text for per-machine chips next to a model row, where the
 * machine name already sits beside the chip.
 */
export function formatChipUnavailableReason(t: Translate, reasonCode?: string): string {
    if (reasonCode === 'http-401' || reasonCode === 'http-403') {
        return t('modelCatalog.chip.badKey')
    }
    if (reasonCode === 'network' || reasonCode === 'timeout') {
        return t('modelCatalog.chip.unreachable')
    }
    if (reasonCode === 'no-key') {
        return t('modelCatalog.chip.noKey')
    }
    if (reasonCode === 'machine-offline') {
        return t('modelCatalog.chip.machineOffline')
    }
    if (reasonCode === 'machine-old-runner') {
        return t('modelCatalog.chip.machineOldRunner')
    }
    return t('modelCatalog.chip.unavailable')
}

/** The hub's code of a refused model switch: `POST /sessions/:id/model` answers 409 with it and a `reasonCode`. */
const MODEL_UNAVAILABLE_CODE = 'model_unavailable'

/**
 * Why the hub refused to switch the session to a model, in the page's words;
 * null when the error is not that refusal (the caller says its own words then).
 */
export function modelSwitchRefusalMessage(t: Translate, error: unknown): string | null {
    if (!(error instanceof ApiError) || error.code !== MODEL_UNAVAILABLE_CODE) {
        return null
    }
    let reasonCode: unknown
    try {
        reasonCode = (JSON.parse(error.body ?? '') as { reasonCode?: unknown }).reasonCode
    } catch {
        reasonCode = undefined
    }
    if (reasonCode === 'session-started-before-catalog') {
        return t('modelCatalog.reason.startedBeforeCatalog')
    }
    return formatModelUnavailableReason(t, typeof reasonCode === 'string' ? reasonCode : undefined)
}

/** The hub's code of a refused change of the list. */
const NAME_TAKEN_CODE = 'name-taken'

/**
 * Why the hub refused a change of the list, in the page's words when the page
 * has words for that refusal (a gateway given the name of another); the hub's
 * own sentence for the rest, never the HTTP status line.
 */
export function catalogChangeErrorMessage(t: Translate, error: unknown, fallback: string): string {
    if (error instanceof ApiError && error.code === NAME_TAKEN_CODE) {
        return t('modelCatalog.error.nameTaken')
    }
    return apiErrorMessage(error, fallback)
}
