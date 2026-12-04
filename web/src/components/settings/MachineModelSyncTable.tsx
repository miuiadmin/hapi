import type {
    AgentModelConfigFlavor,
    AgentModelConfigMachineStatus,
    MachineModelConfigSyncState,
} from '@hapi/protocol/agentModelConfig'
import { useTranslation } from '@/lib/use-translation'
import { keyList, stateLabel } from './agentModelConfigLabels'

const FLAVORS: readonly AgentModelConfigFlavor[] = ['claude', 'dsh']

const PRIMARY_BUTTON_CLASS = 'rounded-lg bg-[var(--app-button)] px-3 py-1.5 text-sm font-medium text-[var(--app-button-text)] disabled:opacity-50'
const SECONDARY_BUTTON_CLASS = 'rounded-lg border border-[var(--app-border)] px-3 py-1.5 text-sm font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)] disabled:opacity-50'
const HINT_CLASS = 'text-[var(--app-hint)]'
const ERROR_CLASS = 'text-red-600 dark:text-red-400'
const ATTENTION_CLASS = 'text-amber-600 dark:text-amber-400'

/** Problem states read in amber, a failed one in red; the rest keep the quiet colour. */
export function modelConfigStateClass(state: MachineModelConfigSyncState): string {
    if (state === 'error') return ERROR_CLASS
    if (state === 'drifted' || state === 'conflict' || state === 'unsupported') return ATTENTION_CLASS
    return HINT_CLASS
}

function MachineRow(props: {
    machine: AgentModelConfigMachineStatus
    busy: boolean
    error: string | null
    onReapply: () => void
    onInspect: () => void
    onAddOverride: () => void
}) {
    const { t } = useTranslation()
    const { machine } = props
    const claude = machine.flavors.claude
    // When the endpoint and the API token were swapped together (a preset
    // switch in another tool), pushing the hub endpoint back would leave a
    // mismatched pair. The token is not hub-managed, so only the keys are listed.
    const credentialChanged = claude?.credentialChanged === true
    const canReach = machine.online && machine.capable && machine.state !== 'pending'
    // An unsupported machine cannot be helped by pushing again; a failed one can.
    const reapplyable = machine.state === 'drifted' || machine.state === 'conflict' || machine.state === 'error'
    const subtitle = [
        machine.host ?? machine.platform ?? null,
        machine.appliedRevision !== null
            ? machine.targetRevision !== null && machine.appliedRevision !== machine.targetRevision
                ? t('settings.models.appliedBehind', { applied: machine.appliedRevision, target: machine.targetRevision })
                : t('settings.models.appliedRevision', { revision: machine.appliedRevision })
            : null,
    ].filter(Boolean).join(' · ')

    return (
        <div className="px-3 py-3">
            <div className="flex min-h-9 items-start justify-between gap-3">
                <div className="min-w-0 flex-1">
                    <div className="truncate text-sm font-medium text-[var(--app-fg)]">{machine.name}</div>
                    {subtitle ? <div className={`mt-0.5 truncate text-xs leading-snug ${HINT_CLASS}`}>{subtitle}</div> : null}
                </div>
                <div className="flex shrink-0 flex-wrap items-center justify-end gap-2">
                    <span className={`text-sm ${modelConfigStateClass(machine.state)}`}>{stateLabel(t, machine.state)}</span>
                    {reapplyable ? (
                        <button
                            type="button"
                            onClick={props.onReapply}
                            disabled={!canReach || credentialChanged || props.busy}
                            className={PRIMARY_BUTTON_CLASS}
                        >
                            {props.busy ? t('settings.models.reapplying') : t('settings.models.reapply')}
                        </button>
                    ) : null}
                </div>
            </div>
            {FLAVORS.map((flavor) => {
                const report = machine.flavors[flavor]
                if (!report) return null
                const details: string[] = []
                if (report.driftedKeys?.length) details.push(t('settings.models.driftedKeys', { keys: keyList(t, report.driftedKeys) }))
                if (report.envConflicts?.length) details.push(t('settings.models.envConflicts', { keys: keyList(t, report.envConflicts) }))
                if (report.note || report.error) details.push((report.note || report.error) as string)
                return (
                    <div key={flavor} className={`mt-1 text-xs leading-snug ${HINT_CLASS}`}>
                        <span className="font-medium text-[var(--app-fg)]">{t(`settings.models.flavor.${flavor}`)}</span>
                        <span> · </span>
                        <span className={modelConfigStateClass(report.state)}>{stateLabel(t, report.state)}</span>
                        {details.length > 0 ? <span> — {details.join(' · ')}</span> : null}
                    </div>
                )
            })}
            {claude?.credentialChanged ? (
                <div className={`mt-1 text-xs leading-snug ${HINT_CLASS}`}>{t('settings.models.credentialChangedHint')}</div>
            ) : null}
            {machine.lastError ? <div className={`mt-1 text-xs leading-snug ${ERROR_CLASS}`}>{machine.lastError}</div> : null}
            {props.error ? <div role="alert" className={`mt-1 text-xs leading-snug ${ERROR_CLASS}`}>{props.error}</div> : null}
            {machine.online && machine.capable ? (
                <div className="mt-2 flex flex-wrap gap-2">
                    <button
                        type="button"
                        onClick={props.onInspect}
                        disabled={props.busy}
                        className={SECONDARY_BUTTON_CLASS}
                    >
                        {t('settings.models.inspect')}
                    </button>
                    <button
                        type="button"
                        onClick={props.onAddOverride}
                        disabled={props.busy}
                        className={SECONDARY_BUTTON_CLASS}
                    >
                        {t('settings.models.overridesEdit')}
                    </button>
                </div>
            ) : null}
        </div>
    )
}

/** Per machine: what it has applied, what differs, and the ways to act on it. */
export function MachineModelSyncTable(props: {
    machines: AgentModelConfigMachineStatus[]
    busyMachineId: string | null
    reapplyError: { machineId: string; message: string } | null
    onReapply: (machineId: string) => void
    onInspect: (machineId: string) => void
    onAddOverride: (machineId: string) => void
}) {
    const { t } = useTranslation()
    return (
        <section>
            <h2 className="mb-2 text-base font-semibold text-[var(--app-fg)]">{t('settings.models.machinesSection')}</h2>
            <div className="overflow-hidden rounded-xl border border-[var(--app-border)] bg-[var(--app-bg)] shadow-sm divide-y divide-[var(--app-divider)]">
                {props.machines.length === 0 ? (
                    <div className={`px-3 py-3 text-sm ${HINT_CLASS}`}>{t('settings.models.machinesEmpty')}</div>
                ) : (
                    props.machines.map((machine) => (
                        <MachineRow
                            key={machine.machineId}
                            machine={machine}
                            busy={props.busyMachineId === machine.machineId}
                            error={props.reapplyError?.machineId === machine.machineId ? props.reapplyError.message : null}
                            onReapply={() => props.onReapply(machine.machineId)}
                            onInspect={() => props.onInspect(machine.machineId)}
                            onAddOverride={() => props.onAddOverride(machine.machineId)}
                        />
                    ))
                )}
            </div>
        </section>
    )
}
