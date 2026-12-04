import { useId, useEffect, useState } from 'react'
import type { ModelCatalogSourceView, UpdateModelCatalogSourceRequest } from '@hapi/protocol/modelCatalog'
import { apiErrorMessage } from '@/api/client'
import { SettingsSwitch } from '@/components/settings/SettingsPrimitives'
import { useTranslation } from '@/lib/use-translation'

export const CATALOG_TEXT_INPUT_CLASS = 'w-full min-w-0 rounded-lg border border-[var(--app-border)] bg-[var(--app-bg)] px-2 py-1.5 text-sm text-[var(--app-fg)] outline-none focus:border-[var(--app-link)] disabled:opacity-60'
const SMALL_BUTTON_CLASS = 'shrink-0 whitespace-nowrap rounded-md border border-[var(--app-border)] px-2 py-1 text-xs font-medium text-[var(--app-fg)] hover:bg-[var(--app-subtle-bg)] disabled:opacity-50'
const SMALL_PRIMARY_BUTTON_CLASS = 'shrink-0 whitespace-nowrap rounded-md bg-[var(--app-button)] px-2 py-1 text-xs font-medium text-[var(--app-button-text)] disabled:opacity-50'
const HINT_CLASS = 'text-[var(--app-hint)]'
const ERROR_CLASS = 'text-red-600 dark:text-red-400'

type Translate = (key: string, params?: Record<string, string | number>) => string

const AGENT_LABEL_KEY = { claude: 'settings.models.flavor.claude', dsh: 'settings.models.flavor.dsh' } as const

type Change = (patch: UpdateModelCatalogSourceRequest) => Promise<unknown>

/** The error of a refused change in words; the hub's reason when it gave one. */
function messageOf(error: unknown, t: Translate): string {
    return apiErrorMessage(error, t('modelCatalog.saveError'))
}

/** The gateway's name, changed in place. */
function SourceName(props: { source: ModelCatalogSourceView; disabled: boolean; onChange: Change }) {
    const { t } = useTranslation()
    const [editing, setEditing] = useState(false)
    const [draft, setDraft] = useState(props.source.name)
    const [saving, setSaving] = useState(false)
    const [error, setError] = useState<string | null>(null)

    // A name saved elsewhere while the editor is open: show the newer one.
    useEffect(() => {
        if (!editing) setDraft(props.source.name)
    }, [editing, props.source.name])

    async function submit() {
        if (saving) return
        const name = draft.trim()
        if (!name || name === props.source.name) {
            setEditing(false)
            return
        }
        setSaving(true)
        setError(null)
        try {
            await props.onChange({ name })
            setEditing(false)
        } catch (err) {
            setError(messageOf(err, t))
        } finally {
            setSaving(false)
        }
    }

    if (editing) {
        return (
            <form
                className="flex flex-wrap items-center gap-1.5"
                onSubmit={(event) => {
                    event.preventDefault()
                    void submit()
                }}
            >
                <input
                    type="text"
                    autoFocus
                    value={draft}
                    maxLength={64}
                    disabled={saving || props.disabled}
                    aria-label={t('modelCatalog.gateway.nameLabel')}
                    onChange={(event) => setDraft(event.target.value)}
                    onKeyDown={(event) => {
                        if (event.key === 'Escape') {
                            event.preventDefault()
                            setEditing(false)
                        }
                    }}
                    className={`${CATALOG_TEXT_INPUT_CLASS} max-w-xs py-1`}
                />
                <button type="submit" disabled={saving || props.disabled || draft.trim().length === 0} className={SMALL_PRIMARY_BUTTON_CLASS}>
                    {t('button.save')}
                </button>
                <button type="button" disabled={saving} onClick={() => setEditing(false)} className={SMALL_BUTTON_CLASS}>
                    {t('button.cancel')}
                </button>
                {error ? <div role="alert" className={`w-full text-xs ${ERROR_CLASS}`}>{error}</div> : null}
            </form>
        )
    }

    return (
        <div className="flex flex-wrap items-center gap-2">
            <span className="break-all text-sm font-semibold text-[var(--app-fg)]">{props.source.name}</span>
            <button
                type="button"
                disabled={props.disabled}
                onClick={() => {
                    setDraft(props.source.name)
                    setError(null)
                    setEditing(true)
                }}
                className={`text-xs ${HINT_CLASS} hover:text-[var(--app-link)] disabled:opacity-50`}
            >
                {t('modelCatalog.rename')}
            </button>
            {error ? <div role="alert" className={`w-full text-xs ${ERROR_CLASS}`}>{error}</div> : null}
        </div>
    )
}

/**
 * One key of the gateway: its hint (`••••` and the last four characters) and
 * the form that replaces it. The new key is held only in this input, is sent
 * once, and the input is emptied as soon as the hub has taken it.
 */
function SourceKey(props: {
    agent: 'claude' | 'dsh'
    hint: string
    disabled: boolean
    onSave: (key: string) => Promise<unknown>
}) {
    const { t } = useTranslation()
    const [open, setOpen] = useState(false)
    const [key, setKey] = useState('')
    const [saving, setSaving] = useState(false)
    const [error, setError] = useState<string | null>(null)
    const agentLabel = t(AGENT_LABEL_KEY[props.agent])

    function close() {
        setOpen(false)
        setKey('')
        setError(null)
    }

    async function submit() {
        if (saving) return
        const trimmed = key.trim()
        if (!trimmed) return
        setSaving(true)
        setError(null)
        try {
            await props.onSave(trimmed)
            // Gone from the page whether or not the hub keeps it: a key is never left in a field.
            setKey('')
            setOpen(false)
        } catch (err) {
            setKey('')
            setError(messageOf(err, t))
        } finally {
            setSaving(false)
        }
    }

    return (
        <div className="flex flex-wrap items-center gap-2">
            <span className={`text-xs ${HINT_CLASS}`}>{t('modelCatalog.gateway.keyOf', { agent: agentLabel })}</span>
            <span className="font-mono text-xs text-[var(--app-fg)]">{props.hint}</span>
            {!open ? (
                <button
                    type="button"
                    disabled={props.disabled}
                    onClick={() => setOpen(true)}
                    className={`${SMALL_BUTTON_CLASS} py-0.5`}
                >
                    {t('modelCatalog.gateway.replaceKey')}
                </button>
            ) : null}
            {open ? (
                <form
                    className="flex w-full flex-wrap items-center gap-1.5"
                    onSubmit={(event) => {
                        event.preventDefault()
                        void submit()
                    }}
                >
                    <input
                        type="password"
                        autoFocus
                        value={key}
                        disabled={saving || props.disabled}
                        maxLength={4096}
                        autoComplete="new-password"
                        spellCheck={false}
                        aria-label={t('modelCatalog.gateway.newKeyLabel', { agent: agentLabel })}
                        placeholder={t('modelCatalog.gateway.newKeyPlaceholder')}
                        onChange={(event) => setKey(event.target.value)}
                        onKeyDown={(event) => {
                            if (event.key === 'Escape') {
                                event.preventDefault()
                                close()
                            }
                        }}
                        className={`${CATALOG_TEXT_INPUT_CLASS} max-w-xs py-1 font-mono`}
                    />
                    <button type="submit" disabled={saving || props.disabled || key.trim().length === 0} className={SMALL_PRIMARY_BUTTON_CLASS}>
                        {t('button.save')}
                    </button>
                    <button type="button" disabled={saving} onClick={close} className={SMALL_BUTTON_CLASS}>
                        {t('button.cancel')}
                    </button>
                </form>
            ) : null}
            {error ? <div role="alert" className={`w-full text-xs ${ERROR_CLASS}`}>{error}</div> : null}
        </div>
    )
}

/** What Claude Code runs its small chores on; empty = the main model. */
function FastModelField(props: { source: ModelCatalogSourceView; disabled: boolean; onChange: Change }) {
    const { t } = useTranslation()
    const saved = props.source.claude?.fastModel ?? ''
    const [draft, setDraft] = useState(saved)
    const [saving, setSaving] = useState(false)
    const [error, setError] = useState<string | null>(null)

    useEffect(() => {
        setDraft(saved)
    }, [saved])

    async function submit() {
        if (saving) return
        const fastModel = draft.trim()
        if (fastModel === saved) return
        setSaving(true)
        setError(null)
        try {
            await props.onChange({ fastModel: fastModel || null })
        } catch (err) {
            setError(messageOf(err, t))
        } finally {
            setSaving(false)
        }
    }

    return (
        <div>
            <label className="mb-1 block text-sm font-medium text-[var(--app-fg)]" htmlFor={`${props.source.id}-fast-model`}>
                {t('modelCatalog.gateway.fastModel')}
            </label>
            <form
                className="flex items-center gap-2"
                onSubmit={(event) => {
                    event.preventDefault()
                    void submit()
                }}
            >
                <input
                    id={`${props.source.id}-fast-model`}
                    type="text"
                    value={draft}
                    maxLength={256}
                    disabled={saving || props.disabled}
                    placeholder={t('modelCatalog.gateway.fastModelPlaceholder')}
                    spellCheck={false}
                    onChange={(event) => setDraft(event.target.value)}
                    className={CATALOG_TEXT_INPUT_CLASS}
                />
                <button
                    type="submit"
                    disabled={saving || props.disabled || draft.trim() === saved}
                    className={SMALL_PRIMARY_BUTTON_CLASS}
                >
                    {t('button.save')}
                </button>
            </form>
            <div className={`mt-1 text-xs leading-snug ${HINT_CLASS}`}>{t('modelCatalog.gateway.fastModelHint')}</div>
            {error ? <div role="alert" className={`mt-1 text-xs ${ERROR_CLASS}`}>{error}</div> : null}
        </div>
    )
}

/**
 * The gateway card shown at the top of its group: address, each key it holds
 * with a way to replace it, the Claude Code extras, and the button that reads
 * the gateway's model list again.
 */
export function ModelCatalogGatewayCard(props: {
    source: ModelCatalogSourceView
    disabled?: boolean
    discovering?: boolean
    onChange: Change
    onDiscover: () => Promise<unknown>
}) {
    const { t } = useTranslation()
    const { source } = props
    const [actionError, setActionError] = useState<string | null>(null)

    async function discover() {
        setActionError(null)
        try {
            await props.onDiscover()
        } catch (err) {
            setActionError(messageOf(err, t))
        }
    }

    return (
        <div className="divide-y divide-[var(--app-divider)]">
            <div className="space-y-3 px-3 py-3">
                <SourceName source={source} disabled={Boolean(props.disabled)} onChange={props.onChange} />
                <div className={`break-all font-mono text-xs ${HINT_CLASS}`}>{source.baseUrl}</div>
                {source.claude && source.claudeKeyHint !== null ? (
                    <SourceKey
                        agent="claude"
                        hint={source.claudeKeyHint}
                        disabled={Boolean(props.disabled)}
                        onSave={(key) => props.onChange({ claudeKey: key })}
                    />
                ) : null}
                {source.dsh && source.dshKeyHint !== null ? (
                    <SourceKey
                        agent="dsh"
                        hint={source.dshKeyHint}
                        disabled={Boolean(props.disabled)}
                        onSave={(key) => props.onChange({ dshKey: key })}
                    />
                ) : null}
            </div>
            {source.claude ? (
                <>
                    <div className="px-3 py-3">
                        <FastModelField source={source} disabled={Boolean(props.disabled)} onChange={props.onChange} />
                    </div>
                    {/* A switch row, full width like every other switch in settings. */}
                    <SettingsSwitch
                        label={t('modelCatalog.gateway.context1m')}
                        checked={source.claude.context1m}
                        disabled={props.disabled}
                        onChange={(context1m) => {
                            setActionError(null)
                            void props.onChange({ context1m }).catch((err: unknown) => setActionError(messageOf(err, t)))
                        }}
                    />
                </>
            ) : null}
            <div className="px-3 py-3">
                <div className="flex flex-wrap items-center gap-2">
                    <button
                        type="button"
                        disabled={props.disabled || props.discovering}
                        onClick={() => void discover()}
                        className={SMALL_BUTTON_CLASS}
                    >
                        {props.discovering ? t('modelCatalog.gateway.discovering') : t('modelCatalog.gateway.discover')}
                    </button>
                </div>
                {actionError ? <div role="alert" className={`mt-2 text-xs ${ERROR_CLASS}`}>{actionError}</div> : null}
            </div>
        </div>
    )
}

/**
 * The last row of a gateway group: a model the gateway did not list, typed
 * by hand (the model id the gateway knows it by).
 */
export function ModelCatalogAddModelRow(props: {
    sourceName: string
    disabled?: boolean
    onAdd: (model: string) => Promise<unknown>
}) {
    const { t } = useTranslation()
    const inputId = useId()
    const [model, setModel] = useState('')
    const [saving, setSaving] = useState(false)
    const [error, setError] = useState<string | null>(null)

    async function submit() {
        if (saving) return
        const trimmed = model.trim()
        if (!trimmed) return
        setSaving(true)
        setError(null)
        try {
            await props.onAdd(trimmed)
            setModel('')
        } catch (err) {
            setError(apiErrorMessage(err, t('modelCatalog.saveError')))
        } finally {
            setSaving(false)
        }
    }

    return (
        <form
            className="flex items-center gap-2 px-3 py-2.5"
            onSubmit={(event) => {
                event.preventDefault()
                void submit()
            }}
        >
            <label htmlFor={inputId} className="sr-only">{t('modelCatalog.addModelLabel')}</label>
            <input
                id={inputId}
                type="text"
                value={model}
                maxLength={256}
                disabled={saving || props.disabled}
                placeholder={t('modelCatalog.addModelPlaceholder', { source: props.sourceName })}
                spellCheck={false}
                onChange={(event) => setModel(event.target.value)}
                className={CATALOG_TEXT_INPUT_CLASS}
            />
            <button
                type="submit"
                disabled={saving || props.disabled || model.trim().length === 0}
                className={SMALL_PRIMARY_BUTTON_CLASS}
            >
                {t('modelCatalog.addModel')}
            </button>
            {error ? <div role="alert" className={`w-full text-xs ${ERROR_CLASS}`}>{error}</div> : null}
        </form>
    )
}
