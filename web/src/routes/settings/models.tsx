import { useEffect, useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type {
    AgentModelConfigStatusResponse,
    ClaudeModelConfig,
    DshModelConfig,
    UpdateAgentModelConfigRequest,
} from '@hapi/protocol/agentModelConfig'
import { useAppContext } from '@/lib/app-context'
import { queryKeys } from '@/lib/query-keys'
import { useTranslation } from '@/lib/use-translation'
import {
    FormErrorText,
    INPUT_CLASS,
    ClaudeFormFields,
    DshFormFields,
    cloneProfileForm,
    emptyProfileForm,
    profileFormFromConfig,
    profileFormToConfig,
    stableJson,
    type ProfileForm,
} from '@/components/settings/agentModelConfigForms'
import {
    InspectAgentModelConfigDialog,
    PreviewAgentModelConfigDialog,
} from '@/components/settings/AgentModelConfigDialogs'
import { MachineModelSyncTable } from '@/components/settings/MachineModelSyncTable'
import { SettingsChoiceGroup, SettingsFieldLabel, SettingsPageContent, SettingsSection } from '@/components/settings/SettingsPrimitives'

type Panel = 'defaults' | 'overrides'
type Suggested = { claude?: ClaudeModelConfig; dsh?: DshModelConfig }

const PRIMARY_BUTTON_CLASS = 'rounded-lg bg-[var(--app-button)] px-3 py-2 text-sm font-medium text-[var(--app-button-text)] disabled:opacity-50'
const SECONDARY_BUTTON_CLASS = 'rounded-lg border border-[var(--app-border)] px-3 py-1.5 text-sm font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)] disabled:opacity-50'
const HINT_CLASS = 'text-[var(--app-hint)]'

export default function SettingsModelsPage() {
    const { t } = useTranslation()
    const { api } = useAppContext()
    const queryClient = useQueryClient()
    const [defaults, setDefaults] = useState<ProfileForm>(emptyProfileForm)
    const [overrides, setOverrides] = useState<Record<string, ProfileForm>>({})
    const [formRevision, setFormRevision] = useState<number | null>(null)
    const [panel, setPanel] = useState<Panel>('defaults')
    const [overrideMachineId, setOverrideMachineId] = useState('')
    const [notice, setNotice] = useState<string | null>(null)
    const [reapplyError, setReapplyError] = useState<{ machineId: string; message: string } | null>(null)
    const [reapplyingId, setReapplyingId] = useState<string | null>(null)
    const [previewOpen, setPreviewOpen] = useState(false)
    const [inspectMachineId, setInspectMachineId] = useState<string | null>(null)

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

    // The forms follow the saved revision: a newer one replaces the fields,
    // while edits made against the revision already loaded are kept.
    const savedRevision = query.data?.config?.revision ?? null
    useEffect(() => {
        if (savedRevision === null || savedRevision === formRevision) return
        const config = query.data?.config ?? null
        setDefaults(profileFormFromConfig(config?.defaults))
        setOverrides(Object.fromEntries(
            Object.entries(config?.machineOverrides ?? {}).map(([machineId, profile]) => [machineId, profileFormFromConfig(profile)])
        ))
        setFormRevision(savedRevision)
    }, [savedRevision, formRevision, query.data?.config])

    // What a save would send: the defaults, and only those overrides that set something.
    const built = useMemo(() => {
        const defaultsResult = profileFormToConfig(defaults)
        const errors = [...defaultsResult.errors]
        const machineOverrides: NonNullable<UpdateAgentModelConfigRequest['machineOverrides']> = {}
        for (const [machineId, form] of Object.entries(overrides)) {
            const result = profileFormToConfig(form)
            errors.push(...result.errors)
            if (Object.keys(result.profile).length > 0) {
                machineOverrides[machineId] = result.profile
            }
        }
        const request: UpdateAgentModelConfigRequest = {
            defaults: defaultsResult.profile,
            ...(Object.keys(machineOverrides).length > 0 ? { machineOverrides } : {}),
        }
        return { request, errors }
    }, [defaults, overrides])

    const previewMutation = useMutation({
        mutationFn: async (payload: UpdateAgentModelConfigRequest) => {
            if (!api) throw new Error('API unavailable')
            return await api.previewAgentModelConfig(payload)
        },
    })
    const saveMutation = useMutation({
        mutationFn: async (payload: UpdateAgentModelConfigRequest) => {
            if (!api) throw new Error('API unavailable')
            return await api.updateAgentModelConfig(payload)
        },
        onSuccess: (response) => {
            queryClient.setQueryData(queryKeys.agentModelConfig, response)
            setNotice(null)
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
        onError: (error, machineId) => {
            setReapplyError({ machineId, message: error instanceof Error ? error.message : t('settings.models.reapplyError') })
        },
        onSettled: () => {
            setReapplyingId(null)
            void queryClient.invalidateQueries({ queryKey: queryKeys.agentModelConfig })
        },
    })
    const inspectMutation = useMutation({
        mutationFn: async (machineId: string) => {
            if (!api) throw new Error('API unavailable')
            return await api.inspectAgentModelConfig(machineId)
        },
    })

    const config = query.data?.config ?? null
    const machines = query.data?.machines ?? []
    const nameOf = (machineId: string) => machines.find((machine) => machine.machineId === machineId)?.name ?? machineId
    // Every machine can get an override, also one that is away right now or whose override was set earlier.
    const overrideTargets = Array.from(new Set([...machines.map((machine) => machine.machineId), ...Object.keys(overrides)]))
    const selectedOverrideId = overrideTargets.includes(overrideMachineId) ? overrideMachineId : (overrideTargets[0] ?? '')
    const selectedOverride = selectedOverrideId ? (overrides[selectedOverrideId] ?? emptyProfileForm()) : null
    const dirty = config
        ? stableJson(built.request.defaults) !== stableJson(config.defaults)
            || stableJson(built.request.machineOverrides ?? {}) !== stableJson(config.machineOverrides ?? {})
        : Object.keys(built.request.defaults).length > 0 || Object.keys(built.request).some((key) => key === 'machineOverrides')
    const working = saveMutation.isPending || previewMutation.isPending

    // The dialog opens at once and shows the asking; the answer fills it in.
    function startPreview() {
        if (working) return
        setPreviewOpen(true)
        previewMutation.mutate(built.request)
    }

    function confirmSave() {
        if (saveMutation.isPending) return
        saveMutation.mutate(built.request, {
            onSuccess: () => setPreviewOpen(false),
        })
    }

    function closePreview() {
        if (saveMutation.isPending) return
        setPreviewOpen(false)
        previewMutation.reset()
    }

    function takeValues(suggested: Suggested, where: 'defaults' | 'override') {
        if (where === 'defaults') {
            setDefaults(profileFormFromConfig(suggested))
            setPanel('defaults')
        } else if (inspectMachineId) {
            setOverrides((current) => ({ ...current, [inspectMachineId]: profileFormFromConfig(suggested) }))
            setOverrideMachineId(inspectMachineId)
            setPanel('overrides')
        }
        setNotice(t('settings.models.valuesTaken'))
        setInspectMachineId(null)
        inspectMutation.reset()
    }

    const setDefaultForm = (patch: Partial<ProfileForm>) => setDefaults((current) => ({ ...current, ...patch }))
    const setSelectedForm = (patch: Partial<ProfileForm>) => setOverrides((current) => (
        selectedOverrideId ? { ...current, [selectedOverrideId]: { ...(current[selectedOverrideId] ?? emptyProfileForm()), ...patch } } : current
    ))

    return (
        <SettingsPageContent description={t('settings.models.description')}>
            {query.isLoading || query.error ? (
                <SettingsSection>
                    {query.isLoading ? (
                        <div className={`px-3 py-3 text-sm ${HINT_CLASS}`}>{t('settings.models.loading')}</div>
                    ) : null}
                    {query.error ? (
                        <div role="alert" className="px-3 py-3 text-sm text-red-600 dark:text-red-400">{t('settings.models.loadError')}</div>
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

                    <SettingsChoiceGroup<Panel>
                        hideLabel
                        label={t('settings.models.editWhat')}
                        value={panel}
                        columns={2}
                        onChange={setPanel}
                        options={[
                            { value: 'defaults', label: t('settings.models.defaultsSection') },
                            { value: 'overrides', label: t('settings.models.overridesSection') },
                        ]}
                    />

                    {panel === 'defaults' ? (
                        <SettingsSection description={t('settings.models.defaultsDescription')}>
                            <form className="space-y-6 px-3 py-3" onSubmit={(event) => { event.preventDefault(); startPreview() }}>
                                <div>
                                    <h3 className="mb-3 text-sm font-semibold text-[var(--app-fg)]">{t('settings.models.claudeSection')}</h3>
                                    <p className={`mb-3 text-xs leading-snug ${HINT_CLASS}`}>{t('settings.models.claudeDescription')}</p>
                                    <ClaudeFormFields
                                        form={defaults.claude}
                                        disabled={working}
                                        onChange={(claude) => setDefaultForm({ claude })}
                                    />
                                </div>
                                <div>
                                    <h3 className="mb-3 text-sm font-semibold text-[var(--app-fg)]">{t('settings.models.dshSection')}</h3>
                                    <p className={`mb-3 text-xs leading-snug ${HINT_CLASS}`}>{t('settings.models.dshDescription')}</p>
                                    <DshFormFields
                                        form={defaults.dsh}
                                        disabled={working}
                                        errors={built.errors}
                                        onChange={(dsh) => setDefaultForm({ dsh })}
                                    />
                                </div>
                            </form>
                        </SettingsSection>
                    ) : (
                        <SettingsSection description={t('settings.models.overridesDescription')}>
                            <div className="px-3 py-3">
                                {overrideTargets.length === 0 ? (
                                    <div className={`text-sm ${HINT_CLASS}`}>{t('settings.models.overridesNone')}</div>
                                ) : (
                                    <>
                                        <label className="block">
                                            <SettingsFieldLabel>{t('settings.models.overridesPick')}</SettingsFieldLabel>
                                            <select
                                                value={selectedOverrideId}
                                                onChange={(event) => setOverrideMachineId(event.target.value)}
                                                className={INPUT_CLASS}
                                            >
                                                {overrideTargets.map((machineId) => (
                                                    <option key={machineId} value={machineId}>{nameOf(machineId)}</option>
                                                ))}
                                            </select>
                                        </label>
                                        {selectedOverride ? (
                                            <>
                                                <div className="mt-3 flex flex-wrap gap-2">
                                                    <button
                                                        type="button"
                                                        disabled={working}
                                                        onClick={() => setSelectedForm(cloneProfileForm(defaults))}
                                                        className={SECONDARY_BUTTON_CLASS}
                                                    >
                                                        {t('settings.models.overridesCopyDefaults')}
                                                    </button>
                                                    <button
                                                        type="button"
                                                        disabled={working || !overrides[selectedOverrideId]}
                                                        onClick={() => setOverrides((current) => {
                                                            const next = { ...current }
                                                            delete next[selectedOverrideId]
                                                            return next
                                                        })}
                                                        className={SECONDARY_BUTTON_CLASS}
                                                    >
                                                        {t('settings.models.overridesClear')}
                                                    </button>
                                                </div>
                                                <div className="mt-4 space-y-6">
                                                    <div>
                                                        <h3 className="mb-3 text-sm font-semibold text-[var(--app-fg)]">{t('settings.models.claudeSection')}</h3>
                                                        {/* Blank fields fall back to the defaults, so they are what the placeholders say. */}
                                                        <ClaudeFormFields
                                                            form={selectedOverride.claude}
                                                            disabled={working}
                                                            blankMeans={{ baseUrl: defaults.claude.baseUrl, model: defaults.claude.model, subagentModel: defaults.claude.subagentModel }}
                                                            onChange={(claude) => setSelectedForm({ claude })}
                                                        />
                                                    </div>
                                                    <div>
                                                        <h3 className="mb-3 text-sm font-semibold text-[var(--app-fg)]">{t('settings.models.dshSection')}</h3>
                                                        <DshFormFields
                                                            form={selectedOverride.dsh}
                                                            disabled={working}
                                                            errors={built.errors}
                                                            blankListMeansDefault
                                                            blankMeans={{ baseUrl: defaults.dsh.baseUrl, defaultModel: defaults.dsh.defaultModel }}
                                                            onChange={(dsh) => setSelectedForm({ dsh })}
                                                        />
                                                    </div>
                                                </div>
                                            </>
                                        ) : null}
                                    </>
                                )}
                            </div>
                        </SettingsSection>
                    )}

                    <SettingsSection>
                        <div className="space-y-2 px-3 py-3">
                            {built.errors.length > 0 ? (
                                <FormErrorText>{t('settings.models.formErrors', { count: built.errors.length })}</FormErrorText>
                            ) : null}
                            {saveMutation.isError ? (
                                <FormErrorText>{t('settings.models.saveError')}</FormErrorText>
                            ) : null}
                            <div className="text-xs leading-snug text-[var(--app-hint)]">
                                {dirty ? t('settings.models.unsaved') : config ? t('settings.models.saved', { revision: config.revision }) : t('settings.models.saveHint')}
                            </div>
                            {notice ? <div role="status" className="text-xs leading-snug text-[var(--app-hint)]">{notice}</div> : null}
                            <div className="flex justify-end">
                                <button
                                    type="button"
                                    disabled={working || built.errors.length > 0 || !dirty}
                                    onClick={startPreview}
                                    className={PRIMARY_BUTTON_CLASS}
                                >
                                    {saveMutation.isPending ? t('settings.models.saving') : t('settings.models.save')}
                                </button>
                            </div>
                        </div>
                    </SettingsSection>

                    <MachineModelSyncTable
                        machines={machines}
                        busyMachineId={reapplyingId}
                        reapplyError={reapplyError}
                        onReapply={(machineId) => reapplyMutation.mutate(machineId)}
                        onInspect={(machineId) => {
                            setInspectMachineId(machineId)
                            inspectMutation.mutate(machineId)
                        }}
                        onAddOverride={(machineId) => {
                            setOverrideMachineId(machineId)
                            setPanel('overrides')
                        }}
                    />
                </>
            ) : null}

            <PreviewAgentModelConfigDialog
                isOpen={previewOpen}
                loading={previewMutation.isPending}
                error={previewMutation.isError
                    ? (previewMutation.error instanceof Error ? previewMutation.error.message : t('settings.models.previewFailed'))
                    : null}
                result={previewMutation.data ?? null}
                confirming={saveMutation.isPending}
                onClose={closePreview}
                onConfirm={confirmSave}
            />
            <InspectAgentModelConfigDialog
                isOpen={inspectMachineId !== null}
                machineName={inspectMachineId ? nameOf(inspectMachineId) : null}
                loading={inspectMutation.isPending}
                error={inspectMutation.isError
                    ? (inspectMutation.error instanceof Error ? inspectMutation.error.message : t('settings.models.inspectError'))
                    : null}
                result={inspectMutation.data ?? null}
                onClose={() => {
                    setInspectMachineId(null)
                    inspectMutation.reset()
                }}
                onUseDefaults={(suggested) => takeValues(suggested, 'defaults')}
                onUseOverride={(suggested) => takeValues(suggested, 'override')}
            />
        </SettingsPageContent>
    )
}
