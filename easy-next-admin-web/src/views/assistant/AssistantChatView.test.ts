import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

const read = (path: string) => readFileSync(resolve(__dirname, path), 'utf-8')

describe('AssistantChatView', () => {
  it('streams chat through the feature api and supports stop', () => {
    const panel = read('components/AssistantChatPanel.vue')
    const stream = read('../../features/assistant/useAssistantStream.ts')

    expect(panel).toContain('useAssistantStream')
    expect(stream).toContain('streamAssistantChat')
    expect(stream).toContain("event.event === 'progress'")
    expect(stream).toContain("event.event === 'delta'")
    expect(stream).toContain('AbortController')
    expect(panel).toContain('PermissionCodes.assistant.chat')
    expect(panel).not.toContain('@/api/request')
  })

  it('handles human in the loop with one card: options, custom reply, confirm and cancel', () => {
    const panel = read('components/AssistantChatPanel.vue')
    const action = read('components/AssistantActionCard.vue')

    expect(panel).toContain('decideAssistantAction')
    expect(panel).toContain('@decide="decideAction"')
    expect(panel).toContain('@reply="sendText"')
    expect(panel).toContain('activeActionId')
    expect(panel).not.toContain('AssistantChoiceCard')
    expect(action).toContain("'CONFIRM'")
    expect(action).toContain("'CANCEL'")
    expect(action).toContain('action.options')
    expect(action).toContain('其他，直接输入')
    expect(action).not.toContain('v-html')
  })

  it('lists and deletes conversation history', () => {
    const view = read('AssistantChatView.vue')

    expect(view).toContain('AssistantChatPanel')
    expect(view).toContain('pageAssistantConversations')
    expect(view).toContain('deleteAssistantConversation')
    expect(view).toContain('loadConversation')
  })
})
