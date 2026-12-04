import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import type { ApiClient } from '@/api/client'
import type { Session } from '@/types/api'
import { en } from '@/lib/locales'
import { I18nProvider } from '@/lib/i18n-context'
import { ToastProvider } from '@/lib/toast-context'
import { AppContextProvider } from '@/lib/app-context'
import type { ModelOption } from './AssistantChat/modelOptions'
import { MODEL_PICKER_SHOW_MORE_VALUE } from './AssistantChat/modelOptions'
import { SessionChat } from './SessionChat'

type ComposerProps = {
    availableModelOptions?: ModelOption[]
    onShowMoreModels?: () => void
}

const state = vi.hoisted(() => ({ captured: null as ComposerProps | null }))

vi.mock('@tanstack/react-router', async (importOriginal) => ({
    ...(await importOriginal<Record<string, unknown>>()),
    useNavigate: () => async () => {}
}))

vi.mock('@/components/AssistantChat/HappyComposer', () => ({
    HappyComposer: (props: ComposerProps) => {
        state.captured = props
        return null
    }
}))

// The machine's Claude model list, as the hub answers it from the shared catalog.
const claudeModels = vi.hoisted(() => ({ rows: [] as unknown[] }))
vi.mock('@/hooks/queries/useClaudeModels', () => ({
    useClaudeModels: () => ({ availableModels: claudeModels.rows, catalogRevision: 7 }),
}))

class ResizeObserverStub {
    observe() {}
    unobserve() {}
    disconnect() {}
}
if (typeof globalThis.ResizeObserver === 'undefined') {
    ;(globalThis as Record<string, unknown>).ResizeObserver = ResizeObserverStub
}
if (typeof Element.prototype.scrollTo !== 'function') {
    Element.prototype.scrollTo = function scrollTo() {}
}

const api = {
    getSessionDshModels: vi.fn(async () => ({ success: true, availableModels: [] })),
} as unknown as ApiClient

const tokenOf = (namespace: 'default' | 'tenant') => `x.${btoa(JSON.stringify({ ns: namespace }))}.x`

function renderChat(token: string, model = 'src_home001:glm-5.4') {
    const session = {
        id: 'ses-model-catalog',
        active: true,
        thinking: false,
        activeTurnStartedAt: null,
        machineId: 'home-mac',
        model,
        metadata: { flavor: 'claude', modelSourceId: 'src_home001' },
        agentState: { controlledByUser: false, requests: {}, completedRequests: {} },
    } as unknown as Session
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, refetchInterval: false } } })
    render(
        <QueryClientProvider client={queryClient}>
            <AppContextProvider value={{ api, token, baseUrl: '' }}>
                <I18nProvider>
                    <ToastProvider>
                        <SessionChat
                            api={api}
                            session={session}
                            messages={[]}
                            messagesWarning={null}
                            hasMoreMessages={false}
                            isSyncingTail={false}
                            isCatchingUpFromCache={false}
                            cachedTailFirstFrame={false}
                            isLoadingMoreMessages={false}
                            isSending={false}
                            viewMode="tail"
                            messagesVersion={0}
                            historyVersion={0}
                            tailRevision={0}
                            onBack={() => {}}
                            onRefresh={async () => {}}
                            onLoadMore={async () => 'terminal-stop' as never}
                            onCancelLoadMore={() => {}}
                            onSend={async () => false}
                            onViewModeChange={() => {}}
                            onJumpToTail={() => {}}
                        />
                    </ToastProvider>
                </I18nProvider>
            </AppContextProvider>
        </QueryClientProvider>,
    )
}

afterEach(() => {
    cleanup()
    state.captured = null
})

describe('SessionChat model picker fed by the hub model catalog', () => {
    beforeEach(() => {
        claudeModels.rows = [
            { value: 'default', displayName: 'Default', sourceId: 'src_home001', sourceName: 'Home', available: true },
            { value: 'src_home001:glm-5.4', displayName: 'glm-5.4', sourceId: 'src_home001', sourceName: 'Home', available: true },
            { value: 'src_work001:qwen4-max', displayName: 'qwen4-max', sourceId: 'src_work001', sourceName: 'Company', available: true },
            { value: 'src_work001:qwen4-ultra', displayName: 'qwen4-ultra', sourceId: 'src_work001', sourceName: 'Company', available: false, unavailableReason: 'http-401' },
        ]
    })

    it('hands the composer the rows by gateway, the unreachable one greyed with its reason, and the show-more row last', async () => {
        renderChat(tokenOf('default'))
        await waitFor(() => expect(state.captured?.availableModelOptions).toBeDefined())

        const options = state.captured!.availableModelOptions!
        expect(options.map((option) => [option.value, option.group])).toEqual([
            [null, undefined],
            ['src_home001:glm-5.4', 'Home'],
            ['src_work001:qwen4-max', 'Company'],
            ['src_work001:qwen4-ultra', 'Company'],
            [MODEL_PICKER_SHOW_MORE_VALUE, undefined],
        ])
        expect(options[3]).toMatchObject({ disabled: true, disabledReason: en['modelCatalog.reason.badKey'] })
        expect(options[4]).toMatchObject({ label: en['composer.modelPicker.showMore'], isMoreRow: true })
        // The session stands on its model's row, found by the value the session names.
        expect(options.filter((option) => option.isCurrent).map((option) => option.value)).toEqual(['src_home001:glm-5.4'])
        expect(typeof state.captured?.onShowMoreModels).toBe('function')
    })

    it('finds the current row by gateway and model when the session names the model alone', async () => {
        // A session from before the list: its model has no gateway prefix, the source sits in its metadata.
        renderChat(tokenOf('default'), 'glm-5.4')
        await waitFor(() => expect(state.captured?.availableModelOptions).toBeDefined())
        expect(state.captured!.availableModelOptions!.find((option) => option.isCurrent)?.value).toBe('src_home001:glm-5.4')
    })

    it('gives the show-more row, and the way into the catalog, to the hub owner only', async () => {
        renderChat(tokenOf('tenant'))
        await waitFor(() => expect(state.captured?.availableModelOptions).toBeDefined())

        const options = state.captured!.availableModelOptions!
        expect(options.some((option) => option.isMoreRow)).toBe(false)
        expect(state.captured?.onShowMoreModels).toBeUndefined()
        // The rows themselves are the same list.
        expect(options.map((option) => option.value)).toEqual([null, 'src_home001:glm-5.4', 'src_work001:qwen4-max', 'src_work001:qwen4-ultra'])
    })

    it('opens the catalog dialog from the picker\'s show-more row', async () => {
        renderChat(tokenOf('default'))
        await waitFor(() => expect(state.captured?.onShowMoreModels).toBeTypeOf('function'))

        await act(async () => {
            state.captured!.onShowMoreModels!()
        })

        expect(await screen.findByRole('dialog', { name: en['modelCatalog.dialogTitle'] })).toBeInTheDocument()
        fireEvent.click(screen.getByRole('button', { name: en['button.close'] }))
        await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    })
})
