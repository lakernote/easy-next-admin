import request from '@/api/request'
import { createTraceHeaders } from '@/api/trace'
import { toData, toPageResult, type ApiResponse, type PageApiResponse } from '@/api/types'
import { useAuthStore } from '@/stores/auth'
import type {
  ActionDecisionRequest,
  ChatRequest,
  ChatResponse,
  ChatStreamEvent,
  ConversationView,
  MessageView
} from './types'

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || '/api').replace(/\/+$/, '')

/** 确认 / 取消草稿：直接调后端执行，不经过模型。 */
export async function decideAssistantAction(payload: ActionDecisionRequest) {
  const response = await request.post<ApiResponse<ChatResponse>>('/assistant/actions/decide', payload, {
    timeout: 60_000
  })
  return toData(response.data)
}

export async function pageAssistantConversations(params: { page?: number; limit?: number }) {
  const response = await request.get<PageApiResponse<ConversationView>>('/assistant/conversations', { params })
  return toPageResult(response.data)
}

export async function listAssistantMessages(conversationId: string) {
  const response = await request.get<ApiResponse<MessageView[]>>(`/assistant/conversations/${conversationId}/messages`)
  return toData(response.data)
}

export async function deleteAssistantConversation(conversationId: string) {
  const response = await request.delete<ApiResponse<void>>(`/assistant/conversations/${conversationId}`)
  return toData(response.data)
}

/**
 * 发送一条消息并读取 SSE 流。axios 不支持流式读取，所以这里用 fetch。
 * 传入的 signal 被 abort 后连接断开，服务端在下一次推送时发现断连并停止本轮（不落库）。
 */
export async function streamAssistantChat(
  payload: ChatRequest,
  onEvent: (event: ChatStreamEvent) => void,
  signal?: AbortSignal
) {
  const auth = useAuthStore()
  if (!auth.accessToken) throw new Error('请先登录后再使用智能助手')
  const response = await fetch(`${API_BASE_URL}/assistant/chat/messages/stream`, {
    method: 'POST',
    headers: {
      Accept: 'text/event-stream',
      'Content-Type': 'application/json',
      ...createTraceHeaders(),
      Authorization: `Bearer ${auth.accessToken}`
    },
    body: JSON.stringify(payload),
    signal
  })
  if (!response.ok || !response.body) throw new Error(await errorMessage(response))

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let finished = false
  const emit = (event: ChatStreamEvent) => {
    onEvent(event)
    if (event.event === 'done' || event.event === 'error') finished = true
  }
  while (!finished) {
    const { done, value } = await reader.read()
    if (done) break
    buffer = consumeSseBuffer(buffer + decoder.decode(value, { stream: true }), emit)
  }
  if (finished) {
    await reader.cancel().catch(() => undefined)
  } else {
    consumeSseBuffer(buffer + decoder.decode(), emit, true)
  }
}

/** 按空行切分 SSE 块，返回未完整的尾巴。 */
export function consumeSseBuffer(buffer: string, onEvent: (event: ChatStreamEvent) => void, flush = false) {
  const blocks = buffer.replace(/\r\n/g, '\n').split('\n\n')
  const rest = flush ? '' : blocks.pop() || ''
  blocks.forEach(block => {
    const data = block
      .split('\n')
      .filter(line => line.startsWith('data:'))
      .map(line => line.slice(5).trimStart())
      .join('\n')
    if (data) onEvent(JSON.parse(data) as ChatStreamEvent)
  })
  return rest
}

async function errorMessage(response: Response) {
  try {
    const body = (await response.json()) as ApiResponse
    return body.message || `助手请求失败：${response.status}`
  } catch {
    return `助手请求失败：${response.status}`
  }
}
