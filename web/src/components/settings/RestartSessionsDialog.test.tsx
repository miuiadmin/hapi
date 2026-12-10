import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { I18nProvider } from '@/lib/i18n-context'
import type { SessionRestartAll } from '@/hooks/useSessionRestartAll'
import { RestartSessionsDialog, restartResultWords } from './RestartSessionsDialog'
import { en } from '@/lib/locales'

function restartState(over: Partial<SessionRestartAll>): SessionRestartAll {
    return {
        stage: 'idle',
        run: null,
        error: null,
        failed: [],
        ask: vi.fn(),
        start: vi.fn(async () => {}),
        retryFailed: vi.fn(async () => {}),
        cancel: vi.fn(async () => {}),
        dismiss: vi.fn(),
        ...over
    }
}

const machineNames: Record<string, string> = { 'machine-a': 'Home' }

function renderDialog(restart: SessionRestartAll, onlineCount = 3) {
    return render(
        <I18nProvider>
            <RestartSessionsDialog
                restart={restart}
                onlineCount={onlineCount}
                machineName={(machineId) => machineNames[machineId]}
                sessionName={(sessionId) => `Session ${sessionId}`}
            />
        </I18nProvider>
    )
}

describe('RestartSessionsDialog', () => {
    it('says how many sessions the confirm takes, and that a turn in flight goes with them', () => {
        const restart = restartState({ stage: 'confirm' })
        renderDialog(restart, 4)

        expect(screen.getByText('Restart all sessions?')).toBeInTheDocument()
        expect(screen.getByText(/4 online sessions will be disconnected and opened again/)).toBeInTheDocument()
        // A turn in flight is the operator's to take, not the button's: off unless ticked.
        expect(screen.getByText(/a turn in flight is left alone/i)).toBeInTheDocument()
        const takeTurns = screen.getByRole('checkbox')
        expect(takeTurns).not.toBeChecked()

        fireEvent.click(screen.getByRole('button', { name: 'Restart' }))
        expect(restart.start).toHaveBeenCalledWith({ includeBusy: false })

        fireEvent.click(takeTurns)
        fireEvent.click(screen.getByRole('button', { name: 'Restart' }))
        expect(restart.start).toHaveBeenLastCalledWith({ includeBusy: true })
    })

    it('shows the run as it goes: how far, on which session, and what became of each', () => {
        const restart = restartState({
            stage: 'running',
            run: {
                runId: 'restart-1',
                state: 'running',
                total: 3,
                done: 1,
                startedAt: 1,
                results: [
                    { sessionId: 'session-a', machineId: 'machine-a', flavor: 'dsh', status: 'restarted' },
                    { sessionId: 'session-b', machineId: 'machine-a', flavor: 'dsh', status: 'ending' },
                    { sessionId: 'session-c', machineId: 'machine-a', flavor: 'dsh', status: 'queued' }
                ]
            }
        })
        renderDialog(restart)

        expect(screen.getByRole('status')).toHaveTextContent('1/3 · Current: Session session-b')
        expect(screen.getByText('Session session-a')).toBeInTheDocument()
        expect(screen.getAllByTestId('restart-session-row')).toHaveLength(3)
        expect(screen.getByText('Ending')).toBeInTheDocument()
    })

    it('says a session that needs the machine to allow Documents is left alone, not failed', () => {
        const restart = restartState({
            stage: 'done',
            run: {
                runId: 'restart-1',
                state: 'done',
                total: 1,
                done: 1,
                startedAt: 1,
                // The plan names the gate as the reason of a session it leaves alone before the run starts.
                results: [{
                    sessionId: 'session-a',
                    machineId: 'machine-a',
                    flavor: 'dsh',
                    status: 'skipped',
                    reason: 'permission_needed'
                }]
            }
        })
        renderDialog(restart)

        expect(screen.getByText(/Open a new dsh session on Home and allow "Documents" first/)).toBeInTheDocument()
        expect(screen.getByText('Left alone')).toBeInTheDocument()
        expect(screen.queryByText('Failed')).toBeNull()
        // Nothing failed, so there is nothing to ask again for.
        expect(screen.queryByRole('button', { name: /Retry the/ })).toBeNull()
    })

    it('offers a retry that names the sessions that failed', () => {
        const restart = restartState({
            stage: 'done',
            failed: [
                { sessionId: 'session-a', machineId: 'machine-a', flavor: 'dsh', status: 'failed', reason: 'resume timed out' },
                { sessionId: 'session-c', machineId: 'machine-a', flavor: 'dsh', status: 'failed', reason: 'runner went away' }
            ],
            run: {
                runId: 'restart-1',
                state: 'done',
                total: 2,
                done: 2,
                startedAt: 1,
                results: [
                    { sessionId: 'session-a', machineId: 'machine-a', flavor: 'dsh', status: 'failed', reason: 'resume timed out' },
                    { sessionId: 'session-c', machineId: 'machine-a', flavor: 'dsh', status: 'failed', reason: 'runner went away' }
                ]
            }
        })
        renderDialog(restart)

        expect(screen.getByText('resume timed out')).toBeInTheDocument()
        fireEvent.click(screen.getByRole('button', { name: 'Retry the 2 that failed' }))
        expect(restart.retryFailed).toHaveBeenCalledOnce()
    })

    it('cancels the run that is still going', () => {
        const restart = restartState({
            stage: 'running',
            run: {
                runId: 'restart-1',
                state: 'running',
                total: 2,
                done: 0,
                startedAt: 1,
                results: [{ sessionId: 'session-a', machineId: 'machine-a', flavor: 'dsh', status: 'ending' }]
            }
        })
        renderDialog(restart)

        fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
        expect(restart.cancel).toHaveBeenCalledOnce()
    })
})

describe('restartResultWords', () => {
    const t = (key: string, params?: Record<string, string | number>) => {
        const template = (en as Record<string, string>)[key]
        if (template === undefined) throw new Error(`missing key ${key}`)
        return template.replace(/\{(\w+)\}/g, (_match, name: string) => String(params?.[name] ?? `{${name}}`))
    }

    it('keeps the hub’s own words for a skip this page has no wording for', () => {
        expect(restartResultWords(t, {
            sessionId: 'session-a',
            machineId: 'machine-a',
            flavor: 'dsh',
            status: 'skipped',
            code: 'some_new_gate',
            reason: 'the hub made something up'
        }, () => 'Home')).toBe('the hub made something up')
    })

    it('says the gate the plan named as a reason, in the page’s words', () => {
        expect(restartResultWords(t, {
            sessionId: 'session-a',
            machineId: 'machine-a',
            flavor: 'dsh',
            status: 'skipped',
            reason: 'permission_needed'
        }, () => 'Home')).toBe('Open a new dsh session on Home and allow "Documents" first')
    })
})
