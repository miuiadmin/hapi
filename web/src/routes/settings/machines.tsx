import { useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { MACHINE_DISPLAY_NAME_MAX_LENGTH } from '@hapi/protocol'
import type { AgentModelConfigMachineStatus } from '@hapi/protocol/agentModelConfig'
import type { ApiClient } from '@/api/client'
import type { Machine } from '@/types/api'
import { useAppContext } from '@/lib/app-context'
import { useTranslation } from '@/lib/use-translation'
import { useMachines } from '@/hooks/queries/useMachines'
import { useSessions } from '@/hooks/queries/useSessions'
import { getMachineTitle } from '@/hooks/useMachineLabels'
import { useSessionRestartAll } from '@/hooks/useSessionRestartAll'
import { queryKeys } from '@/lib/query-keys'
import { stateLabel } from '@/components/settings/agentModelConfigLabels'
import { getNamespaceFromToken } from '@/components/settings/SettingsNav'
import { RestartSessionsDialog } from '@/components/settings/RestartSessionsDialog'
import { SettingsPageContent, SettingsSection } from '@/components/settings/SettingsPrimitives'

/** Read-only: how far this machine is with the hub's model configuration; leads to the page that manages it. */
function ModelConfigBadge(props: { status: AgentModelConfigMachineStatus }) {
    const { t } = useTranslation()
    const navigate = useNavigate()
    return (
        <button
            type="button"
            onClick={() => navigate({ to: '/settings/models' })}
            className="mt-0.5 block max-w-full truncate text-left text-xs text-[var(--app-hint)] hover:text-[var(--app-link)]"
        >
            {t('settings.models.badge', { state: stateLabel(t, props.status.state) })}
        </button>
    )
}

function MachineRow(props: {
    api: ApiClient | null
    machine: Machine
    modelConfig?: AgentModelConfigMachineStatus
    /** How many of this machine's sessions are running: the number "restart this machine's sessions" takes. */
    onlineCount: number
    onRestart?: () => void
}) {
    const { t } = useTranslation()
    const queryClient = useQueryClient()
    const [editing, setEditing] = useState(false)
    const [draft, setDraft] = useState('')
    const [error, setError] = useState<string | null>(null)
    const savingRef = useRef(false)

    const label = getMachineTitle(props.machine)
    const host = props.machine.metadata?.host
    const platform = props.machine.metadata?.platform
    const subtitle = [host, platform].filter(Boolean).join(' · ')

    const renameMutation = useMutation({
        mutationFn: async (displayName: string) => {
            if (!props.api) {
                throw new Error('API unavailable')
            }
            await props.api.renameMachine(props.machine.id, displayName)
        },
        onSuccess: () => {
            setEditing(false)
            setError(null)
            void queryClient.invalidateQueries({ queryKey: queryKeys.machines })
        },
        onError: () => setError(t('settings.machines.error')),
    })

    function startEditing() {
        setDraft(props.machine.metadata?.displayName ?? '')
        setError(null)
        setEditing(true)
    }

    function save() {
        // Disabling the focused input on submit forces a blur, so `save` is
        // reached twice for a single Enter. A ref (not `isPending`, which is a
        // render-timing-dependent closure value) keeps that to one request.
        if (savingRef.current) {
            return
        }
        const next = draft.trim()
        if (next === (props.machine.metadata?.displayName ?? '')) {
            setEditing(false)
            return
        }
        savingRef.current = true
        renameMutation.mutate(next, {
            onSettled: () => {
                savingRef.current = false
            },
        })
    }

    return (
        <div className="px-3 py-3">
            <div className="flex min-h-9 items-center justify-between gap-3">
                <div className="min-w-0 flex-1">
                    {editing ? (
                        <input
                            autoFocus
                            value={draft}
                            maxLength={MACHINE_DISPLAY_NAME_MAX_LENGTH}
                            disabled={renameMutation.isPending}
                            placeholder={host ?? t('settings.machines.namePlaceholder')}
                            aria-label={t('settings.machines.rename', { name: label })}
                            onChange={(event) => setDraft(event.target.value)}
                            onBlur={save}
                            onKeyDown={(event) => {
                                if (event.key === 'Enter') {
                                    event.preventDefault()
                                    save()
                                } else if (event.key === 'Escape') {
                                    event.preventDefault()
                                    setEditing(false)
                                    setError(null)
                                }
                            }}
                            className="w-full rounded-lg border border-[var(--app-border)] bg-[var(--app-bg)] px-2 py-1 text-sm text-[var(--app-fg)] outline-none focus:border-[var(--app-link)] disabled:opacity-60"
                        />
                    ) : (
                        <button
                            type="button"
                            onClick={startEditing}
                            aria-label={t('settings.machines.rename', { name: label })}
                            className="block w-full truncate text-left text-sm font-medium text-[var(--app-fg)] hover:text-[var(--app-link)]"
                        >
                            {label}
                        </button>
                    )}
                    {subtitle ? (
                        <div className="mt-0.5 truncate text-xs leading-snug text-[var(--app-hint)]">{subtitle}</div>
                    ) : null}
                    {props.modelConfig ? <ModelConfigBadge status={props.modelConfig} /> : null}
                </div>
                {/* One machine's sessions only: the same dialog, asked about this machine. */}
                {props.onRestart && props.onlineCount > 0 ? (
                    <button
                        type="button"
                        onClick={props.onRestart}
                        className="shrink-0 rounded-lg border border-[var(--app-border)] px-3 py-1.5 text-sm font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)]"
                    >
                        {t('settings.machines.restartAll.machineButton')}
                    </button>
                ) : null}
            </div>
            {error ? <div role="alert" className="mt-1 text-xs text-red-600 dark:text-red-400">{error}</div> : null}
        </div>
    )
}

export default function SettingsMachinesPage() {
    const { t } = useTranslation()
    const { api, token } = useAppContext()
    const { machines } = useMachines(api, true)
    // The same list the session list holds: the online ones are what a restart of everything takes.
    const { sessions } = useSessions(api)
    const restart = useSessionRestartAll(api)
    // What the dialog names as about to restart: this ask's sessions only, not the whole list's.
    const [restartScope, setRestartScope] = useState<{ machineIds?: string[] } | null>(null)
    // The hub's model configuration is the owner's to see; anyone else gets no badge and no request.
    const isOwner = getNamespaceFromToken(token ?? '') === 'default'
    const modelConfig = useQuery({
        queryKey: queryKeys.agentModelConfig,
        queryFn: async ({ signal }) => {
            if (!api) throw new Error('API unavailable')
            return await api.getAgentModelConfig({ signal })
        },
        enabled: Boolean(api) && isOwner,
        retry: false,
    })

    const online = sessions.filter((session) => session.active)
    const onlineOf = (machineId: string) => online.filter((session) => session.metadata?.machineId === machineId).length
    const scopedCount = restartScope?.machineIds
        ? restartScope.machineIds.reduce((count, machineId) => count + onlineOf(machineId), 0)
        : online.length

    function askRestart(scope: { machineIds?: string[] }) {
        setRestartScope(scope)
        restart.ask(scope)
    }

    return (
        <SettingsPageContent description={t('settings.machines.description')}>
            {/* The header's line says what the button would take, so the confirm is not the first place the count appears. */}
            {isOwner ? (
                <div className="flex flex-wrap items-center justify-between gap-2">
                    <div role="status" className="min-w-0 text-sm leading-snug text-[var(--app-hint)]">
                        {t('settings.machines.restartAll.onlineCount', { count: online.length })}
                    </div>
                    <button
                        type="button"
                        disabled={online.length === 0 || restart.stage !== 'idle'}
                        onClick={() => askRestart({})}
                        className="shrink-0 rounded-lg border border-[var(--app-border)] px-3 py-1.5 text-sm font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)] disabled:opacity-50"
                    >
                        {t('settings.machines.restartAll.button')}
                    </button>
                </div>
            ) : null}
            <SettingsSection title={t('settings.machines.section')}>
                {machines.length === 0 ? (
                    <div className="px-3 py-3 text-sm text-[var(--app-hint)]">{t('settings.machines.empty')}</div>
                ) : (
                    machines.map((machine) => (
                        <MachineRow
                            key={machine.id}
                            api={api}
                            machine={machine}
                            modelConfig={modelConfig.data?.machines.find((status) => status.machineId === machine.id)}
                            onlineCount={onlineOf(machine.id)}
                            onRestart={isOwner && restart.stage === 'idle'
                                ? () => askRestart({ machineIds: [machine.id] })
                                : undefined}
                        />
                    ))
                )}
            </SettingsSection>
            <RestartSessionsDialog
                restart={restart}
                onlineCount={scopedCount}
                machineName={(machineId) => {
                    const machine = machines.find((candidate) => candidate.id === machineId)
                    return machine ? getMachineTitle(machine) : undefined
                }}
                sessionName={(sessionId) => {
                    const session = sessions.find((candidate) => candidate.id === sessionId)
                    if (!session) return undefined
                    return session.metadata?.name ?? session.metadata?.path?.split('/').filter(Boolean).pop()
                }}
            />
        </SettingsPageContent>
    )
}
