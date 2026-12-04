import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type {
    AgentModelConfigMachineStatus,
    AgentModelConfigStatusResponse,
    PreviewAgentModelConfigResponse,
} from '@hapi/protocol/agentModelConfig'
import { I18nProvider } from '@/lib/i18n-context'
import SettingsModelsPage from './models'

const getAgentModelConfig = vi.fn()
const updateAgentModelConfig = vi.fn()
const previewAgentModelConfig = vi.fn()
const reapplyAgentModelConfig = vi.fn()
const inspectAgentModelConfig = vi.fn()

vi.mock('@/lib/app-context', () => ({
    useAppContext: () => ({
        api: { getAgentModelConfig, updateAgentModelConfig, previewAgentModelConfig, reapplyAgentModelConfig, inspectAgentModelConfig },
    }),
}))

function makeMachine(machineId: string, name: string, overrides: Partial<AgentModelConfigMachineStatus> = {}): AgentModelConfigMachineStatus {
    return {
        machineId,
        name,
        host: `${machineId}.local`,
        online: true,
        capable: true,
        state: 'synced',
        appliedRevision: 1,
        targetRevision: 1,
        lastSyncAt: 1000,
        lastError: null,
        flavors: { claude: { state: 'synced' } },
        ...overrides,
    }
}

const SAVED: NonNullable<AgentModelConfigStatusResponse['config']> = {
    revision: 1,
    updatedAt: 1000,
    defaults: {
        claude: {
            baseUrl: 'https://llm.example.com',
            model: 'glm-5.4[1m]',
            subagentModel: 'glm-5.4[1m]',
            aliases: { opus: { model: 'glm-5.4[1m]', name: 'glm-5.4' } },
        },
        dsh: {
            baseUrl: 'https://llm.example.com',
            defaultModel: 'glm-5.3',
            models: [
                { id: 'glm-5.4', name: 'GLM-5.4', contextWindow: 1000000, maxTokens: 131072 },
                { id: 'glm-5.3', name: 'GLM-5.3', systemPromptUpdate: 'in-history' },
            ],
        },
    },
    machineOverrides: {
        'm-work': { claude: { baseUrl: 'https://work.example.com' } },
    },
}

const STATUS: AgentModelConfigStatusResponse = {
    config: SAVED,
    machines: [
        makeMachine('m-home', 'Home Mac'),
        makeMachine('m-work', 'Company Mac'),
        makeMachine('m-old', 'Old runner', { capable: false, state: 'needs-upgrade', appliedRevision: null }),
        makeMachine('m-away', 'Away', { online: false, state: 'offline' }),
    ],
}

const PREVIEW: PreviewAgentModelConfigResponse = {
    revision: 2,
    machines: [
        {
            machineId: 'm-home', name: 'Home Mac', online: true, capable: true, outcome: 'previewed',
            flavors: { claude: { flavor: 'claude', state: 'synced', changedKeys: ['ANTHROPIC_MODEL'], files: [] } },
        },
        { machineId: 'm-away', name: 'Away', online: false, capable: true, outcome: 'offline', flavors: {} },
    ],
}

function renderPage() {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    return render(
        <QueryClientProvider client={queryClient}>
            <I18nProvider>
                <SettingsModelsPage />
            </I18nProvider>
        </QueryClientProvider>,
    )
}

const input = (label: string | RegExp) => screen.getByLabelText(label) as HTMLInputElement
const saveButton = () => screen.getByRole('button', { name: /Preview and save/i })

describe('SettingsModelsPage', () => {
    beforeEach(() => {
        vi.clearAllMocks()
        getAgentModelConfig.mockResolvedValue(STATUS)
        previewAgentModelConfig.mockResolvedValue(PREVIEW)
        updateAgentModelConfig.mockResolvedValue({ config: { ...SAVED, revision: 2 }, machines: STATUS.machines })
    })

    afterEach(cleanup)

    it('says nothing is configured and offers nothing to save before the first save', async () => {
        getAgentModelConfig.mockResolvedValue({ config: null, machines: [] })
        renderPage()

        expect(await screen.findByText(/Not configured yet/)).toBeInTheDocument()
        expect(screen.getByText('No machines registered yet.')).toBeInTheDocument()
        expect(saveButton()).toBeDisabled()
        expect(screen.getByText('Nothing is pushed to any machine until the first save.')).toBeInTheDocument()
        expect(screen.getByRole('radio', { name: 'Defaults (every machine)' })).toHaveAttribute('aria-checked', 'true')
    })

    it('fills both forms from the saved configuration and lists what each machine has', async () => {
        renderPage()

        expect(await screen.findByText('Revision v1')).toBeInTheDocument()
        expect(input(/Base URL \(ANTHROPIC_BASE_URL\)/).value).toBe('https://llm.example.com')
        expect(input('Default model (ANTHROPIC_MODEL)').value).toBe('glm-5.4[1m]')
        expect(input('opus Model ID').value).toBe('glm-5.4[1m]')
        expect(screen.getAllByLabelText('Model ID').map((field) => (field as HTMLInputElement).value)).toEqual(['glm-5.4', 'glm-5.3'])
        // A field the form does not edit is kept, and said to be kept.
        expect(screen.getByText('Kept as it is: systemPromptUpdate')).toBeInTheDocument()

        // Home, Company and Away have applied v1; the old runner never did.
        expect(screen.getAllByText(/Applied v1/)).toHaveLength(3)
        expect(screen.getByText('Home Mac')).toBeInTheDocument()
        expect(screen.getAllByText('Synced').length).toBeGreaterThanOrEqual(2)
        expect(screen.getByText('Needs upgrade')).toBeInTheDocument()
        expect(screen.getByText('Offline')).toBeInTheDocument()
        // Nothing is edited, so there is nothing to save.
        expect(saveButton()).toBeDisabled()
        expect(screen.getByText('Saved (v1)')).toBeInTheDocument()
    })

    it('names the keys that were changed on a machine and reapplies on request', async () => {
        // Drifted when the page loads; in sync on every later read, after the reapply below.
        getAgentModelConfig.mockResolvedValue({ config: SAVED, machines: [makeMachine('m-home', 'Home Mac')] })
        getAgentModelConfig.mockResolvedValueOnce({
            config: SAVED,
            machines: [
                makeMachine('m-home', 'Home Mac', {
                    state: 'drifted',
                    flavors: { claude: { state: 'drifted', driftedKeys: ['ANTHROPIC_BASE_URL'] } },
                }),
            ],
        })
        reapplyAgentModelConfig.mockResolvedValue({
            machine: makeMachine('m-home', 'Home Mac'),
            applyResult: { ok: true, revision: 1, appliedAt: 2000, flavors: {} },
        })
        renderPage()

        // Once for the machine and once in its Claude line.
        expect(await screen.findAllByText('Drifted')).toHaveLength(2)
        // The Claude line says which key; it is its own span after the state.
        expect(screen.getByText((content) => content.trim() === '— Changed locally: ANTHROPIC_BASE_URL')).toBeInTheDocument()

        fireEvent.click(screen.getByRole('button', { name: 'Reapply' }))

        await waitFor(() => expect(reapplyAgentModelConfig).toHaveBeenCalledWith('m-home'))
        expect(await screen.findAllByText('Synced')).toHaveLength(2)
        await waitFor(() => expect(screen.queryAllByText('Drifted')).toHaveLength(0))
    })

    it('withholds Reapply when the token was swapped together with the endpoint', async () => {
        getAgentModelConfig.mockResolvedValue({
            config: SAVED,
            machines: [
                makeMachine('m-home', 'Home Mac', {
                    state: 'drifted',
                    flavors: { claude: { state: 'drifted', driftedKeys: ['ANTHROPIC_BASE_URL'], credentialChanged: true } },
                }),
            ],
        })
        renderPage()

        expect(await screen.findByText(/API token also changed locally/)).toBeInTheDocument()
        expect(screen.getByRole('button', { name: 'Reapply' })).toBeDisabled()
    })

    it('shows a flavor a machine cannot support, with the reason and without a Reapply that cannot help', async () => {
        getAgentModelConfig.mockResolvedValue({
            config: SAVED,
            machines: [
                makeMachine('m-home', 'Home Mac', {
                    state: 'unsupported',
                    flavors: {
                        claude: { state: 'synced' },
                        dsh: { state: 'unsupported', note: 'HAPI_DSH_ACP_COMMAND names a custom DSH server' },
                    },
                }),
            ],
        })
        renderPage()

        expect(await screen.findAllByText('Not supported on this machine')).toHaveLength(2)
        expect(screen.getByText((content) => content.trim() === '— HAPI_DSH_ACP_COMMAND names a custom DSH server')).toBeInTheDocument()
        expect(screen.getByText('DSH', { selector: 'span.font-medium' })).toBeInTheDocument()
        expect(screen.queryByRole('button', { name: 'Reapply' })).toBeNull()
    })

    it('asks before saving, shows what each machine would change, and saves only on confirmation', async () => {
        renderPage()
        await screen.findByText('Revision v1')

        fireEvent.change(input('Default model (ANTHROPIC_MODEL)'), { target: { value: 'glm-next[1m]' } })
        expect(screen.getByText('There are unsaved changes.')).toBeInTheDocument()
        expect(saveButton()).toBeEnabled()

        fireEvent.click(saveButton())

        const dialog = await screen.findByRole('dialog', { name: 'Before saving' })
        expect(previewAgentModelConfig).toHaveBeenCalledTimes(1)
        const request = previewAgentModelConfig.mock.calls[0]![0] as { defaults: { claude: { model: string } }; machineOverrides: Record<string, unknown> }
        expect(request.defaults.claude.model).toBe('glm-next[1m]')
        // An override that was saved earlier is sent back as it was.
        expect(request.machineOverrides).toEqual(SAVED.machineOverrides)
        expect(within(dialog).getByText('Home Mac')).toBeInTheDocument()
        expect(within(dialog).getByText('ANTHROPIC_MODEL')).toBeInTheDocument()
        expect(within(dialog).getByText('offline, catches up when it connects')).toBeInTheDocument()
        expect(updateAgentModelConfig).not.toHaveBeenCalled()

        fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }))

        await waitFor(() => expect(updateAgentModelConfig).toHaveBeenCalledTimes(1))
        expect((updateAgentModelConfig.mock.calls[0]![0] as { defaults: unknown }).defaults).toEqual(request.defaults)
        await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Before saving' })).toBeNull())
        expect(await screen.findByText('Saved (v2)')).toBeInTheDocument()
    })

    it('keeps the form open when the preview fails and saves nothing', async () => {
        previewAgentModelConfig.mockRejectedValue(new Error('HTTP 503'))
        renderPage()
        await screen.findByText('Revision v1')

        fireEvent.change(input(/Base URL \(ANTHROPIC_BASE_URL\)/), { target: { value: 'https://new.example.com' } })
        fireEvent.click(saveButton())

        const dialog = await screen.findByRole('dialog', { name: 'Before saving' })
        expect(await within(dialog).findByRole('alert')).toHaveTextContent('The preview could not be completed · HTTP 503')
        expect(within(dialog).getByRole('button', { name: 'Save' })).toBeDisabled()
        expect(updateAgentModelConfig).not.toHaveBeenCalled()
    })

    it('refuses to save a DSH model whose numbers are not positive whole numbers', async () => {
        renderPage()
        await screen.findByText('Revision v1')

        fireEvent.click(screen.getByRole('button', { name: 'Add a model' }))
        const ids = screen.getAllByLabelText('Model ID')
        fireEvent.change(ids[2]!, { target: { value: 'glm-new' } })
        fireEvent.change(screen.getAllByLabelText('Context window (tokens)')[2]!, { target: { value: 'abc' } })

        expect(await screen.findByText('Context window and max output must be positive whole numbers, or blank.')).toBeInTheDocument()
        expect(screen.getByText('Fix the 1 highlighted fields before saving.')).toBeInTheDocument()
        expect(saveButton()).toBeDisabled()
    })

    it('says so when a model has no ID', async () => {
        renderPage()
        await screen.findByText('Revision v1')

        fireEvent.click(screen.getByRole('button', { name: 'Add a model' }))

        expect(await screen.findByText('Every model needs an ID.')).toBeInTheDocument()
        expect(saveButton()).toBeDisabled()
    })

    it('edits one machine\'s override apart from the defaults', async () => {
        renderPage()
        await screen.findByText('Revision v1')

        fireEvent.click(screen.getByRole('radio', { name: 'Per-machine overrides' }))

        const picker = screen.getByLabelText('Machine') as HTMLSelectElement
        expect(Array.from(picker.options).map((option) => option.textContent)).toEqual(['Home Mac', 'Company Mac', 'Old runner', 'Away'])
        // Home Mac has no override yet: its fields are blank and say that blanks mean the defaults.
        expect(input(/Base URL \(ANTHROPIC_BASE_URL\)/).value).toBe('')
        expect(input(/Base URL \(ANTHROPIC_BASE_URL\)/).placeholder).toBe('https://llm.example.com')
        expect(input(/Base URL \(baseURL\)/).placeholder).toBe('https://llm.example.com')
        expect(screen.getByText('The list is empty: this machine uses the default list.')).toBeInTheDocument()

        fireEvent.change(input(/Base URL \(ANTHROPIC_BASE_URL\)/), { target: { value: 'https://home.example.com' } })

        // Company Mac's saved override is there to be seen.
        fireEvent.change(picker, { target: { value: 'm-work' } })
        expect(input(/Base URL \(ANTHROPIC_BASE_URL\)/).value).toBe('https://work.example.com')

        fireEvent.click(saveButton())
        await screen.findByRole('dialog', { name: 'Before saving' })
        const request = previewAgentModelConfig.mock.calls[0]![0] as { machineOverrides: Record<string, { claude?: { baseUrl?: string } }> }
        expect(request.machineOverrides).toEqual({
            'm-work': { claude: { baseUrl: 'https://work.example.com' } },
            'm-home': { claude: { baseUrl: 'https://home.example.com' } },
        })
    })

    it('takes a machine\'s current values into the form without saving', async () => {
        inspectAgentModelConfig.mockResolvedValue({
            claude: {
                filePath: '/home/me/.claude/settings.json',
                exists: true,
                managedEnv: { ANTHROPIC_BASE_URL: 'https://machine.example.com', ANTHROPIC_MODEL: 'machine-model' },
                credentialPresent: true,
            },
            dsh: {
                supported: true,
                command: 'dsh',
                args: ['--profile', 'acp'],
                profile: 'acp',
                overlayActive: false,
                envBaseUrl: 'https://env.example.com',
                provider: 'deepseek-official',
                model: 'glm-machine',
                models: [{ id: 'glm-machine', name: 'GLM machine' }],
                baseURL: null,
                ownProvider: 'deepseek-official',
                ownModel: 'glm-machine',
                ownModels: [{ id: 'glm-machine', name: 'GLM machine' }],
                ownBaseURL: null,
                uncarriableKeys: [],
            },
        })
        renderPage()
        await screen.findByText('Revision v1')

        fireEvent.click(screen.getAllByRole('button', { name: 'What this machine has now' })[0]!)

        const dialog = await screen.findByRole('dialog', { name: 'What Home Mac has now' })
        expect(await within(dialog).findByText('https://machine.example.com')).toBeInTheDocument()
        expect(within(dialog).getByText('API token: set (not shown)')).toBeInTheDocument()
        expect(within(dialog).getByText('https://env.example.com (from DEEPSEEK_BASE_URL)')).toBeInTheDocument()

        fireEvent.click(within(dialog).getByRole('button', { name: 'Use these values as the defaults' }))

        await waitFor(() => expect(screen.queryByRole('dialog', { name: 'What Home Mac has now' })).toBeNull())
        expect(input(/Base URL \(ANTHROPIC_BASE_URL\)/).value).toBe('https://machine.example.com')
        expect(input(/Base URL \(baseURL\)/).value).toBe('https://env.example.com')
        expect(screen.getAllByLabelText('Model ID').map((field) => (field as HTMLInputElement).value)).toEqual(['glm-machine'])
        expect(screen.getByText('These values are in the form now. Nothing is saved yet.')).toBeInTheDocument()
        expect(updateAgentModelConfig).not.toHaveBeenCalled()
    })
})
