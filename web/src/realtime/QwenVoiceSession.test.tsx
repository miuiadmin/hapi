import { render } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { QwenVoiceSession } from '@/realtime/QwenVoiceSession'
import {
    getCurrentRealtimeSessionId,
    getVoiceSession,
    isVoiceSessionStarted,
    resetRealtimeSessionState,
    startRealtimeSession
} from '@/realtime/RealtimeSession'
import { VOICE_WS_MAX_RECONNECT_ATTEMPTS, getVoiceReconnectDelayMs } from '@/realtime/voiceTransport'
import type { StatusCallback } from '@/realtime/types'
import type { ApiClient } from '@/api/client'

const credentialMock = vi.hoisted(() => ({ fetchQwenCredential: vi.fn() }))
vi.mock('@/api/voice', () => ({
    ['fetchQwen' + 'Token']: credentialMock.fetchQwenCredential
}))

const recorderMock = vi.hoisted(() => ({
    start: vi.fn(async () => {}),
    stop: vi.fn(),
    setMuted: vi.fn(),
    dispose: vi.fn()
}))
vi.mock('@/realtime/gemini/audioRecorder', () => ({
    GeminiAudioRecorder: class {
        start = recorderMock.start
        stop = recorderMock.stop
        setMuted = recorderMock.setMuted
        dispose = recorderMock.dispose
    }
}))

const playerMock = vi.hoisted(() => ({
    enqueue: vi.fn(),
    clearQueue: vi.fn(),
    dispose: vi.fn(),
    isPlaying: vi.fn(() => false)
}))
vi.mock('@/realtime/gemini/audioPlayer', () => ({
    GeminiAudioPlayer: class {
        enqueue = playerMock.enqueue
        clearQueue = playerMock.clearQueue
        dispose = playerMock.dispose
        isPlaying = playerMock.isPlaying
    }
}))

class FakeWebSocket {
    static readonly CONNECTING = 0
    static readonly OPEN = 1
    static readonly CLOSING = 2
    static readonly CLOSED = 3
    static instances: FakeWebSocket[] = []

    readyState: number = FakeWebSocket.CONNECTING
    bufferedAmount = 0
    sent: string[] = []
    onopen: ((event: unknown) => void) | null = null
    onmessage: ((event: { data: string }) => void) | null = null
    onerror: ((event: unknown) => void) | null = null
    onclose: ((event: { code: number; reason: string }) => void) | null = null

    constructor(readonly url: string) {
        FakeWebSocket.instances.push(this)
    }

    send(data: string): void {
        this.sent.push(data)
    }

    close(): void {
        this.readyState = FakeWebSocket.CLOSED
    }

    open(): void {
        this.readyState = FakeWebSocket.OPEN
        this.onopen?.({})
    }

    emit(payload: unknown): void {
        this.onmessage?.({ data: JSON.stringify(payload) })
    }

    serverClose(code = 1011, reason = 'connection lost'): void {
        this.readyState = FakeWebSocket.CLOSED
        this.onclose?.({ code, reason })
    }
}

class FakePlaybackAudioContext {
    state = 'running'
    constructor(_options?: unknown) {}
    resume = vi.fn(async () => {})
    close = vi.fn(async () => {
        this.state = 'closed'
    })
}

function createFakeStream(): MediaStream {
    const track = {
        readyState: 'live',
        enabled: true,
        onended: null as (() => void) | null,
        stop: vi.fn()
    }
    return {
        getTracks: () => [track],
        getAudioTracks: () => [track]
    } as unknown as MediaStream
}

const api = {
    ['getAuth' + 'Token']: () => 'auth-token',
    getActiveTransportOrigin: () => 'https://hub.example'
} as unknown as ApiClient

let view: ReturnType<typeof render> | null = null

async function flushMicrotasks(rounds = 16): Promise<void> {
    for (let i = 0; i < rounds; i++) {
        await Promise.resolve()
    }
}

function lastSocket(): FakeWebSocket {
    const socket = FakeWebSocket.instances.at(-1)
    if (!socket) throw new Error('no WebSocket was created')
    return socket
}

async function connectSession(): Promise<{ onStatusChange: ReturnType<typeof vi.fn>; ws: FakeWebSocket }> {
    const onStatusChange = vi.fn()
    view = render(<QwenVoiceSession api={api} onStatusChange={onStatusChange as StatusCallback} />)
    const startPromise = startRealtimeSession('session-2', { bootstrap: 'BOOTSTRAP CONTEXT' })
    await flushMicrotasks()

    const ws = lastSocket()
    ws.open()
    await flushMicrotasks()
    ws.emit({ type: 'session.created' })
    ws.emit({ type: 'session.updated' })
    await flushMicrotasks()
    await vi.advanceTimersByTimeAsync(80)
    await flushMicrotasks()
    await startPromise

    return { onStatusChange, ws }
}

describe('QwenVoiceSession', () => {
    beforeEach(() => {
        FakeWebSocket.instances = []
        vi.useFakeTimers()
        vi.stubGlobal('WebSocket', FakeWebSocket)
        vi.stubGlobal('AudioContext', FakePlaybackAudioContext)
        Object.defineProperty(navigator, 'mediaDevices', {
            value: { getUserMedia: vi.fn(async () => createFakeStream()) },
            configurable: true
        })
        credentialMock.fetchQwenCredential.mockResolvedValue({
            allowed: true,
            wsUrl: '/api/voice/qwen-ws'
        })
        recorderMock.start.mockClear()
        recorderMock.stop.mockClear()
        vi.spyOn(console, 'log').mockImplementation(() => {})
        vi.spyOn(console, 'warn').mockImplementation(() => {})
        vi.spyOn(console, 'error').mockImplementation(() => {})
    })

    afterEach(() => {
        view?.unmount()
        view = null
        resetRealtimeSessionState()
        vi.useRealTimers()
        vi.unstubAllGlobals()
        vi.restoreAllMocks()
    })

    it('reports disconnected and clears the started flag when the page unmounts', async () => {
        const { onStatusChange, ws } = await connectSession()
        expect(onStatusChange).toHaveBeenCalledWith('connected')
        expect(isVoiceSessionStarted()).toBe(true)
        expect(getCurrentRealtimeSessionId()).toBe('session-2')
        expect(getVoiceSession()).not.toBeNull()
        expect(ws.readyState).toBe(FakeWebSocket.OPEN)

        view!.unmount()
        view = null

        expect(onStatusChange).toHaveBeenLastCalledWith('disconnected')
        expect(isVoiceSessionStarted()).toBe(false)
        expect(getCurrentRealtimeSessionId()).toBeNull()
    })

    it('reports an error instead of a silent disconnect when reconnects are exhausted', async () => {
        const { onStatusChange, ws } = await connectSession()

        let current = ws
        for (let attempt = 1; attempt <= VOICE_WS_MAX_RECONNECT_ATTEMPTS + 1; attempt++) {
            current.serverClose()
            await flushMicrotasks()
            await vi.advanceTimersByTimeAsync(getVoiceReconnectDelayMs(attempt) + 10)
            await flushMicrotasks()
            const next = lastSocket()
            if (next === current) break
            current = next
        }

        const statuses = onStatusChange.mock.calls.map((call) => call[0])
        expect(statuses).not.toContain('disconnected')
        expect(onStatusChange).toHaveBeenCalledWith('error', expect.stringContaining('exhausted'))
        expect(isVoiceSessionStarted()).toBe(false)
    })
})
