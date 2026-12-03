import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type {
    AgentModelConfigMachineStatus,
    AgentModelConfigStatusResponse,
    ClaudeModelConfig,
    UpdateAgentModelConfigRequest,
} from '@hapi/protocol/agentModelConfig'
import { CLAUDE_ALIAS_FAMILIES } from '@hapi/protocol/agentModelConfig'
import { useAppContext } from '@/lib/app-context'
import { queryKeys } from '@/lib/query-keys'
import { useTranslation } from '@/lib/use-translation'
import { SettingsFieldLabel, SettingsPageContent, SettingsSection } from '@/components/settings/SettingsPrimitives'

type AliasFamily = (typeof CLAUDE_ALIAS_FAMILIES)[number]

type ClaudeForm = {
    baseUrl: string
    model: string
    subagentModel: string
    aliases: Record<AliasFamily, { model: string; name: string }>
}

function emptyForm(): ClaudeForm {
    return {
        baseUrl: '',
        model: '',
        subagentModel: '',
        aliases: {
            opus: { model: '', name: '' },
            sonnet: { model: '', name: '' },
            haiku: { model: '', name: '' },
            fable: { model: '', name: '' },
        },
    }
}

function formFromConfig(config: AgentModelConfigStatusResponse['config']): ClaudeForm {
    const form = emptyForm()
    const claude: ClaudeModelConfig | undefined = config?.defaults.claude
    if (!claude) return form
    form.baseUrl = claude.baseUrl ?? ''
    form.model = claude.model ?? ''
    form.subagentModel = claude.subagentModel ?? ''
    for (const family of CLAUDE_ALIAS_FAMILIES) {
        form.aliases[family] = {
            model: claude.aliases?.[family]?.model ?? '',
            name: claude.aliases?.[family]?.name ?? '',
        }
    }
    return form
}

function formToRequest(
    form: ClaudeForm,
    current: AgentModelConfigStatusResponse['config']
): UpdateAgentModelConfigRequest {
    const aliases: NonNullable<ClaudeModelConfig['aliases']> = {}
    for (const family of CLAUDE_ALIAS_FAMILIES) {
        const entry = form.aliases[family]
        const model = entry.model.trim()
        const name = entry.name.trim()
        if (model || name) {
            aliases[family] = {
                ...(model ? { model } : {}),
                ...(name ? { name } : {}),
            }
        }
    }
    const baseUrl = form.baseUrl.trim()
    const model = form.model.trim()
    const subagentModel = form.subagentModel.trim()
    return {
        defaults: {
            claude: {
                ...(baseUrl ? { baseUrl } : {}),
                ...(model ? { model } : {}),
                ...(subagentModel ? { subagentModel } : {}),
                ...(Object.keys(aliases).length > 0 ? { aliases } : {}),
            },
        },
        // This page only edits the defaults; overrides set through the API are kept as they are.
        ...(current?.machineOverrides ? { machineOverrides: current.machineOverrides } : {}),
    }
}

const INPUT_CLASS = 'w-full rounded-lg border border-[var(--app-border)] bg-[var(--app-bg)] px-2 py-1.5 text-sm text-[var(--app-fg)] outline-none focus:border-[var(--app-link)] disabled:opacity-60'

function TextField(props: {
    label: string
    value: string
    placeholder?: string
    disabled?: boolean
    onChange: (value: string) => void
}) {
    return (
        <label className="block">
            <SettingsFieldLabel>{props.label}</SettingsFieldLabel>
            <input
                type="text"
                value={props.value}
                placeholder={props.placeholder}
                disabled={props.disabled}
                spellCheck={false}
                autoComplete="off"
                onChange={(event) => props.onChange(event.target.value)}
                className={INPUT_CLASS}
            />
        </label>
    )
}

function joinKeys(keys: string[] | undefined): string {
    return (keys ?? []).join(', ')
}

function MachineStatusRow(props: {
    machine: AgentModelConfigMachineStatus
    reapplying: boolean
    reapplyError: string | null
    onReapply: () => void
}) {
    const { t } = useTranslation()
    const { machine } = props
    const claude = machine.flavors.claude
    // When the endpoint and the API token were swapped together (a preset
    // switch in another tool), pushing the hub endpoint back would leave a
    // mismatched pair. The token is not hub-managed, so only the keys are listed.
    const credentialChanged = claude?.credentialChanged === true
    const canReapply = machine.online && machine.capable && machine.state !== 'pending'
    const subtitle = [
        machine.host ?? machine.platform ?? null,
        machine.appliedRevision !== null
            ? t('settings.models.appliedRevision', { revision: machine.appliedRevision })
            : null,
    ].filter(Boolean).join(' · ')

    return (
        <div className="px-3 py-3">
            <div className="flex min-h-9 items-center justify-between gap-3">
                <div className="min-w-0 flex-1">
                    <div className="truncate text-sm font-medium text-[var(--app-fg)]">{machine.name}</div>
                    {subtitle ? <div className="mt-0.5 truncate text-xs leading-snug text-[var(--app-hint)]">{subtitle}</div> : null}
                </div>
                <div className="flex shrink-0 items-center gap-2">
                    <span className="text-sm text-[var(--app-hint)]">{t(`settings.models.state.${machine.state}`)}</span>
                    {machine.state === 'drifted' || machine.state === 'conflict' || (canReapply && credentialChanged) ? (
                        <button
                            type="button"
                            onClick={props.onReapply}
                            disabled={!canReapply || credentialChanged || props.reapplying}
                            className="rounded-lg bg-[var(--app-button)] px-3 py-1.5 text-sm font-medium text-[var(--app-button-text)] disabled:opacity-50"
                        >
                            {props.reapplying ? t('settings.models.reapplying') : t('settings.models.reapply')}
                        </button>
                    ) : null}
                </div>
            </div>
            {claude?.driftedKeys?.length ? (
                <div className="mt-1 text-xs text-[var(--app-hint)]">{t('settings.models.driftedKeys', { keys: joinKeys(claude.driftedKeys) })}</div>
            ) : null}
            {claude?.envConflicts?.length ? (
                <div className="mt-1 text-xs text-[var(--app-hint)]">{t('settings.models.envConflicts', { keys: joinKeys(claude.envConflicts) })}</div>
            ) : null}
            {claude?.credentialChanged ? (
                <div className="mt-1 text-xs text-[var(--app-hint)]">{t('settings.models.credentialChangedHint')}</div>
            ) : null}
            {machine.lastError ? (
                <div className="mt-1 text-xs text-red-600 dark:text-red-400">{machine.lastError}</div>
            ) : null}
            {props.reapplyError ? (
                <div role="alert" className="mt-1 text-xs text-red-600 dark:text-red-400">{props.reapplyError}</div>
            ) : null}
        </div>
    )
}

export default function SettingsModelsPage() {
    const { t } = useTranslation()
    const { api } = useAppContext()
    const queryClient = useQueryClient()
    const [form, setForm] = useState<ClaudeForm>(emptyForm)
    const [formRevision, setFormRevision] = useState<number | null>(null)
    const [reapplyingId, setReapplyingId] = useState<string | null>(null)
    const [reapplyError, setReapplyError] = useState<{ machineId: string; message: string } | null>(null)

    const query = useQuery({
        queryKey: queryKeys.agentModelConfig,
        queryFn: async () => {
            if (!api) throw new Error('API unavailable')
            return await api.getAgentModelConfig()
        },
        enabled: Boolean(api),
        retry: false,
        // Sync state lives in hub memory and changes with each runner heartbeat.
        refetchInterval: 5_000,
    })

    // The form follows the saved revision: a newer one replaces the fields,
    // while edits made against the revision already loaded are kept.
    const savedRevision = query.data?.config?.revision ?? null
    useEffect(() => {
        if (savedRevision === null || savedRevision === formRevision) return
        setForm(formFromConfig(query.data?.config ?? null))
        setFormRevision(savedRevision)
    }, [savedRevision, formRevision, query.data?.config])

    const saveMutation = useMutation({
        mutationFn: async () => {
            if (!api) throw new Error('API unavailable')
            return await api.updateAgentModelConfig(formToRequest(form, query.data?.config ?? null))
        },
        onSuccess: (response) => {
            queryClient.setQueryData(queryKeys.agentModelConfig, response)
        },
    })

    const reapplyMutation = useMutation({
        mutationFn: async (machineId: string) => {
            if (!api) throw new Error('API unavailable')
            return await api.reapplyAgentModelConfig(machineId)
        },
        onMutate: (machineId) => {
            setReapplyingId(machineId)
            setReapplyError(null)
        },
        onSuccess: (response) => {
            queryClient.setQueryData<AgentModelConfigStatusResponse>(queryKeys.agentModelConfig, (current) => (
                current
                    ? { ...current, machines: current.machines.map((machine) => (machine.machineId === response.machine.machineId ? response.machine : machine)) }
                    : current
            ))
        },
        onError: (_error, machineId) => {
            setReapplyError({
                machineId,
                message: _error instanceof Error ? _error.message : t('settings.models.reapplyError'),
            })
        },
        onSettled: () => {
            setReapplyingId(null)
            void queryClient.invalidateQueries({ queryKey: queryKeys.agentModelConfig })
        },
    })

    const setField = (patch: Partial<ClaudeForm>) => setForm((current) => ({ ...current, ...patch }))
    const setAlias = (family: AliasFamily, patch: Partial<{ model: string; name: string }>) => setForm((current) => ({
        ...current,
        aliases: { ...current.aliases, [family]: { ...current.aliases[family], ...patch } },
    }))

    const config = query.data?.config ?? null
    const dirty = saveMutation.isPending

    return (
        <SettingsPageContent description={t('settings.models.description')}>
            {query.isLoading || query.error ? (
                <SettingsSection>
                    {query.isLoading ? (
                        <div className="px-3 py-3 text-sm text-[var(--app-hint)]">{t('settings.models.loading')}</div>
                    ) : null}
                    {query.error ? (
                        <div role="alert" className="px-3 py-3 text-sm text-red-600 dark:text-red-400">
                            {t('settings.models.loadError')}
                        </div>
                    ) : null}
                </SettingsSection>
            ) : null}
            {query.data ? (
                <>
                    <div className="text-sm text-[var(--app-hint)]">
                        {config
                            ? t('settings.models.revision', { revision: config.revision })
                            : t('settings.models.notConfigured')}
                    </div>
                    <SettingsSection title={t('settings.models.claudeSection')} description={t('settings.models.claudeDescription')}>
                        <form
                            onSubmit={(event) => {
                                event.preventDefault()
                                if (dirty) return
                                saveMutation.mutate()
                            }}
                        >
                            <div className="space-y-4 px-3 py-3">
                                <TextField
                                    label={t('settings.models.baseUrl')}
                                    value={form.baseUrl}
                                    placeholder={t('settings.models.baseUrlPlaceholder')}
                                    disabled={dirty}
                                    onChange={(value) => setField({ baseUrl: value })}
                                />
                                <TextField
                                    label={t('settings.models.defaultModel')}
                                    value={form.model}
                                    placeholder={t('settings.models.defaultModelPlaceholder')}
                                    disabled={dirty}
                                    onChange={(value) => setField({ model: value })}
                                />
                                <TextField
                                    label={t('settings.models.subagentModel')}
                                    value={form.subagentModel}
                                    placeholder={t('settings.models.defaultModelPlaceholder')}
                                    disabled={dirty}
                                    onChange={(value) => setField({ subagentModel: value })}
                                />
                                <div>
                                    <SettingsFieldLabel>{t('settings.models.aliasesTitle')}</SettingsFieldLabel>
                                    <div className="space-y-2">
                                        {CLAUDE_ALIAS_FAMILIES.map((family) => (
                                            <div key={family} className="grid grid-cols-[4.5rem_1fr_1fr] items-center gap-2">
                                                <span className="text-sm capitalize text-[var(--app-fg)]">{family}</span>
                                                <input
                                                    type="text"
                                                    aria-label={`${family} ${t('settings.models.aliasModelPlaceholder')}`}
                                                    value={form.aliases[family].model}
                                                    placeholder={t('settings.models.aliasModelPlaceholder')}
                                                    disabled={dirty}
                                                    spellCheck={false}
                                                    autoComplete="off"
                                                    onChange={(event) => setAlias(family, { model: event.target.value })}
                                                    className={INPUT_CLASS}
                                                />
                                                <input
                                                    type="text"
                                                    aria-label={`${family} ${t('settings.models.aliasNamePlaceholder')}`}
                                                    value={form.aliases[family].name}
                                                    placeholder={t('settings.models.aliasNamePlaceholder')}
                                                    disabled={dirty}
                                                    spellCheck={false}
                                                    autoComplete="off"
                                                    onChange={(event) => setAlias(family, { name: event.target.value })}
                                                    className={INPUT_CLASS}
                                                />
                                            </div>
                                        ))}
                                    </div>
                                </div>
                            </div>
                            <div className="flex items-center justify-end gap-3 border-t border-[var(--app-divider)] px-3 py-3">
                                {saveMutation.isError ? (
                                    <span role="alert" className="text-xs text-red-600 dark:text-red-400">{t('settings.models.saveError')}</span>
                                ) : null}
                                {!saveMutation.isError && !saveMutation.isPending && config ? (
                                    <span className="text-xs text-[var(--app-hint)]">{t('settings.models.saved', { revision: config.revision })}</span>
                                ) : null}
                                <button
                                    type="submit"
                                    disabled={dirty}
                                    className="rounded-lg bg-[var(--app-button)] px-3 py-2 text-sm font-medium text-[var(--app-button-text)] disabled:opacity-50"
                                >
                                    {dirty ? t('settings.models.saving') : t('settings.models.save')}
                                </button>
                            </div>
                        </form>
                    </SettingsSection>
                    <SettingsSection title={t('settings.models.machinesSection')}>
                        {query.data.machines.length === 0 ? (
                            <div className="px-3 py-3 text-sm text-[var(--app-hint)]">{t('settings.models.machinesEmpty')}</div>
                        ) : (
                            query.data.machines.map((machine) => (
                                <MachineStatusRow
                                    key={machine.machineId}
                                    machine={machine}
                                    reapplying={reapplyingId === machine.machineId}
                                    reapplyError={reapplyError?.machineId === machine.machineId ? reapplyError.message : null}
                                    onReapply={() => reapplyMutation.mutate(machine.machineId)}
                                />
                            ))
                        )}
                    </SettingsSection>
                </>
            ) : null}
        </SettingsPageContent>
    )
}
