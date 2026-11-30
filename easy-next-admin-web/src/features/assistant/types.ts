/** 与服务端 com.laker.admin.module.assistant.dto 一一对应，协议说明见 docs/assistant.md。 */

/** 一轮对话的结局：直接回答 / 等用户处理卡片 / 失败。 */
export type ChatStatus = 'ANSWERED' | 'WAITING' | 'FAILED'

export interface ChatRequest {
  message: string
  /** 为空表示新建会话 */
  conversationId?: string | null
}

/**
 * 等用户处理的卡片（Human in the Loop 唯一的卡片）：选择题、补参数、确认写操作都是它。
 * 有 options 就渲染成 A/B/C 选项 + 自定义输入；fields 是写操作预览；confirmable 时显示“确认提交”。
 * 选项和输入都作为普通消息发给模型，确认 / 取消直接调后端。
 */
export interface PendingAction {
  id: string
  title: string
  /** 卡片在问什么，已拼进消息正文，卡片里不再重复显示 */
  question: string
  /** 来源 Tool；选择题为空 */
  tool?: string | null
  write: boolean
  /** 本次 Tool 调用参数（与参数 Schema 同形） */
  args: Record<string, unknown>
  /** 缺的必填参数名 */
  missing: string[]
  /** 写操作预览：确认后提交的内容 */
  fields: Array<{ label: string; value: string }>
  /** 相对上一版草稿改动过的字段标签 */
  changed?: string[]
  options: string[]
  multiple: boolean
  expiresAt?: string | null
}

export interface ChatResponse {
  conversationId: string
  status: ChatStatus
  reply: string
  action?: PendingAction | null
  /** 本轮结束后会话上仍待处理的卡片 id，前端以它为准决定哪张卡片有按钮 */
  activeActionId?: string | null
}

/** SSE 事件：progress / delta 带 text，done 带 response，error 带 text。 */
export interface ChatStreamEvent {
  event: 'progress' | 'delta' | 'done' | 'error'
  text?: string | null
  response?: ChatResponse | null
}

export type ActionDecision = 'CONFIRM' | 'CANCEL'

export interface ActionDecisionRequest {
  conversationId: string
  actionId: string
  decision: ActionDecision
  reason?: string
}

export interface ConversationView {
  id: string
  title: string
  lastMessageAt: string
}

export interface MessageView {
  id: string
  role: 'USER' | 'ASSISTANT'
  content: string
  status?: ChatStatus | null
  action?: PendingAction | null
  /** 卡片是否仍是会话当前待处理的草稿 */
  actionActive: boolean
  createdAt: string
}

export function isConfirmable(action: PendingAction) {
  return action.write && action.missing.length === 0
}
