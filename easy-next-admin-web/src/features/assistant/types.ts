/** 与服务端 com.laker.admin.module.assistant.dto 一一对应，协议说明见 docs/assistant.md。 */

/** 一轮对话的结局：直接回答 / 等补充参数 / 等确认 / 等选择 / 失败。 */
export type ChatStatus = 'ANSWERED' | 'NEED_INPUT' | 'NEED_CONFIRM' | 'NEED_CHOICE' | 'FAILED'

export interface ChatRequest {
  message: string
  /** 为空表示新建会话 */
  conversationId?: string | null
}

export interface ToolOption {
  value: string
  label: string
}

/** 一个待填参数；options 非空时渲染成可点选项。 */
export interface ActionInput {
  name: string
  label: string
  options: ToolOption[]
}

/**
 * 等用户处理的 Tool 调用（Human in the Loop 卡片）。
 * missing：缺的必填参数，读 / 写 Tool 都可能有；为空且 write=true 时可确认。
 * optional：还没填的选填参数，只做提示，不影响确认。
 */
export interface PendingAction {
  id: string
  tool: string
  title: string
  write: boolean
  /** 本次 Tool 调用参数（与参数 Schema 同形） */
  args: Record<string, unknown>
  /** 仅 NEED_CONFIRM：确认后交给 commit 的参数 */
  commitArgs: Record<string, unknown>
  fields: Array<{ label: string; value: string }>
  missing: ActionInput[]
  optional: ActionInput[]
  expiresAt?: string | null
}

/** 模型发起的选择题，用户点选后把选项文字作为下一条消息发送。 */
export interface UserChoice {
  question: string
  options: string[]
  multiple: boolean
}

export interface ChatResponse {
  conversationId: string
  status: ChatStatus
  reply: string
  action?: PendingAction | null
  choice?: UserChoice | null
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
  choice?: UserChoice | null
  createdAt: string
}

export function isConfirmable(action: PendingAction) {
  return action.write && action.missing.length === 0
}
