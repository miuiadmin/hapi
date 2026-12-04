import type {
    AgentModelConfigFlavor,
    AgentModelFlavorApplyResult,
    ClaudeModelConfig,
    DshModelConfig,
    DshModelEntry,
    InspectAgentModelConfigResponse,
    PreviewAgentModelConfigMachine,
    PreviewAgentModelConfigResponse,
} from '@hapi/protocol/agentModelConfig'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Button } from '@/components/ui/button'
import { useTranslation } from '@/lib/use-translation'
import { keyList, stateLabel } from './agentModelConfigLabels'

const FLAVORS: readonly AgentModelConfigFlavor[] = ['claude', 'dsh']
const HINT_CLASS = 'text-[var(--app-hint)]'
const ERROR_CLASS = 'text-red-600 dark:text-red-400'
const ATTENTION_CLASS = 'text-amber-600 dark:text-amber-400'
const CARD_CLASS = 'rounded-lg border border-[var(--app-border)] p-3'

function definedOnly(record: Record<string, string | undefined>): Record<string, string> {
    return Object.fromEntries(Object.entries(record).filter((entry): entry is [string, string] => typeof entry[1] === 'string' && entry[1].length > 0))
}

/**
 * The hub configuration that would leave this machine as it is: what it holds
 * now, without the hub's overlay where one is active.
 */
export function suggestedFromInspected(result: InspectAgentModelConfigResponse | null): { claude?: ClaudeModelConfig; dsh?: DshModelConfig } {
    if (!result) return {}
    const suggested: { claude?: ClaudeModelConfig; dsh?: DshModelConfig } = {}

    const claude = result.claude
    if (claude?.exists) {
        const env = claude.managedEnv
        const aliases: NonNullable<ClaudeModelConfig['aliases']> = {}
        for (const family of ['opus', 'sonnet', 'haiku', 'fable'] as const) {
            const model = env[`ANTHROPIC_DEFAULT_${family.toUpperCase()}_MODEL`]
            const name = env[`ANTHROPIC_DEFAULT_${family.toUpperCase()}_MODEL_NAME`]
            if (model || name) aliases[family] = definedOnly({ model, name })
        }
        const config = definedOnly({
            baseUrl: env.ANTHROPIC_BASE_URL,
            model: env.ANTHROPIC_MODEL,
            subagentModel: env.CLAUDE_CODE_SUBAGENT_MODEL,
        })
        if (Object.keys(config).length > 0 || Object.keys(aliases).length > 0) {
            suggested.claude = { ...config, ...(Object.keys(aliases).length > 0 ? { aliases } : {}) }
        }
    }

    const dsh = result.dsh
    // With an overlay active the machine's own values were read even when dsh
    // could not be asked what is in effect (a broken overlay), so they can still be taken.
    if (dsh?.supported && (!dsh.error || dsh.overlayActive)) {
        const models: DshModelEntry[] = (dsh.overlayActive ? dsh.ownModels : dsh.models)
            .filter((entry) => entry.id)
            .map((entry) => {
                const { unknown, ...rest } = entry
                const flat: Record<string, unknown> = { ...rest, ...unknown }
                for (const key of Object.keys(flat)) {
                    if (flat[key] === undefined) delete flat[key]
                }
                return flat as DshModelEntry
            })
        const baseUrl = (dsh.overlayActive ? dsh.ownBaseURL : dsh.baseURL) ?? dsh.envBaseUrl ?? undefined
        const defaultModel = (dsh.overlayActive ? dsh.ownModel : dsh.model) ?? undefined
        if (baseUrl || defaultModel || models.length > 0) {
            suggested.dsh = {
                ...(baseUrl ? { baseUrl } : {}),
                ...(defaultModel ? { defaultModel } : {}),
                ...(models.length > 0 ? { models } : {}),
            }
        }
    }
    return suggested
}

function ChangedFlavors(props: { flavors: Partial<Record<AgentModelConfigFlavor, AgentModelFlavorApplyResult>> }) {
    const { t } = useTranslation()
    return (
        <>
            {FLAVORS.map((flavor) => {
                const result = props.flavors[flavor]
                if (!result) return null
                const changed = result.changedKeys.length > 0
                return (
                    <div key={flavor} className={`mt-1 text-xs leading-snug ${HINT_CLASS}`}>
                        <span className="font-medium text-[var(--app-fg)]">{t(`settings.models.flavor.${flavor}`)}</span>
                        <span> · </span>
                        {result.state === 'unsupported' ? (
                            <span className={ATTENTION_CLASS}>{stateLabel(t, result.state)}</span>
                        ) : changed ? (
                            <span className={result.state === 'error' ? ERROR_CLASS : ATTENTION_CLASS}>{keyList(t, result.changedKeys)}</span>
                        ) : (
                            <span>{t('settings.models.previewNoChange')}</span>
                        )}
                        {result.note || result.error ? <span> — {(result.note || result.error) as string}</span> : null}
                    </div>
                )
            })}
        </>
    )
}

function outcomeClass(outcome: PreviewAgentModelConfigMachine['outcome']): string {
    if (outcome === 'error') return ERROR_CLASS
    if (outcome === 'needs-upgrade' || outcome === 'offline') return ATTENTION_CLASS
    return ''
}

/** Asks "save?" and shows, per machine, what the save would change there. */
export function PreviewAgentModelConfigDialog(props: {
    isOpen: boolean
    loading: boolean
    error: string | null
    result: PreviewAgentModelConfigResponse | null
    confirming: boolean
    onClose: () => void
    onConfirm: () => void
}) {
    const { t } = useTranslation()
    const { result } = props
    const previewed = result?.machines.filter((machine) => machine.outcome === 'previewed') ?? []
    const nothingChanges = previewed.length > 0
        && previewed.every((machine) => FLAVORS.every((flavor) => {
            const flavorResult = machine.flavors[flavor]
            return !flavorResult || flavorResult.changedKeys.length === 0
        }))
    const canConfirm = !props.loading && !props.error && result !== null && !props.confirming

    return (
        <Dialog open={props.isOpen} onOpenChange={(open) => !open && props.onClose()}>
            <DialogContent className="flex max-h-[85vh] flex-col sm:max-w-xl" data-testid="agent-model-config-preview">
                <DialogHeader className="pr-10">
                    <DialogTitle>{t('settings.models.previewTitle')}</DialogTitle>
                    <DialogDescription className={`text-sm leading-snug ${HINT_CLASS}`}>
                        {t('settings.models.previewDescription')}
                    </DialogDescription>
                </DialogHeader>
                <div className="mt-3 min-h-0 flex-1 space-y-2 overflow-y-auto">
                    {props.loading ? <div className={`text-sm ${HINT_CLASS}`}>{t('settings.models.previewLoading')}</div> : null}
                    {props.error ? (
                        <div role="alert" className={`text-sm ${ERROR_CLASS}`}>{t('settings.models.previewFailed')} · {props.error}</div>
                    ) : null}
                    {result?.machines.map((machine) => (
                        <div key={machine.machineId} className={CARD_CLASS} data-testid={`agent-model-config-preview-${machine.machineId}`}>
                            <div className="flex items-start justify-between gap-3">
                                <span className="min-w-0 break-all text-sm font-medium text-[var(--app-fg)]">{machine.name}</span>
                                <span className={`shrink-0 text-xs ${outcomeClass(machine.outcome) || HINT_CLASS}`}>
                                    {t(`settings.models.outcome.${machine.outcome}`)}
                                </span>
                            </div>
                            <ChangedFlavors flavors={machine.flavors} />
                            {machine.error ? <div role="alert" className={`mt-1 text-xs ${ERROR_CLASS}`}>{machine.error}</div> : null}
                        </div>
                    ))}
                    {result && nothingChanges ? (
                        <div className={`text-sm ${HINT_CLASS}`}>{t('settings.models.previewNothing')}</div>
                    ) : null}
                </div>
                <div className="mt-3 flex justify-end gap-2">
                    <Button type="button" variant="outline" disabled={props.confirming} onClick={props.onClose}>
                        {t('settings.models.previewCancel')}
                    </Button>
                    <Button type="button" disabled={!canConfirm} onClick={props.onConfirm}>
                        {props.confirming ? t('settings.models.saving') : t('settings.models.previewConfirm')}
                    </Button>
                </div>
            </DialogContent>
        </Dialog>
    )
}

function ClaudeInspected(props: { inspected: NonNullable<InspectAgentModelConfigResponse['claude']> }) {
    const { t } = useTranslation()
    const { inspected } = props
    const entries = Object.entries(inspected.managedEnv)
    return (
        <div className={CARD_CLASS} data-testid="agent-model-config-inspect-claude">
            <div className="text-sm font-medium text-[var(--app-fg)]">{t('settings.models.flavor.claude')}</div>
            <div className={`mt-0.5 break-all text-xs leading-snug ${HINT_CLASS}`}>{inspected.filePath}</div>
            {inspected.error ? <div role="alert" className={`mt-1 text-xs ${ERROR_CLASS}`}>{inspected.error}</div> : null}
            {!inspected.error && !inspected.exists ? <div className={`mt-1 text-xs ${HINT_CLASS}`}>{t('settings.models.inspectClaudeMissing')}</div> : null}
            {inspected.exists ? (
                <>
                    {entries.length === 0 ? <div className={`mt-1 text-xs ${HINT_CLASS}`}>{t('settings.models.inspectNoManaged')}</div> : null}
                    {entries.length > 0 ? (
                        <dl className="mt-2 space-y-1">
                            {entries.map(([key, value]) => (
                                <div key={key} className="grid grid-cols-[minmax(0,14rem)_minmax(0,1fr)] gap-x-3 gap-y-0.5 text-xs">
                                    <dt className="break-all text-[var(--app-hint)]">{key}</dt>
                                    <dd className="break-all text-[var(--app-fg)]">{value}</dd>
                                </div>
                            ))}
                        </dl>
                    ) : null}
                    <div className={`mt-2 text-xs ${HINT_CLASS}`}>
                        {inspected.credentialPresent ? t('settings.models.inspectTokenPresent') : t('settings.models.inspectTokenAbsent')}
                    </div>
                </>
            ) : null}
        </div>
    )
}

function DshValues(props: { title: string; dsh: NonNullable<InspectAgentModelConfigResponse['dsh']>; own: boolean }) {
    const { t } = useTranslation()
    const { dsh, own } = props
    const provider = own ? dsh.ownProvider : dsh.provider
    const model = own ? dsh.ownModel : dsh.model
    const baseUrl = own ? dsh.ownBaseURL : dsh.baseURL
    const models = own ? dsh.ownModels : dsh.models
    // When no configuration names the endpoint, dsh falls back to the one in the environment; say so.
    const endpoint = baseUrl
        ?? (dsh.envBaseUrl ? t('settings.models.dshBaseUrlFromEnv', { url: dsh.envBaseUrl }) : '—')
    const rows: Array<[string, string]> = [
        [t('settings.models.dshProvider'), provider ?? '—'],
        [t('settings.models.dshDefaultModel'), model ?? '—'],
        [t('settings.models.dshBaseUrl'), endpoint],
    ]
    return (
        <>
            <div className={`mt-2 text-xs font-medium text-[var(--app-fg)]`}>{props.title}</div>
            <dl className="mt-1 space-y-0.5">
                {rows.map(([label, value]) => (
                    <div key={label} className="grid grid-cols-[minmax(0,9rem)_minmax(0,1fr)] gap-x-3 text-xs">
                        <dt className="text-[var(--app-hint)]">{label}</dt>
                        <dd className="break-all text-[var(--app-fg)]">{value}</dd>
                    </div>
                ))}
                <div className="grid grid-cols-[minmax(0,9rem)_minmax(0,1fr)] gap-x-3 text-xs">
                    <dt className="text-[var(--app-hint)]">{t('settings.models.dshModelsTitle')}</dt>
                    <dd className="break-all text-[var(--app-fg)]">{models.length > 0 ? models.map((entry) => entry.id).join(', ') : '—'}</dd>
                </div>
            </dl>
        </>
    )
}

function DshInspected(props: { inspected: NonNullable<InspectAgentModelConfigResponse['dsh']> }) {
    const { t } = useTranslation()
    const { inspected } = props
    return (
        <div className={CARD_CLASS} data-testid="agent-model-config-inspect-dsh">
            <div className="text-sm font-medium text-[var(--app-fg)]">{t('settings.models.flavor.dsh')}</div>
            {inspected.error ? <div role="alert" className={`mt-1 text-xs ${ERROR_CLASS}`}>{inspected.error}</div> : null}
            {!inspected.supported ? (
                <div className={`mt-1 text-xs leading-snug ${ATTENTION_CLASS}`}>
                    {stateLabel(t, 'unsupported')}{inspected.note ? ` — ${inspected.note}` : ''}
                </div>
            ) : inspected.error ? null : (
                <>
                    <DshValues title={t('settings.models.inspectEffective')} dsh={inspected} own={false} />
                    {inspected.overlayActive ? <DshValues title={t('settings.models.inspectOwn')} dsh={inspected} own /> : null}
                    {inspected.uncarriableKeys.length > 0 ? (
                        <div className={`mt-2 text-xs leading-snug ${HINT_CLASS}`}>
                            {t('settings.models.inspectUncarriable', { keys: inspected.uncarriableKeys.join(', ') })}
                        </div>
                    ) : null}
                </>
            )}
        </div>
    )
}

/** What one machine holds now, with a way to take those values into the configuration. */
export function InspectAgentModelConfigDialog(props: {
    isOpen: boolean
    machineName: string | null
    loading: boolean
    error: string | null
    result: InspectAgentModelConfigResponse | null
    onClose: () => void
    onUseDefaults: (suggested: { claude?: ClaudeModelConfig; dsh?: DshModelConfig }) => void
    onUseOverride: (suggested: { claude?: ClaudeModelConfig; dsh?: DshModelConfig }) => void
}) {
    const { t } = useTranslation()
    const { result } = props
    const suggested = suggestedFromInspected(result)
    const canUse = Object.keys(suggested).length > 0

    return (
        <Dialog open={props.isOpen} onOpenChange={(open) => !open && props.onClose()}>
            <DialogContent className="flex max-h-[85vh] flex-col sm:max-w-xl" data-testid="agent-model-config-inspect">
                <DialogHeader className="pr-10">
                    <DialogTitle>{t('settings.models.inspectTitle', { name: props.machineName ?? '' })}</DialogTitle>
                    <DialogDescription className={`text-sm leading-snug ${HINT_CLASS}`}>{t('settings.models.inspectDescription')}</DialogDescription>
                </DialogHeader>
                <div className="mt-3 min-h-0 flex-1 space-y-2 overflow-y-auto">
                    {props.loading ? <div className={`text-sm ${HINT_CLASS}`}>{t('settings.models.inspecting')}</div> : null}
                    {props.error ? <div role="alert" className={`text-sm ${ERROR_CLASS}`}>{props.error}</div> : null}
                    {result?.claude ? <ClaudeInspected inspected={result.claude} /> : null}
                    {result?.dsh ? <DshInspected inspected={result.dsh} /> : null}
                </div>
                <div className="mt-3 flex flex-wrap justify-end gap-2">
                    <Button type="button" variant="outline" onClick={props.onClose}>{t('settings.models.previewCancel')}</Button>
                    <Button type="button" variant="secondary" disabled={!canUse} onClick={() => props.onUseOverride(suggested)}>
                        {t('settings.models.inspectUseOverride')}
                    </Button>
                    <Button type="button" disabled={!canUse} onClick={() => props.onUseDefaults(suggested)}>
                        {t('settings.models.inspectUseDefaults')}
                    </Button>
                </div>
            </DialogContent>
        </Dialog>
    )
}
