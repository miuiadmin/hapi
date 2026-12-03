import { render, screen, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'
import { I18nProvider } from '@/lib/i18n-context'
import SettingsModelsPage from './models'

const getAgentModelConfig = vi.fn()
const updateAgentModelConfig = vi.fn()
const reapplyAgentModelConfig = vi.fn()

vi.mock('@/lib/app-context', () => ({
    useAppContext: () => ({ api: { getAgentModelConfig, updateAgentModelConfig, reapplyAgentModelConfig } }),
}))

function renderPage() {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    render(
        <QueryClientProvider client={queryClient}>
            <I18nProvider>
                <SettingsModelsPage />
            </I18nProvider>
        </QueryClientProvider>,
    )
}

const savedConfig = {
    revision: 1,
    updatedAt: 1000,
    defaults: {
        claude: {
            baseUrl: 'https://llm.example.com',
            model: 'glm-5.4[1m]',
            aliases: {
                opus: { model: 'glm-5.4[1m]', name: 'glm-5.4' },
            },
        },
    },
}

describe('SettingsModelsPage', () => {
    it('shows the inert notice and no machine rows before the first save', async () => {
        getAgentModelConfig.mockResolvedValue({ config: null, machines: [] })
        renderPage()

        await waitFor(() => {
            expect(screen.getByText(/not configured yet/i)).toBeInTheDocument()
        })
        expect(screen.getByText(/No machines registered yet/i)).toBeInTheDocument()
        expect(screen.getByRole('button', { name: /save and sync/i })).toHaveClass('bg-[var(--app-button)]')
    })

    it('fills the form from the saved config and lists per-machine sync state with drift details', async () => {
        getAgentModelConfig.mockResolvedValue({
            config: savedConfig,
            machines: [
                {
                    machineId: 'm1',
                    name: 'Home Mac',
                    host: 'home.local',
                    online: true,
                    capable: true,
                    state: 'synced',
                    appliedRevision: 1,
                    targetRevision: 1,
                    lastSyncAt: 1000,
                    lastError: null,
                    flavors: { claude: { state: 'synced' } },
                },
                {
                    machineId: 'm2',
                    name: 'Company Mac',
                    online: true,
                    capable: true,
                    state: 'drifted',
                    appliedRevision: 1,
                    targetRevision: 1,
                    lastSyncAt: 1000,
                    lastError: null,
                    flavors: { claude: { state: 'drifted', driftedKeys: ['ANTHROPIC_BASE_URL'] } },
                },
                {
                    machineId: 'm3',
                    name: 'Old runner',
                    online: true,
                    capable: false,
                    state: 'needs-upgrade',
                    appliedRevision: null,
                    targetRevision: 1,
                    lastSyncAt: null,
                    lastError: null,
                    flavors: {},
                },
            ],
        })
        renderPage()

        await waitFor(() => {
            expect(screen.getByText('Revision v1')).toBeInTheDocument()
        })
        expect(screen.getAllByText(/Applied v1/)).toHaveLength(2)
        expect((screen.getByLabelText(/Base URL/i) as HTMLInputElement).value).toBe('https://llm.example.com')
        expect((screen.getByLabelText(/Default model/i) as HTMLInputElement).value).toBe('glm-5.4[1m]')
        expect((screen.getByLabelText('opus Model ID') as HTMLInputElement).value).toBe('glm-5.4[1m]')
        expect(screen.getByText('Home Mac')).toBeInTheDocument()
        expect(screen.getByText('Synced')).toBeInTheDocument()
        expect(screen.getByText('Drifted')).toBeInTheDocument()
        expect(screen.getByText('Changed locally: ANTHROPIC_BASE_URL')).toBeInTheDocument()
        expect(screen.getByText('Needs upgrade')).toBeInTheDocument()
        expect(screen.getAllByRole('button', { name: /reapply/i })).toHaveLength(1)
    })

    it('withholds Reapply when the token was swapped together with the endpoint', async () => {
        getAgentModelConfig.mockResolvedValue({
            config: savedConfig,
            machines: [
                {
                    machineId: 'm1',
                    name: 'Home Mac',
                    online: true,
                    capable: true,
                    state: 'drifted',
                    appliedRevision: 1,
                    targetRevision: 1,
                    lastSyncAt: 1000,
                    lastError: null,
                    flavors: {
                        claude: { state: 'drifted', driftedKeys: ['ANTHROPIC_BASE_URL'], credentialChanged: true },
                    },
                },
            ],
        })
        renderPage()

        await waitFor(() => {
            expect(screen.getByText(/API token also changed locally/i)).toBeInTheDocument()
        })
        expect(screen.getByRole('button', { name: /reapply/i })).toBeDisabled()
    })
})
