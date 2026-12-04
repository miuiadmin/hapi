import { useEffect, useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useModelCatalog } from '@/hooks/queries/useModelCatalog'
import { useNavigate } from '@tanstack/react-router'
import type {
    AgentModelConfigFlavor,
    AgentModelConfigStatusResponse,
    AgentModelProfile,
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
    emptyClaudeForm,
    emptyDshForm,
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
import { ChevronRightIcon, SettingsChoiceGroup, SettingsFieldLabel, SettingsPageContent, SettingsSection, SettingsSwitch } from '@/components/settings/SettingsPrimitives'

type Panel = 'defaults' | 'overrides'
type Suggested = { claude?: ClaudeModelConfig; dsh?: DshModelConfig }
/** The agents one machine's override names. */
type Flavors = { claude: boolean; dsh: boolean }
const FLAVORS: readonly AgentModelConfigFlavor[] = ['claude', 'dsh']
const NO_FLAVORS: Flavors = { claude: false, dsh: false }
const flavorsOf = (profile: AgentModelProfile): Flavors => ({ claude: profile.claude !== undefined, dsh: profile.dsh !== undefined })

const PRIMARY_BUTTON_CLASS = 'rounded-lg bg-[var(--app-button)] px-3 py-2 text-sm font-medium text-[var(--app-button-text)] disabled:opacity-50'
const SECONDARY_BUTTON_CLASS = 'rounded-lg border border-[var(--app-border)] px-3 py-1.5 text-sm font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)] disabled:opacity-50'
const HINT_CLASS = 'text-[var(--app-hint)]'

export default function SettingsModelsAdvancedPage() {
    const { t } = useTranslation()
    const { api } = useAppContext()
    const navigate = useNavigate()
    const queryClient = useQueryClient()
    const [defaults, setDefaults] = useState<ProfileForm>(emptyProfileForm)
    const [overrides, setOverrides] = useState<Record<string, ProfileForm>>({})
    const [overrideFlavors, setOverrideFlavors] = useState<Record<string, Flavors>>({})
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
    // Whether the model list is in charge (it only reads the hub's answer; nothing here changes it).
    const canReadCatalog = typeof api?.getModelCatalog === 'function'
    const catalog = useModelCatalog(canReadCatalog ? api : null, { refetchInterval: 10_000 })
    const catalogInCharge = Boolean(catalog.data?.catalog)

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
        setOverrideFlavors(Object.fromEntries(
            Object.entries(config?.machineOverrides ?? {}).map(([machineId, profile]) => [machineId, flavorsOf(profile)])
        ))
        setFormRevision(savedRevision)
    }, [savedRevision, formRevision, query.data?.config])

    // What a save would send: the defaults, and for each machine the agents its
    // override names. A named agent goes in even with nothing in it: that is how
    // a machine stops following the default for it.
    const built = useMemo(() => {
        const defaultsResult = profileFormToConfig(defaults)
        const errors = [...defaultsResult.errors]
        const machineOverrides: NonNullable<UpdateAgentModelConfigRequest['machineOverrides']> = {}
        for (const machineId of new Set([...Object.keys(overrides), ...Object.keys(overrideFlavors)])) {
            const on = overrideFlavors[machineId] ?? NO_FLAVORS
            if (!on.claude && !on.dsh) continue
            const result = profileFormToConfig(overrides[machineId] ?? emptyProfileForm())
            const profile: AgentModelProfile = {}
            if (on.claude) profile.claude = result.profile.claude ?? {}
            if (on.dsh) {
                profile.dsh = result.profile.dsh ?? {}
                errors.push(...result.errors)
            }
            machineOverrides[machineId] = profile
        }
        const request: UpdateAgentModelConfigRequest = {
            defaults: defaultsResult.profile,
            ...(Object.keys(machineOverrides).length > 0 ? { machineOverrides } : {}),
        }
        return { request, errors }
    }, [defaults, overrides, overrideFlavors])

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
    const selectedForm = selectedOverrideId ? (overrides[selectedOverrideId] ?? emptyProfileForm()) : null
    const selectedOn: Flavors = selectedOverrideId ? (overrideFlavors[selectedOverrideId] ?? NO_FLAVORS) : NO_FLAVORS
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
            // What the machine has now, for both agents: one it has nothing for
            // is named with nothing in it, so the defaults do not reach it.
            setOverrides((current) => ({ ...current, [inspectMachineId]: profileFormFromConfig(suggested) }))
            setOverrideFlavors((current) => ({ ...current, [inspectMachineId]: { claude: true, dsh: true } }))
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

    // An agent is switched on with nothing in it, so switching it on changes no
    // value on the machine by itself; switching it off drops what was in it.
    function setSelectedFlavor(flavor: AgentModelConfigFlavor, on: boolean) {
        if (!selectedOverrideId) return
        const machineId = selectedOverrideId
        const next = { ...(overrideFlavors[machineId] ?? NO_FLAVORS), [flavor]: on }
        setOverrideFlavors((current) => {
            const updated = { ...current }
            if (next.claude || next.dsh) updated[machineId] = next
            else delete updated[machineId]
            return updated
        })
        if (!on) setSelectedForm(flavor === 'claude' ? { claude: emptyClaudeForm() } : { dsh: emptyDshForm() })
    }

    function removeSelectedOverride() {
        if (!selectedOverrideId) return
        setOverrides((current) => {
            const next = { ...current }
            delete next[selectedOverrideId]
            return next
        })
        setOverrideFlavors((current) => {
            const next = { ...current }
            delete next[selectedOverrideId]
            return next
        })
    }

    return (
        <SettingsPageContent description={t('settings.models.advanced.description')}>
            <SettingsSection>
                {/* The link row of the other settings pages, with its chevron turned around: this one leads back. */}
                <button
                    type="button"
                    onClick={() => navigate({ to: '/settings/models' })}
                    className="flex min-h-12 w-full items-center gap-3 px-3 py-3 text-left transition-colors hover:bg-[var(--app-subtle-bg)]"
                >
                    <ChevronRightIcon className="h-4 w-4 rotate-180 shrink-0 text-[var(--app-hint)]" />
                    <span className="text-sm font-medium text-[var(--app-fg)]">{t('settings.models.advanced.back')}</span>
                </button>
            </SettingsSection>
            {catalogInCharge ? (
                <SettingsSection>
                    <div role="status" className="px-3 py-3 text-sm leading-snug text-[var(--app-fg)]">{t('settings.models.advanced.catalogInCharge')}</div>
                </SettingsSection>
            ) : null}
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
                                        {selectedForm ? (
                                            <>
                                                {/* -mx-3: the switches run the full width of the section, like every other row. */}
                                                <div className="-mx-3 mt-3 divide-y divide-[var(--app-border)]">
                                                    {FLAVORS.map((flavor) => {
                                                        const on = selectedOn[flavor]
                                                        return (
                                                            <div key={flavor}>
                                                                <SettingsSwitch
                                                                    label={t('settings.models.overrideFlavorOn', { flavor: t(`settings.models.flavor.${flavor}`) })}
                                                                    description={on ? t('settings.models.overrideFlavorHint') : t('settings.models.overrideFlavorOff')}
                                                                    checked={on}
                                                                    disabled={working}
                                                                    onChange={(next) => setSelectedFlavor(flavor, next)}
                                                                />
                                                                {on ? (
                                                                    <div className="px-3 pb-3">
                                                                        <div className="mb-3 flex justify-end">
                                                                            <button
                                                                                type="button"
                                                                                disabled={working}
                                                                                onClick={() => setSelectedForm(flavor === 'claude'
                                                                                    ? { claude: cloneProfileForm(defaults).claude }
                                                                                    : { dsh: cloneProfileForm(defaults).dsh })}
                                                                                className={SECONDARY_BUTTON_CLASS}
                                                                            >
                                                                                {t('settings.models.overridesCopyDefaults')}
                                                                            </button>
                                                                        </div>
                                                                        {flavor === 'claude' ? (
                                                                            <ClaudeFormFields
                                                                                form={selectedForm.claude}
                                                                                disabled={working}
                                                                                onChange={(claude) => setSelectedForm({ claude })}
                                                                            />
                                                                        ) : (
                                                                            <DshFormFields
                                                                                form={selectedForm.dsh}
                                                                                disabled={working}
                                                                                errors={built.errors}
                                                                                emptyModelsText={t('settings.models.dshModelsUnset')}
                                                                                onChange={(dsh) => setSelectedForm({ dsh })}
                                                                            />
                                                                        )}
                                                                    </div>
                                                                ) : null}
                                                            </div>
                                                        )
                                                    })}
                                                </div>
                                                <div className="mt-4 flex justify-end">
                                                    <button
                                                        type="button"
                                                        disabled={working || !(selectedOn.claude || selectedOn.dsh)}
                                                        onClick={removeSelectedOverride}
                                                        className={SECONDARY_BUTTON_CLASS}
                                                    >
                                                        {t('settings.models.overridesClear')}
                                                    </button>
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
