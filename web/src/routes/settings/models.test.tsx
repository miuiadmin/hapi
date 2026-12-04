import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type {
    ModelCatalogMachineStatus,
    ModelCatalogModel,
    ModelCatalogSourceView,
    ModelCatalogStatusResponse,
} from '@hapi/protocol/modelCatalog'
import { I18nProvider } from '@/lib/i18n-context'
import { queryKeys } from '@/lib/query-keys'
import SettingsModelsPage from './models'

const getModelCatalog = vi.fn()
const setModelCatalogModelsShown = vi.fn()
const updateModelCatalogSource = vi.fn()
const addModelCatalogModel = vi.fn()
const updateModelCatalogModel = vi.fn()
const discoverModelCatalogSource = vi.fn()
const recollectModelCatalogMachine = vi.fn()
const probeModelCatalogMachine = vi.fn()
const deleteModelCatalog = vi.fn()
const navigateMock = vi.fn()

vi.mock('@/lib/app-context', () => ({
    useAppContext: () => ({
        api: {
            getModelCatalog,
            setModelCatalogModelsShown,
            updateModelCatalogSource,
            addModelCatalogModel,
            updateModelCatalogModel,
            discoverModelCatalogSource,
            recollectModelCatalogMachine,
            probeModelCatalogMachine,
            deleteModelCatalog,
        },
    }),
}))

vi.mock('@tanstack/react-router', () => ({
    useNavigate: () => navigateMock,
}))

const HOME: ModelCatalogSourceView = {
    id: 'src_home001',
    name: 'Home gateway',
    baseUrl: 'https://home.example.com',
    claudeKeyHint: '••••home',
    dshKeyHint: '••••homed',
    claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', context1m: true, keyEdited: false },
    dsh: { keyEdited: false },
    discoveredAt: 1000,
}

const WORK: ModelCatalogSourceView = {
    id: 'src_work001',
    name: 'Work gateway',
    baseUrl: 'https://work.example.com',
    claudeKeyHint: '••••work',
    dshKeyHint: null,
    claude: { authEnvName: 'ANTHROPIC_AUTH_TOKEN', fastModel: 'qwen4-flash', context1m: false, keyEdited: true },
    discoveredAt: 1000,
}

function model(overrides: Partial<ModelCatalogModel> & Pick<ModelCatalogModel, 'id' | 'sourceId' | 'model'>): ModelCatalogModel {
    return { agents: ['claude', 'dsh'], shownInPicker: true, origin: 'machine', ...overrides }
}

const MODELS: ModelCatalogModel[] = [
    model({ id: 'm_glm54001', sourceId: 'src_home001', model: 'glm-5.4', name: 'GLM-5.4' }),
    model({ id: 'm_glm53001', sourceId: 'src_home001', model: 'glm-5.3' }),
    // Found on the gateway: listed, but not ticked until the owner ticks it.
    model({ id: 'm_glm53f001', sourceId: 'src_home001', model: 'glm-5.3-flash', agents: ['dsh'], shownInPicker: false, origin: 'discovered' }),
    model({ id: 'm_qwen00001', sourceId: 'src_work001', model: 'qwen4-max', agents: ['claude'] }),
]

const ok = { state: 'reachable', reasonCode: 'ok' } as const
const unreachable = { state: 'unreachable', reasonCode: 'network' } as const
const unauthorized = { state: 'unauthorized', reasonCode: 'http-401' } as const
const noKey = { state: 'skipped', reasonCode: 'no-key' } as const

const HOME_MAC: ModelCatalogMachineStatus = {
    machineId: 'home-mac',
    name: 'Home Mac',
    online: true,
    capable: true,
    collectedAt: 1000,
    claude: { status: 'managed' },
    dsh: { status: 'managed' },
    reachability: {
        src_home001: { claude: ok, dsh: ok, checkedAt: 1000 },
        // The company gateway is not to be reached from home.
        src_work001: { claude: unreachable, dsh: noKey, checkedAt: 1000 },
    },
}

const WORK_MAC: ModelCatalogMachineStatus = {
    machineId: 'work-mac',
    name: 'Company Mac',
    online: true,
    capable: true,
    collectedAt: 1000,
    claude: { status: 'managed' },
    dsh: { status: 'unconfigured' },
    reachability: {
        // The home gateway refuses the company machine's key.
        src_home001: { claude: unauthorized, dsh: noKey, checkedAt: 1000 },
        src_work001: { claude: ok, dsh: noKey, checkedAt: 1000 },
    },
}

function status(overrides: Partial<ModelCatalogStatusResponse> = {}): ModelCatalogStatusResponse {
    return {
        disabled: false,
        catalog: { revision: 3, updatedAt: 1000, sources: [HOME, WORK], models: MODELS },
        machines: [HOME_MAC, WORK_MAC],
        ...overrides,
    }
}

/** What the hub answers a tick with: the same status with the ticked rows changed. */
function statusAfterTick(args: { ids: string[]; shown: boolean }): ModelCatalogStatusResponse {
    return status({
        catalog: {
            revision: 4,
            updatedAt: 2000,
            sources: [HOME, WORK],
            models: MODELS.map((entry) => (args.ids.includes(entry.id) ? { ...entry, shownInPicker: args.shown } : entry)),
        },
    })
}

function renderPage() {
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const view = render(
        <QueryClientProvider client={queryClient}>
            <I18nProvider>
                <SettingsModelsPage />
            </I18nProvider>
        </QueryClientProvider>,
    )
    return { queryClient, view }
}

/** The row of one machine: its name is the first thing in it. */
const machineRow = (name: string) => screen.getByText(name).closest('div.flex.items-start') as HTMLElement
const checkbox = (name: string) => screen.getByRole('checkbox', { name }) as HTMLInputElement
const replaceKeyButtons = () => screen.getAllByRole('button', { name: 'Replace key' })
const saveButtonOf = (field: HTMLElement) => within(field.closest('form') as HTMLElement).getByRole('button', { name: 'Save' })

describe('SettingsModelsPage (the tick list)', () => {
    beforeEach(() => {
        vi.clearAllMocks()
        getModelCatalog.mockResolvedValue(status())
        setModelCatalogModelsShown.mockImplementation(async (args: { ids: string[]; shown: boolean }) => statusAfterTick(args))
        updateModelCatalogSource.mockResolvedValue(status())
        addModelCatalogModel.mockResolvedValue(status())
        updateModelCatalogModel.mockResolvedValue(status())
        discoverModelCatalogSource.mockResolvedValue(status())
        recollectModelCatalogMachine.mockResolvedValue(status())
        probeModelCatalogMachine.mockResolvedValue(status())
        deleteModelCatalog.mockResolvedValue({ disabled: true, catalog: null, machines: [HOME_MAC, WORK_MAC] })
    })

    afterEach(cleanup)

    it('says the list is turned off and stays off, and no longer promises that machines are read by themselves', async () => {
        getModelCatalog.mockResolvedValue({
            disabled: true,
            catalog: null,
            machines: [
                { ...HOME_MAC, collectedAt: null, claude: { status: 'not-collected' }, dsh: { status: 'not-collected' }, reachability: {} },
            ],
        })
        renderPage()

        expect(await screen.findByText('The model list is turned off')).toBeInTheDocument()
        expect(screen.getByText(/It stays off/)).toHaveTextContent('"Read again"')
        expect(screen.queryByText('Nothing has been read from your machines yet')).toBeNull()
        // Reading a machine again is the way back on.
        expect(within(machineRow('Home Mac')).getByRole('button', { name: 'Read again' })).toBeEnabled()
    })

    it('says the machines are read by themselves while nothing has come from them yet', async () => {
        getModelCatalog.mockResolvedValue({
            disabled: false,
            catalog: null,
            machines: [
                { ...HOME_MAC, collectedAt: null, claude: { status: 'not-collected' }, dsh: { status: 'not-collected' }, reachability: {} },
                { ...WORK_MAC, online: false, collectedAt: null, claude: { status: 'not-collected' }, dsh: { status: 'not-collected' }, reachability: {} },
            ],
        })
        renderPage()

        expect(await screen.findByText('Nothing has been read from your machines yet')).toBeInTheDocument()
        expect(screen.getByText(/Each machine is read by itself as soon as it connects/)).toHaveTextContent('"Read again"')
        // The machines are listed to be asked again; one that is away cannot be.
        expect(screen.getAllByText('Claude Code · Not read yet')).toHaveLength(2)
        expect(within(machineRow('Home Mac')).getByRole('button', { name: 'Read again' })).toBeEnabled()
        expect(within(machineRow('Company Mac')).getByRole('button', { name: 'Read again' })).toBeDisabled()
        expect(within(machineRow('Company Mac')).getByRole('button', { name: 'Test connection' })).toBeDisabled()
        expect(within(machineRow('Company Mac')).getByText('offline')).toBeInTheDocument()
        // Nothing is on, so there is nothing to turn off.
        expect(screen.queryByRole('button', { name: 'Turn off' })).toBeNull()
    })

    it('counts the gateways and the ticked models, and says whether the machines follow', async () => {
        renderPage()
        expect(await screen.findByText('2 gateways · 3 models ticked · machines in sync')).toBeInTheDocument()
    })

    it('names the machines that are still to be read', async () => {
        getModelCatalog.mockResolvedValue(status({
            machines: [HOME_MAC, { ...WORK_MAC, collectedAt: null }],
        }))
        renderPage()
        expect(await screen.findByText('2 gateways · 3 models ticked · waiting for Company Mac')).toBeInTheDocument()
    })

    it('says one gateway and one model in the singular', async () => {
        getModelCatalog.mockResolvedValue(status({
            catalog: { revision: 3, updatedAt: 1000, sources: [WORK], models: [MODELS[3]!] },
        }))
        renderPage()
        expect(await screen.findByText('1 gateway · 1 model ticked · machines in sync')).toBeInTheDocument()
    })

    it('shows one group per gateway, with its address, its keys, and the Claude Code extras', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        expect(screen.getByRole('region', { name: 'Work gateway' })).toBeInTheDocument()
        expect(screen.getByText('https://home.example.com')).toBeInTheDocument()
        expect(screen.getByText('https://work.example.com')).toBeInTheDocument()
        // Home holds a key for each agent, work only Claude Code's.
        expect(screen.getAllByText('Claude Code key')).toHaveLength(2)
        expect(screen.getByText('DSH key')).toBeInTheDocument()
        expect(replaceKeyButtons()).toHaveLength(3)
        expect(screen.getByText('••••home')).toBeInTheDocument()
        expect(screen.getByText('••••homed')).toBeInTheDocument()
        expect(screen.getByText('••••work')).toBeInTheDocument()
        // Only what Claude Code has a key for gets the fast model and the 1M switch.
        expect(screen.getAllByLabelText('Fast model')).toHaveLength(2)
        expect(screen.getAllByRole('checkbox', { name: 'Use 1M context in Claude Code' })).toHaveLength(2)
        expect(screen.getAllByRole('checkbox', { name: 'Use 1M context in Claude Code' })[0]).toBeChecked()
        // The machine list follows the gateways, each with the two ways to ask it again.
        expect(screen.getAllByRole('button', { name: 'Read again' })).toHaveLength(2)
        expect(screen.getAllByRole('button', { name: 'Test connection' })).toHaveLength(2)
    })

    it('ticks a model off, tells the hub, and refreshes what the pickers will show', async () => {
        const { queryClient } = renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })
        const invalidate = vi.spyOn(queryClient, 'invalidateQueries')

        expect(checkbox('GLM-5.4')).toBeChecked()
        fireEvent.click(checkbox('GLM-5.4'))

        await waitFor(() => expect(setModelCatalogModelsShown).toHaveBeenCalledWith({ ids: ['m_glm54001'], shown: false }))
        await waitFor(() => expect(checkbox('GLM-5.4')).not.toBeChecked())
        expect(invalidate).toHaveBeenCalledWith({ queryKey: ['machine-claude-models'] })
        expect(invalidate).toHaveBeenCalledWith({ queryKey: ['machine-dsh-models'] })
        expect(invalidate).toHaveBeenCalledWith({ queryKey: ['session-dsh-models'] })
        expect(queryClient.getQueryData<ModelCatalogStatusResponse>(queryKeys.modelCatalog)?.catalog?.models[0]?.shownInPicker).toBe(false)
    })

    it('follows the click at once and puts the tick back when the hub refuses', async () => {
        let refuse!: (error: Error) => void
        setModelCatalogModelsShown.mockImplementation(() => new Promise((_, reject) => { refuse = reject }))
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(checkbox('GLM-5.4'))
        // Optimistic: the box is cleared before the hub has answered.
        await waitFor(() => expect(checkbox('GLM-5.4')).not.toBeChecked())
        expect(checkbox('GLM-5.4')).toBeDisabled()

        await act(async () => { refuse(new Error('The hub said no')) })
        expect(await screen.findByRole('alert')).toHaveTextContent('The hub said no')
        expect(checkbox('GLM-5.4')).toBeChecked()
        expect(checkbox('GLM-5.4')).toBeEnabled()
    })

    it('ticks a model that was only listed, so it appears in the pickers', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        expect(checkbox('glm-5.3-flash')).not.toBeChecked()
        fireEvent.click(checkbox('glm-5.3-flash'))

        await waitFor(() => expect(setModelCatalogModelsShown).toHaveBeenCalledWith({ ids: ['m_glm53f001'], shown: true }))
        await waitFor(() => expect(checkbox('glm-5.3-flash')).toBeChecked())
    })

    it('ticks and unticks a whole gateway at once', async () => {
        renderPage()
        const home = await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(within(home).getByRole('button', { name: 'Tick all' }))
        await waitFor(() => expect(setModelCatalogModelsShown).toHaveBeenCalledWith({ ids: ['m_glm53f001'], shown: true }))
        await waitFor(() => expect(within(home).getByRole('button', { name: 'Untick all' })).toBeInTheDocument())

        fireEvent.click(within(home).getByRole('button', { name: 'Untick all' }))
        await waitFor(() => expect(setModelCatalogModelsShown).toHaveBeenLastCalledWith({
            ids: ['m_glm54001', 'm_glm53001', 'm_glm53f001'],
            shown: false,
        }))
    })

    it('folds a gateway and unfolds it again', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(screen.getByRole('button', { name: /Home gateway/ }))
        expect(screen.getByRole('button', { name: /Home gateway/ })).toHaveAttribute('aria-expanded', 'false')
        expect(screen.queryByRole('checkbox', { name: 'GLM-5.4' })).toBeNull()
        expect(screen.queryByText('https://home.example.com')).toBeNull()

        fireEvent.click(screen.getByRole('button', { name: /Home gateway/ }))
        expect(screen.getByRole('button', { name: /Home gateway/ })).toHaveAttribute('aria-expanded', 'true')
        expect(screen.getByRole('checkbox', { name: 'GLM-5.4' })).toBeInTheDocument()
    })

    it('searches the models and leaves out the gateways with no hit', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })
        const search = screen.getByRole('searchbox', { name: 'Search or type a model name…' })

        fireEvent.change(search, { target: { value: 'qwen' } })

        expect(screen.queryByRole('region', { name: 'Home gateway' })).toBeNull()
        expect(screen.getByRole('region', { name: 'Work gateway' })).toBeInTheDocument()
        expect(screen.getByRole('checkbox', { name: 'qwen4-max' })).toBeInTheDocument()

        fireEvent.change(search, { target: { value: 'nothing like this' } })
        expect(screen.getByText('No model matches.')).toBeInTheDocument()

        // A search also finds the models by their id, and opens every group so a hit is never folded away.
        fireEvent.change(search, { target: { value: '5.3' } })
        expect(screen.getAllByRole('checkbox')).toHaveLength(3)
        expect(screen.getByRole('checkbox', { name: 'glm-5.3-flash' })).toBeInTheDocument()
    })

    it('says next to each model which machines can use it', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        // glm-5.4 and glm-5.3: home reaches them; the home gateway refuses the company machine's key.
        expect(screen.getAllByText('Home Mac ✓')).toHaveLength(3)
        expect(screen.getAllByText('Company Mac ✗ wrong key')).toHaveLength(2)
        // qwen4-max lives on the company gateway, which home cannot connect to.
        expect(screen.getByText('Home Mac ✗ can\'t connect')).toBeInTheDocument()
        expect(screen.getByText('Company Mac ✓')).toBeInTheDocument()
        // glm-5.3-flash is for DSH only; the company machine holds no DSH key.
        expect(screen.getByText('Company Mac ✗ no key')).toBeInTheDocument()
        // An unticked model reads greyed but stays tickable.
        const unticked = checkbox('glm-5.3-flash')
        expect(unticked).toBeEnabled()
        expect(unticked.closest('div.opacity-60')).not.toBeNull()
    })

    it('says a machine that was never asked from is yet to be checked', async () => {
        getModelCatalog.mockResolvedValue(status({
            machines: [{ ...HOME_MAC, reachability: {} }, WORK_MAC],
        }))
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        expect(screen.getAllByText('Home Mac · not checked yet')).toHaveLength(4)
    })

    it('replaces a key and empties the field once the hub has it', async () => {
        updateModelCatalogSource.mockResolvedValue(status({
            catalog: { revision: 4, updatedAt: 2000, sources: [{ ...HOME, claudeKeyHint: '••••wkey' }, WORK], models: MODELS },
        }))
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(replaceKeyButtons()[0]!)
        const field = screen.getByLabelText('New key for Claude Code') as HTMLInputElement
        expect(field.type).toBe('password')
        fireEvent.change(field, { target: { value: 'sk-fake-new-key' } })
        fireEvent.click(saveButtonOf(field))

        await waitFor(() => expect(updateModelCatalogSource).toHaveBeenCalledWith('src_home001', { claudeKey: 'sk-fake-new-key' }))
        await waitFor(() => expect(screen.getByText('••••wkey')).toBeInTheDocument())
        // Gone from the page, field and all: the typed key is nowhere in the document any more.
        await waitFor(() => expect(document.body.textContent).not.toContain('sk-fake-new-key'))
        expect(screen.queryByLabelText('New key for Claude Code')).toBeNull()
    })

    it('empties the key field too when the hub will not take the key', async () => {
        updateModelCatalogSource.mockRejectedValue(new Error('That key is not accepted'))
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(replaceKeyButtons()[0]!)
        const field = screen.getByLabelText('New key for Claude Code')
        fireEvent.change(field, { target: { value: 'sk-fake-bad-key' } })
        fireEvent.click(saveButtonOf(field))

        expect(await screen.findByRole('alert')).toHaveTextContent('That key is not accepted')
        expect(document.body.textContent).not.toContain('sk-fake-bad-key')
    })

    it('saves the fast model and the 1M switch of a gateway', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        const fastModel = screen.getAllByLabelText('Fast model')[0]!
        fireEvent.change(fastModel, { target: { value: 'glm-5.3-flash' } })
        fireEvent.click(saveButtonOf(fastModel))
        await waitFor(() => expect(updateModelCatalogSource).toHaveBeenCalledWith('src_home001', { fastModel: 'glm-5.3-flash' }))

        fireEvent.click(screen.getAllByRole('checkbox', { name: 'Use 1M context in Claude Code' })[0]!)
        await waitFor(() => expect(updateModelCatalogSource).toHaveBeenCalledWith('src_home001', { context1m: false }))
    })

    it('renames a gateway', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        // The first Rename belongs to the gateway card; the others to the model rows.
        fireEvent.click(screen.getAllByRole('button', { name: 'Rename' })[0]!)
        const nameField = screen.getByLabelText('Gateway name')
        fireEvent.change(nameField, { target: { value: 'My gateway' } })
        fireEvent.click(saveButtonOf(nameField))

        await waitFor(() => expect(updateModelCatalogSource).toHaveBeenCalledWith('src_home001', { name: 'My gateway' }))
    })

    it('gives a model a name of its own', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        const glmRow = checkbox('glm-5.3').closest('div.flex.items-start') as HTMLElement
        fireEvent.click(within(glmRow).getByRole('button', { name: 'Rename' }))
        const nameField = screen.getByLabelText('Display name')
        fireEvent.change(nameField, { target: { value: 'GLM cheap' } })
        fireEvent.click(saveButtonOf(nameField))

        await waitFor(() => expect(updateModelCatalogModel).toHaveBeenCalledWith('m_glm53001', { name: 'GLM cheap' }))
    })

    it('adds a model the gateway did not list, by hand', async () => {
        renderPage()
        const home = await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.change(within(home).getByRole('textbox', { name: 'Model to add' }), { target: { value: 'glm-9-preview' } })
        fireEvent.click(within(home).getByRole('button', { name: 'Add' }))

        await waitFor(() => expect(addModelCatalogModel).toHaveBeenCalledWith({ sourceId: 'src_home001', model: 'glm-9-preview' }))
    })

    it('reads a gateway model list again', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Work gateway' })

        fireEvent.click(screen.getAllByRole('button', { name: 'Read the gateway model list' })[1]!)

        await waitFor(() => expect(discoverModelCatalogSource).toHaveBeenCalledWith('src_work001'))
    })

    it('asks a machine to be read again and to try its gateways', async () => {
        renderPage()
        await screen.findByRole('heading', { name: 'Machines' })

        expect(screen.getAllByText('Claude Code · Ready')).toHaveLength(2)
        expect(screen.getByText('DSH · Not set up on this machine')).toBeInTheDocument()

        fireEvent.click(within(machineRow('Home Mac')).getByRole('button', { name: 'Read again' }))
        await waitFor(() => expect(recollectModelCatalogMachine).toHaveBeenCalledWith('home-mac'))
        await waitFor(() => expect(within(machineRow('Home Mac')).getByRole('button', { name: 'Read again' })).toBeEnabled())

        fireEvent.click(within(machineRow('Home Mac')).getByRole('button', { name: 'Test connection' }))
        await waitFor(() => expect(probeModelCatalogMachine).toHaveBeenCalledWith('home-mac'))
    })

    it('says when asking a machine did not work', async () => {
        probeModelCatalogMachine.mockRejectedValue(new Error('Machine went away'))
        renderPage()
        await screen.findByRole('heading', { name: 'Machines' })

        fireEvent.click(screen.getAllByRole('button', { name: 'Test connection' })[0]!)

        expect(await screen.findByRole('alert')).toHaveTextContent('Machine went away')
    })

    it('turns the shared list off after asking, and the page is back to the start', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(screen.getByRole('button', { name: 'Turn off' }))
        const dialog = await screen.findByRole('dialog', { name: 'Turn off the shared model list?' })
        expect(deleteModelCatalog).not.toHaveBeenCalled()

        // The confirmation says it stays off.
        expect(dialog).toHaveTextContent('It stays off')
        fireEvent.click(within(dialog).getByRole('button', { name: 'Turn off' }))
        await waitFor(() => expect(deleteModelCatalog).toHaveBeenCalledTimes(1))
        expect(await screen.findByText('The model list is turned off')).toBeInTheDocument()
        expect(screen.queryByText('Nothing has been read from your machines yet')).toBeNull()
        expect(screen.queryByRole('region', { name: 'Home gateway' })).toBeNull()
    })

    it('leads to the advanced settings', async () => {
        renderPage()
        await screen.findByRole('region', { name: 'Home gateway' })

        fireEvent.click(screen.getByRole('button', { name: 'Advanced settings' }))
        expect(navigateMock).toHaveBeenCalledWith({ to: '/settings/models/advanced' })
    })

    it('offers a way back when the list cannot be read', async () => {
        getModelCatalog.mockRejectedValueOnce(new Error('hub down'))
        renderPage()

        expect(await screen.findByRole('alert')).toHaveTextContent('Could not read the model list')
        fireEvent.click(screen.getByRole('button', { name: 'Retry' }))

        expect(await screen.findByRole('region', { name: 'Home gateway' })).toBeInTheDocument()
    })
})
