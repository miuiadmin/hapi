import type { ReactNode } from 'react'
import {
    CLAUDE_ALIAS_FAMILIES,
    type AgentModelProfile,
    type ClaudeModelConfig,
    type DshModelConfig,
    type DshModelEntry,
} from '@hapi/protocol/agentModelConfig'
import { Button } from '@/components/ui/button'
import { useTranslation } from '@/lib/use-translation'
import { SettingsFieldLabel } from './SettingsPrimitives'

export type AliasFamily = (typeof CLAUDE_ALIAS_FAMILIES)[number]

export type ClaudeForm = {
    baseUrl: string
    model: string
    subagentModel: string
    aliases: Record<AliasFamily, { model: string; name: string }>
}

/** One row of the DSH model list. The five text fields are edited; `extra` holds whatever else the entry carries. */
export type DshModelRow = {
    /** Only for React: not sent anywhere. */
    key: string
    id: string
    name: string
    contextWindow: string
    maxTokens: string
    description: string
    extra: Record<string, unknown>
}

export type DshForm = {
    baseUrl: string
    defaultModel: string
    models: DshModelRow[]
}

export type ProfileForm = {
    claude: ClaudeForm
    dsh: DshForm
}

export type DshFormError = {
    key: string
    field: 'id' | 'contextWindow' | 'maxTokens'
}

export const INPUT_CLASS = 'w-full min-w-0 rounded-lg border border-[var(--app-border)] bg-[var(--app-bg)] px-2 py-1.5 text-sm text-[var(--app-fg)] outline-none focus:border-[var(--app-link)] disabled:opacity-60'
const INVALID_CLASS = 'border-red-500 focus:border-red-500'
const HINT_CLASS = 'text-xs leading-snug text-[var(--app-hint)]'
const ERROR_TEXT_CLASS = 'text-xs text-red-600 dark:text-red-400'

const EDITED_MODEL_FIELDS: ReadonlySet<string> = new Set(['id', 'name', 'contextWindow', 'maxTokens', 'description'])

function trimmed(value: string): string | undefined {
    const next = value.trim()
    return next.length > 0 ? next : undefined
}

function newRowKey(): string {
    return Math.random().toString(36).slice(2, 10)
}

function rowFromEntry(entry: DshModelEntry): DshModelRow {
    const extra: Record<string, unknown> = {}
    for (const [field, value] of Object.entries(entry)) {
        if (!EDITED_MODEL_FIELDS.has(field) && value !== undefined) {
            extra[field] = value
        }
    }
    return {
        key: newRowKey(),
        id: entry.id,
        name: entry.name ?? '',
        contextWindow: entry.contextWindow !== undefined ? String(entry.contextWindow) : '',
        maxTokens: entry.maxTokens !== undefined ? String(entry.maxTokens) : '',
        description: entry.description ?? '',
        extra,
    }
}

export function emptyClaudeForm(): ClaudeForm {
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

export function claudeFormFromConfig(config: ClaudeModelConfig | undefined): ClaudeForm {
    const form = emptyClaudeForm()
    if (!config) return form
    form.baseUrl = config.baseUrl ?? ''
    form.model = config.model ?? ''
    form.subagentModel = config.subagentModel ?? ''
    for (const family of CLAUDE_ALIAS_FAMILIES) {
        form.aliases[family] = {
            model: config.aliases?.[family]?.model ?? '',
            name: config.aliases?.[family]?.name ?? '',
        }
    }
    return form
}

/** The form as the hub stores it. Blank fields are left out, so they change nothing. */
export function claudeFormToConfig(form: ClaudeForm): ClaudeModelConfig {
    const aliases: NonNullable<ClaudeModelConfig['aliases']> = {}
    for (const family of CLAUDE_ALIAS_FAMILIES) {
        const entry = form.aliases[family]
        const model = trimmed(entry.model)
        const name = trimmed(entry.name)
        if (model || name) {
            aliases[family] = {
                ...(model ? { model } : {}),
                ...(name ? { name } : {}),
            }
        }
    }
    const baseUrl = trimmed(form.baseUrl)
    const model = trimmed(form.model)
    const subagentModel = trimmed(form.subagentModel)
    return {
        ...(baseUrl ? { baseUrl } : {}),
        ...(model ? { model } : {}),
        ...(subagentModel ? { subagentModel } : {}),
        ...(Object.keys(aliases).length > 0 ? { aliases } : {}),
    }
}

export function emptyDshForm(): DshForm {
    return { baseUrl: '', defaultModel: '', models: [] }
}

export function dshFormFromConfig(config: DshModelConfig | undefined): DshForm {
    if (!config) return emptyDshForm()
    return {
        baseUrl: config.baseUrl ?? '',
        defaultModel: config.defaultModel ?? '',
        models: (config.models ?? []).map(rowFromEntry),
    }
}

/**
 * The form as the hub stores it, plus what is wrong with it. A number field
 * may be blank (the entry says nothing about it) or a positive whole number.
 */
export function dshFormToConfig(form: DshForm): { config: DshModelConfig; errors: DshFormError[] } {
    const errors: DshFormError[] = []
    const models: DshModelEntry[] = []
    for (const row of form.models) {
        const id = trimmed(row.id)
        const numberField = (value: string, field: 'contextWindow' | 'maxTokens'): number | undefined => {
            const text = trimmed(value)
            if (!text) return undefined
            if (!/^\d+$/.test(text) || Number(text) <= 0) {
                errors.push({ key: row.key, field })
                return undefined
            }
            return Number(text)
        }
        const contextWindow = numberField(row.contextWindow, 'contextWindow')
        const maxTokens = numberField(row.maxTokens, 'maxTokens')
        if (!id) {
            errors.push({ key: row.key, field: 'id' })
            continue
        }
        const entry: Record<string, unknown> = { id, ...row.extra }
        const name = trimmed(row.name)
        const description = trimmed(row.description)
        const setIf = (key: string, value: string | number | undefined) => { if (value !== undefined) entry[key] = value }
        setIf('name', name)
        setIf('description', description)
        setIf('contextWindow', contextWindow)
        setIf('maxTokens', maxTokens)
        models.push(entry as DshModelEntry)
    }
    const baseUrl = trimmed(form.baseUrl)
    const defaultModel = trimmed(form.defaultModel)
    return {
        config: {
            ...(baseUrl ? { baseUrl } : {}),
            ...(defaultModel ? { defaultModel } : {}),
            ...(form.models.length > 0 ? { models } : {}),
        },
        errors,
    }
}

export function emptyProfileForm(): ProfileForm {
    return { claude: emptyClaudeForm(), dsh: emptyDshForm() }
}

export function profileFormFromConfig(profile: AgentModelProfile | undefined): ProfileForm {
    return {
        claude: claudeFormFromConfig(profile?.claude),
        dsh: dshFormFromConfig(profile?.dsh),
    }
}

/** The request shape for one profile (the defaults, or one machine's override). */
export function profileFormToConfig(form: ProfileForm): { profile: AgentModelProfile; errors: DshFormError[] } {
    const claude = claudeFormToConfig(form.claude)
    const dsh = dshFormToConfig(form.dsh)
    return {
        profile: {
            ...(Object.keys(claude).length > 0 ? { claude } : {}),
            ...(Object.keys(dsh.config).length > 0 ? { dsh: dsh.config } : {}),
        },
        errors: dsh.errors,
    }
}

/** A copy that can be edited on its own (the rows get keys of their own). */
export function cloneProfileForm(form: ProfileForm): ProfileForm {
    return {
        claude: {
            ...form.claude,
            aliases: Object.fromEntries(
                CLAUDE_ALIAS_FAMILIES.map((family) => [family, { ...form.claude.aliases[family] }])
            ) as ClaudeForm['aliases'],
        },
        dsh: {
            ...form.dsh,
            models: form.dsh.models.map((row) => ({ ...row, key: newRowKey(), extra: { ...row.extra } })),
        },
    }
}

/** Equal whatever the key order (what was saved and what the form would save may order keys differently). */
export function stableJson(value: unknown): string {
    if (Array.isArray(value)) return `[${value.map(stableJson).join(',')}]`
    if (value !== null && typeof value === 'object') {
        const record = value as Record<string, unknown>
        return `{${Object.keys(record).sort().map((key) => `${JSON.stringify(key)}:${stableJson(record[key])}`).join(',')}}`
    }
    return JSON.stringify(value)
}

export function FormTextField(props: {
    label: string
    value: string
    placeholder?: string
    hint?: string
    invalid?: boolean
    disabled?: boolean
    inputMode?: 'text' | 'numeric'
    onChange: (value: string) => void
}) {
    return (
        <label className="block min-w-0">
            <SettingsFieldLabel>{props.label}</SettingsFieldLabel>
            <input
                type="text"
                inputMode={props.inputMode ?? 'text'}
                value={props.value}
                placeholder={props.placeholder}
                disabled={props.disabled}
                spellCheck={false}
                autoComplete="off"
                aria-invalid={props.invalid || undefined}
                onChange={(event) => props.onChange(event.target.value)}
                className={`${INPUT_CLASS}${props.invalid ? ` ${INVALID_CLASS}` : ''}`}
            />
            {props.hint ? <div className={`mt-1 ${HINT_CLASS}`}>{props.hint}</div> : null}
        </label>
    )
}

export function FormErrorText(props: { children: ReactNode }) {
    return <div role="alert" className={ERROR_TEXT_CLASS}>{props.children}</div>
}

/** Everything the hub can set for Claude Code. `blankMeans` names the value a blank field falls back to (the default, in an override). */
export function ClaudeFormFields(props: {
    form: ClaudeForm
    disabled?: boolean
    blankMeans?: { baseUrl: string; model: string; subagentModel: string }
    onChange: (next: ClaudeForm) => void
}) {
    const { t } = useTranslation()
    const { form } = props
    const fallsBack = props.blankMeans ?? { baseUrl: '', model: '', subagentModel: '' }
    const set = (patch: Partial<ClaudeForm>) => props.onChange({ ...form, ...patch })
    const setAlias = (family: AliasFamily, patch: Partial<{ model: string; name: string }>) => props.onChange({
        ...form,
        aliases: { ...form.aliases, [family]: { ...form.aliases[family], ...patch } },
    })

    return (
        <div className="space-y-4">
            <FormTextField
                label={t('settings.models.baseUrl')}
                value={form.baseUrl}
                placeholder={fallsBack.baseUrl || t('settings.models.baseUrlPlaceholder')}
                disabled={props.disabled}
                onChange={(value) => set({ baseUrl: value })}
            />
            <FormTextField
                label={t('settings.models.defaultModel')}
                value={form.model}
                placeholder={fallsBack.model || t('settings.models.defaultModelPlaceholder')}
                disabled={props.disabled}
                onChange={(value) => set({ model: value })}
            />
            <FormTextField
                label={t('settings.models.subagentModel')}
                value={form.subagentModel}
                placeholder={fallsBack.subagentModel || t('settings.models.defaultModelPlaceholder')}
                disabled={props.disabled}
                onChange={(value) => set({ subagentModel: value })}
            />
            <div>
                <SettingsFieldLabel>{t('settings.models.aliasesTitle')}</SettingsFieldLabel>
                <div className="space-y-2">
                    {CLAUDE_ALIAS_FAMILIES.map((family) => (
                        <div
                            key={family}
                            className="grid grid-cols-[4.5rem_minmax(0,1fr)] items-center gap-2 sm:grid-cols-[4.5rem_minmax(0,1fr)_minmax(0,1fr)]"
                        >
                            <span className="text-sm capitalize text-[var(--app-fg)]">{family}</span>
                            <input
                                type="text"
                                aria-label={`${family} ${t('settings.models.aliasModelPlaceholder')}`}
                                value={form.aliases[family].model}
                                placeholder={t('settings.models.aliasModelPlaceholder')}
                                disabled={props.disabled}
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
                                disabled={props.disabled}
                                spellCheck={false}
                                autoComplete="off"
                                onChange={(event) => setAlias(family, { name: event.target.value })}
                                className={`${INPUT_CLASS} col-start-2 sm:col-start-3`}
                            />
                        </div>
                    ))}
                </div>
            </div>
        </div>
    )
}

/** Everything the hub can set for DSH. */
export function DshFormFields(props: {
    form: DshForm
    disabled?: boolean
    errors: DshFormError[]
    /** True where a blank list means "the default list" (a machine override). */
    blankListMeansDefault?: boolean
    /** The values blank fields fall back to (the defaults, in an override); shown as placeholders. */
    blankMeans?: { baseUrl: string; defaultModel: string }
    onChange: (next: DshForm) => void
}) {
    const { t } = useTranslation()
    const { form } = props
    const set = (patch: Partial<DshForm>) => props.onChange({ ...form, ...patch })
    const updateRow = (key: string, patch: Partial<DshModelRow>) => set({
        models: form.models.map((row) => (row.key === key ? { ...row, ...patch, key: row.key } : row)),
    })

    return (
        <div className="space-y-4">
            <FormTextField
                label={t('settings.models.dshBaseUrl')}
                value={form.baseUrl}
                placeholder={props.blankMeans?.baseUrl || t('settings.models.baseUrlPlaceholder')}
                disabled={props.disabled}
                onChange={(value) => set({ baseUrl: value })}
            />
            <FormTextField
                label={t('settings.models.dshDefaultModel')}
                value={form.defaultModel}
                placeholder={props.blankMeans?.defaultModel || t('settings.models.defaultModelPlaceholder')}
                disabled={props.disabled}
                onChange={(value) => set({ defaultModel: value })}
            />
            <div>
                <SettingsFieldLabel>{t('settings.models.dshModelsTitle')}</SettingsFieldLabel>
                {form.models.length === 0 ? (
                    <div className={HINT_CLASS}>
                        {props.blankListMeansDefault ? t('settings.models.dshModelsInherit') : t('settings.models.dshModelsEmpty')}
                    </div>
                ) : null}
                <div className="space-y-2">
                    {form.models.map((row, index) => {
                        const rowErrors = props.errors.filter((error) => error.key === row.key)
                        const has = (field: DshFormError['field']) => rowErrors.some((error) => error.field === field)
                        const advanced = Object.keys(row.extra)
                        return (
                            <div key={row.key} className="rounded-lg border border-[var(--app-border)] p-2">
                                <div className="mb-2 flex min-h-8 items-center justify-between gap-2">
                                    <span className="text-xs font-medium text-[var(--app-hint)]">{t('settings.models.dshModelNumber', { number: index + 1 })}</span>
                                    <button
                                        type="button"
                                        disabled={props.disabled}
                                        aria-label={`${t('settings.models.dshRemoveModel')} ${row.id || index + 1}`}
                                        onClick={() => set({ models: form.models.filter((candidate) => candidate.key !== row.key) })}
                                        className="rounded-md px-2 py-1 text-xs text-red-600 hover:bg-[var(--app-subtle-bg)] disabled:opacity-50 dark:text-red-400"
                                    >
                                        {t('settings.models.dshRemoveModel')}
                                    </button>
                                </div>
                                <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                                    <FormTextField
                                        label={t('settings.models.dshModelId')}
                                        value={row.id}
                                        placeholder={t('settings.models.dshModelIdPlaceholder')}
                                        invalid={has('id')}
                                        disabled={props.disabled}
                                        onChange={(value) => updateRow(row.key, { id: value })}
                                    />
                                    <FormTextField
                                        label={t('settings.models.dshModelName')}
                                        value={row.name}
                                        placeholder={t('settings.models.aliasNamePlaceholder')}
                                        disabled={props.disabled}
                                        onChange={(value) => updateRow(row.key, { name: value })}
                                    />
                                    <FormTextField
                                        label={t('settings.models.dshModelContextWindow')}
                                        value={row.contextWindow}
                                        placeholder={t('settings.models.dshModelNumberPlaceholder')}
                                        inputMode="numeric"
                                        invalid={has('contextWindow')}
                                        disabled={props.disabled}
                                        onChange={(value) => updateRow(row.key, { contextWindow: value })}
                                    />
                                    <FormTextField
                                        label={t('settings.models.dshModelMaxTokens')}
                                        value={row.maxTokens}
                                        placeholder={t('settings.models.dshModelNumberPlaceholder')}
                                        inputMode="numeric"
                                        invalid={has('maxTokens')}
                                        disabled={props.disabled}
                                        onChange={(value) => updateRow(row.key, { maxTokens: value })}
                                    />
                                </div>
                                <div className="mt-3">
                                    <FormTextField
                                        label={t('settings.models.dshModelDescription')}
                                        value={row.description}
                                        placeholder={t('settings.models.dshModelDescriptionPlaceholder')}
                                        disabled={props.disabled}
                                        onChange={(value) => updateRow(row.key, { description: value })}
                                    />
                                </div>
                                {advanced.length > 0 ? (
                                    // break-all: a long key list must wrap on a narrow screen
                                    <div className={`mt-1 break-all ${HINT_CLASS}`}>
                                        {t('settings.models.dshAdvanced', { fields: advanced.join(', ') })}
                                    </div>
                                ) : null}
                                {rowErrors.length > 0 ? (
                                    <div role="alert" className={`mt-1 ${ERROR_TEXT_CLASS}`}>
                                        {rowErrors.some((error) => error.field === 'id') ? t('settings.models.error.modelIdRequired') : null}
                                        {rowErrors.some((error) => error.field !== 'id') ? t('settings.models.error.notPositiveInteger') : null}
                                    </div>
                                ) : null}
                            </div>
                        )
                    })}
                </div>
                <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={props.disabled}
                    className="mt-2"
                    onClick={() => set({ models: [...form.models, { key: newRowKey(), id: '', name: '', contextWindow: '', maxTokens: '', description: '', extra: {} }] })}
                >
                    {t('settings.models.dshAddModel')}
                </Button>
            </div>
        </div>
    )
}
