import { beforeEach, describe, expect, it } from 'vitest'
import type { SendMessageInput } from '@/hooks/mutations/useSendMessage'
import {
    failedSends,
    forgetSend,
    listSends,
    markSendFailed,
    reloadSendOutboxForTests,
    rememberSend,
    resetSendOutbox,
    sendOrderRank,
} from './sendOutbox'

const input = (localId: string, sessionId = 'session-1'): SendMessageInput => ({
    sessionId, text: `text of ${localId}`, localId, createdAt: 1_000,
    attachments: [{ id: 'a1', filename: 'notes.txt', mimeType: 'text/plain', size: 7, path: '/tmp/notes.txt' }],
    scheduledAt: null, deliveryMode: 'queue', live: true, draftWrites: [],
})

describe('send outbox', () => {
    beforeEach(() => {
        resetSendOutbox()
    })

    it('keeps a send from the moment it leaves the composer until its fate leaves this page', () => {
        rememberSend(input('local-a'))
        rememberSend(input('local-b'))
        expect(listSends('session-1').map((send) => send.input.localId)).toEqual(['local-a', 'local-b'])
        expect(listSends('session-1')[0]).toEqual({ input: input('local-a'), failed: null })
        // Said again (a retry, or a page that found it after a reload): still one entry.
        rememberSend(input('local-a'))
        expect(listSends('session-1')).toHaveLength(2)
        forgetSend('session-1', 'local-a')
        expect(listSends('session-1').map((send) => send.input.localId)).toEqual(['local-b'])
        // Nothing of it left: forgetting again changes nothing.
        forgetSend('session-1', 'local-a')
        expect(listSends('session-1')).toHaveLength(1)
    })

    it('marks a failed send with its reason, and only a send it has', () => {
        rememberSend(input('local-a'))
        rememberSend(input('local-b'))
        markSendFailed('session-1', 'local-a', 'HTTP 502 Bad Gateway')
        expect(listSends('session-1')[0]?.failed).toBe('HTTP 502 Bad Gateway')
        markSendFailed('session-1', 'local-x', 'nothing to mark')
        expect(listSends('session-1')).toHaveLength(2)
        // A send that failed has left the line: the one behind it is first now.
        expect([...sendOrderRank('session-1')]).toEqual([['local-b', 0]])
    })

    it('is per session, and survives a reload', () => {
        rememberSend(input('local-a', 'session-1'))
        rememberSend(input('local-a', 'session-2'))
        reloadSendOutboxForTests()
        expect(listSends('session-1').map((send) => send.input.text)).toEqual(['text of local-a'])
        expect(listSends('session-2').map((send) => send.input.text)).toEqual(['text of local-a'])
        expect(listSends('session-3')).toEqual([])
    })

    it('survives storage that holds something else', () => {
        sessionStorage.setItem('hapi:send-outbox:v1', '{"not":"an array"}')
        reloadSendOutboxForTests()
        expect(listSends('session-1')).toEqual([])
        rememberSend(input('local-a'))
        expect(listSends('session-1')).toHaveLength(1)
    })

    it('says where each send sits in the line to go out, and puts one said again — a retry — at the end', () => {
        rememberSend(input('local-a'))
        rememberSend(input('local-b'))
        expect([...sendOrderRank('session-1')]).toEqual([['local-a', 0], ['local-b', 1]])
        // Said again: one entry still, now behind the other. That is where it will be posted from.
        rememberSend(input('local-a'))
        expect([...sendOrderRank('session-1')]).toEqual([['local-b', 0], ['local-a', 1]])
        forgetSend('session-1', 'local-b')
        expect([...sendOrderRank('session-1')]).toEqual([['local-a', 0]])
    })

    it('names the sends that failed and have not been said again since', () => {
        rememberSend(input('local-a'))
        rememberSend(input('local-b'))
        expect([...failedSends('session-1')]).toEqual([])
        markSendFailed('session-1', 'local-a', 'HTTP 502 Bad Gateway')
        expect([...failedSends('session-1')]).toEqual(['local-a'])
        // Said again, as a retry is: on its way once more.
        rememberSend(input('local-a'))
        expect([...failedSends('session-1')]).toEqual([])
        forgetSend('session-1', 'local-b')
        expect([...failedSends('session-1')]).toEqual([])
    })

    it('is per session, and follows the outbox through a reload and a reset', () => {
        rememberSend(input('local-a', 'session-1'))
        rememberSend(input('local-b', 'session-2'))
        expect([...sendOrderRank('session-1')]).toEqual([['local-a', 0]])
        expect([...sendOrderRank('session-2')]).toEqual([['local-b', 0]])
        reloadSendOutboxForTests()
        expect(sendOrderRank('session-1').get('local-a')).toBe(0)
        resetSendOutbox()
        expect(sendOrderRank('session-1').size).toBe(0)
    })
})
