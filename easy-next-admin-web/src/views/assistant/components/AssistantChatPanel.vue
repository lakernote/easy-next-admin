<template>
  <section class="assistant-chat-panel" :class="{ 'is-compact': compact }">
    <div ref="threadRef" class="assistant-chat-thread" aria-live="polite">
      <div v-if="historyLoading" class="assistant-history-loading">
        <el-skeleton :rows="4" animated />
      </div>
      <div v-else-if="!messages.length" class="assistant-chat-empty">
        <div class="assistant-mark" aria-hidden="true">
          <el-icon><ChatDotRound /></el-icon>
        </div>
        <h2>{{ compact ? '有什么可以帮你？' : '今天想处理什么？' }}</h2>
        <p v-if="!compact">可以问系统怎么用（查帮助文档），也可以让助手帮你发起请假；提交前一定会先给你确认。</p>
        <div class="assistant-suggestions" aria-label="对话建议">
          <button v-for="item in suggestions" :key="item" type="button" :disabled="busy" @click="sendText(item)">
            <span>{{ item }}</span>
            <el-icon><Right /></el-icon>
          </button>
        </div>
      </div>

      <article v-for="item in messages" :key="item.id" class="assistant-chat-message" :class="`is-${item.role}`">
        <div class="message-avatar" aria-hidden="true">
          <el-icon><User v-if="item.role === 'user'" /><ChatDotRound v-else /></el-icon>
        </div>
        <div class="message-body">
          <div class="message-meta">
            <strong>{{ item.role === 'user' ? '我' : '智能助手' }}</strong>
            <el-tag v-if="tagOf(item)" :type="tagOf(item)!.type" effect="plain" size="small">
              {{ tagOf(item)!.label }}
            </el-tag>
          </div>
          <div class="message-content">
            <AssistantMessageContent :content="item.content" />
          </div>
          <AssistantActionCard
            v-if="item.action"
            :action="item.action"
            :active="item.action.id === activeActionId"
            :busy="busy"
            @decide="decideAction"
            @supply="sendText"
          />
          <AssistantChoiceCard
            v-if="item.choice"
            :choice="item.choice"
            :active="item.id === lastAssistantId && !busy"
            @choose="sendText"
          />
        </div>
      </article>

      <article v-if="submitting" class="assistant-chat-message is-assistant is-pending">
        <div class="message-avatar" aria-hidden="true">
          <el-icon><ChatDotRound /></el-icon>
        </div>
        <div class="message-body">
          <div class="message-meta">
            <strong>智能助手</strong>
            <el-tag type="primary" effect="plain" size="small">{{ stopping ? '正在停止' : progressText || '处理中' }}</el-tag>
          </div>
          <div v-if="streamingText" class="message-content">
            <AssistantMessageContent :content="streamingText" />
          </div>
          <div v-else class="thinking-indicator">
            <span></span><span></span><span></span>
          </div>
        </div>
      </article>
    </div>

    <div class="assistant-composer-shell">
      <el-alert v-if="errorText" type="error" :title="errorText" show-icon closable @close="errorText = ''" />
      <div class="assistant-composer" :class="{ 'is-focused': composerFocused }">
        <el-input
          v-model="composer"
          type="textarea"
          :autosize="{ minRows: compact ? 1 : 2, maxRows: 6 }"
          maxlength="2000"
          resize="none"
          placeholder="输入你想查询或处理的事项…"
          aria-label="发送给智能助手的消息"
          :disabled="busy"
          @focus="composerFocused = true"
          @blur="composerFocused = false"
          @keydown="handleKeydown"
        />
        <div class="assistant-composer-actions">
          <span>Enter 发送 · Shift + Enter 换行</span>
          <el-button v-if="submitting" :icon="VideoPause" :loading="stopping" @click="stop">停止生成</el-button>
          <el-button
            v-else
            v-permission:disable="{ permissions: PermissionCodes.assistant.chat, reason: '缺少智能对话权限' }"
            type="primary"
            :icon="Promotion"
            :disabled="!composer.trim() || busy"
            @click="sendText(composer)"
          >
            发送
          </el-button>
        </div>
      </div>
      <p class="assistant-chat-footnote">助手可能会犯错；写操作只在你点击“确认提交”后执行。</p>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ChatDotRound, Promotion, Right, User, VideoPause } from '@element-plus/icons-vue'
import { decideAssistantAction, listAssistantMessages } from '@/features/assistant/api'
import { useAssistantStream } from '@/features/assistant/useAssistantStream'
import type { ActionDecision, ChatResponse, ChatStatus, PendingAction, UserChoice } from '@/features/assistant/types'
import { PermissionCodes } from '@/permissions/codes'
import AssistantActionCard from './AssistantActionCard.vue'
import AssistantChoiceCard from './AssistantChoiceCard.vue'
import AssistantMessageContent from './AssistantMessageContent.vue'

interface ChatMessage {
  id: number
  role: 'user' | 'assistant'
  content: string
  status?: ChatStatus | 'STOPPED' | null
  action?: PendingAction | null
  choice?: UserChoice | null
}

const STATUS_TAG: Partial<Record<string, { label: string; type: 'warning' | 'danger' | 'info' }>> = {
  NEED_INPUT: { label: '等待补充', type: 'warning' },
  NEED_CONFIRM: { label: '等待确认', type: 'warning' },
  NEED_CHOICE: { label: '等待选择', type: 'warning' },
  FAILED: { label: '失败', type: 'danger' },
  STOPPED: { label: '已停止', type: 'info' }
}

withDefaults(defineProps<{ compact?: boolean; suggestions?: string[] }>(), {
  compact: false,
  suggestions: () => ['请假审批要走几步？', '帮我请明天一天年假', '怎么修改密码？']
})

const emit = defineEmits<{
  'conversation-change': [conversationId: string | null]
  'turn-finished': [conversationId: string | null]
}>()

const { progressText, streamingText, stopping, run, stop, reset } = useAssistantStream()
const composer = ref('')
const composerFocused = ref(false)
const submitting = ref(false)
const deciding = ref(false)
const historyLoading = ref(false)
const errorText = ref('')
const conversationId = ref<string | null>(null)
const messages = ref<ChatMessage[]>([])
/** 会话当前待处理草稿；只有它的卡片有按钮 */
const activeActionId = ref<string | null>(null)
const threadRef = ref<HTMLElement>()
const busy = computed(() => submitting.value || deciding.value)
const lastAssistantId = computed(() => [...messages.value].reverse().find(item => item.role === 'assistant')?.id)
let seq = 0

/** 发一条消息：普通输入、建议、补参数选项、选择题答案都走这里。 */
async function sendText(text: string) {
  const content = text.trim()
  if (!content || busy.value) return
  push({ role: 'user', content })
  composer.value = ''
  errorText.value = ''
  submitting.value = true
  await scrollToLatest()
  try {
    appendResponse(await run({ message: content, conversationId: conversationId.value }, () => void scrollToLatest()))
    emit('turn-finished', conversationId.value)
  } catch (error) {
    if (stopping.value) {
      // 停止的轮次服务端不保存
      push({ role: 'assistant', content: streamingText.value || '（已停止生成）', status: 'STOPPED' })
    } else {
      errorText.value = error instanceof Error ? error.message : '消息发送失败，请稍后重试'
      composer.value = content
    }
  } finally {
    submitting.value = false
    reset()
    await scrollToLatest()
  }
}

/** 确认 / 取消草稿：直接调后端，不经过模型。 */
async function decideAction(action: PendingAction, decision: ActionDecision, reason?: string) {
  if (!conversationId.value || busy.value) return
  deciding.value = true
  errorText.value = ''
  try {
    const response = await decideAssistantAction({
      conversationId: conversationId.value,
      actionId: action.id,
      decision,
      reason: reason || undefined
    })
    const verb = decision === 'CONFIRM' ? '确认' : '取消'
    push({ role: 'user', content: `${verb}「${action.title}」${reason ? `：${reason}` : ''}` })
    appendResponse(response)
    emit('turn-finished', conversationId.value)
  } catch (error) {
    errorText.value = error instanceof Error ? error.message : '操作失败，请稍后重试'
  } finally {
    deciding.value = false
    await scrollToLatest()
  }
}

function appendResponse(response: ChatResponse) {
  if (response.conversationId !== conversationId.value) {
    conversationId.value = response.conversationId
    emit('conversation-change', conversationId.value)
  }
  // 以服务端为准：新卡片替换旧卡片，保留的草稿继续有效，处理完的卡片失效
  activeActionId.value = response.activeActionId ?? null
  push({
    role: 'assistant',
    content: response.reply,
    status: response.status,
    action: response.action,
    choice: response.choice
  })
}

async function loadConversation(id: string) {
  if (busy.value) return
  historyLoading.value = true
  errorText.value = ''
  try {
    const history = await listAssistantMessages(id)
    conversationId.value = id
    messages.value = []
    activeActionId.value = history.find(item => item.actionActive)?.action?.id ?? null
    history.forEach(item =>
      push({
        role: item.role === 'USER' ? 'user' : 'assistant',
        content: item.content,
        status: item.status,
        action: item.action,
        choice: item.choice
      })
    )
  } catch (error) {
    errorText.value = error instanceof Error ? error.message : '加载会话失败'
  } finally {
    historyLoading.value = false
    await scrollToLatest()
  }
}

function startNewConversation() {
  if (busy.value) return
  conversationId.value = null
  activeActionId.value = null
  messages.value = []
  composer.value = ''
  errorText.value = ''
  emit('conversation-change', null)
}

function tagOf(item: ChatMessage) {
  return item.status ? STATUS_TAG[item.status] : undefined
}

function push(message: Omit<ChatMessage, 'id'>) {
  messages.value.push({ id: ++seq, ...message })
}

function handleKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.key !== 'Enter' || event.shiftKey) return
  event.preventDefault()
  void sendText(composer.value)
}

async function scrollToLatest() {
  await nextTick()
  threadRef.value?.scrollTo({ top: threadRef.value.scrollHeight, behavior: 'smooth' })
}

defineExpose({ loadConversation, startNewConversation, conversationId, submitting: busy })
</script>

<style scoped>
.assistant-chat-panel {
  display: grid;
  grid-template-rows: minmax(0, 1fr) auto;
  height: 100%;
  min-height: 0;
  background: var(--el-bg-color);
}

.assistant-chat-thread {
  min-height: 0;
  padding: 32px clamp(18px, 5vw, 72px);
  overflow-y: auto;
  overscroll-behavior: contain;
}

.assistant-chat-panel.is-compact .assistant-chat-thread {
  padding: 18px 14px;
}

.assistant-chat-panel.is-compact .assistant-composer-shell {
  padding: 10px 12px 12px;
}

.assistant-chat-panel.is-compact .assistant-suggestions {
  grid-template-columns: 1fr;
}

.assistant-history-loading {
  max-width: 860px;
  margin: 0 auto;
}

.assistant-chat-empty {
  display: grid;
  justify-items: center;
  max-width: 760px;
  margin: 28px auto 0;
  text-align: center;
}

.assistant-mark {
  display: grid;
  width: 56px;
  height: 56px;
  margin-bottom: 18px;
  place-items: center;
  border-radius: 16px;
  background: var(--el-color-primary);
  color: #fff;
  font-size: 28px;
}

.assistant-chat-empty h2 {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: clamp(24px, 3vw, 32px);
  letter-spacing: -0.02em;
}

.assistant-chat-empty > p {
  max-width: 620px;
  margin: 12px 0 24px;
  color: var(--el-text-color-secondary);
  font-size: 14px;
  line-height: 1.7;
}

.assistant-suggestions {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  width: 100%;
}

.assistant-suggestions button {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 50px;
  padding: 12px 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 9px;
  background: var(--el-fill-color-blank);
  color: var(--el-text-color-primary);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 160ms ease, background-color 160ms ease;
}

.assistant-suggestions button:hover {
  border-color: var(--el-color-primary-light-5);
  background: var(--el-color-primary-light-9);
}

.assistant-suggestions button:focus-visible {
  outline: 3px solid var(--el-color-primary-light-7);
  outline-offset: 2px;
}

.assistant-suggestions button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.assistant-suggestions .el-icon {
  flex: 0 0 auto;
  color: var(--el-color-primary);
}

.assistant-chat-message {
  display: grid;
  grid-template-columns: 34px minmax(0, 1fr);
  gap: 12px;
  max-width: 860px;
  margin: 0 auto 22px;
}

.message-avatar {
  display: grid;
  width: 34px;
  height: 34px;
  place-items: center;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
}

.assistant-chat-message.is-assistant .message-avatar {
  border-color: var(--el-color-primary-light-7);
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
}

.message-body {
  min-width: 0;
  padding-top: 2px;
}

.message-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 24px;
}

.message-meta strong {
  color: var(--el-text-color-primary);
  font-size: 13px;
}

.message-content {
  margin: 6px 0 0;
  color: var(--el-text-color-primary);
  font-size: 14px;
  line-height: 1.8;
  overflow-wrap: anywhere;
}

.assistant-chat-message.is-user .message-content {
  display: inline-block;
  padding: 9px 12px;
  border-radius: 4px 12px 12px;
  background: var(--el-fill-color-light);
}

.thinking-indicator {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-top: 7px;
  color: var(--el-text-color-secondary);
}

.thinking-indicator span {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--el-color-primary-light-3);
  animation: thinking-pulse 1.2s ease-in-out infinite;
}

.thinking-indicator span:nth-child(2) { animation-delay: 120ms; }
.thinking-indicator span:nth-child(3) { animation-delay: 240ms; }

.assistant-composer-shell {
  display: grid;
  gap: 10px;
  padding: 16px clamp(18px, 5vw, 72px) 18px;
  border-top: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-extra-light);
}

.assistant-composer {
  max-width: 860px;
  width: 100%;
  margin: 0 auto;
  padding: 10px;
  border: 1px solid var(--el-border-color);
  border-radius: 11px;
  background: var(--el-bg-color);
  transition: border-color 160ms ease;
}

.assistant-composer.is-focused {
  border-color: var(--el-color-primary-light-3);
  outline: 3px solid var(--el-color-primary-light-9);
}

.assistant-composer :deep(.el-textarea__inner) {
  --el-input-border-color: transparent;
  --el-input-hover-border-color: transparent;
  --el-input-focus-border-color: transparent;
  padding: 4px 6px 10px;
  border: 0;
  background: transparent;
}

.assistant-composer-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 2px 0 6px;
}

.assistant-composer-actions > span,
.assistant-chat-footnote {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.assistant-chat-footnote {
  max-width: 860px;
  width: 100%;
  margin: 0 auto;
  text-align: center;
}

@keyframes thinking-pulse {
  0%, 60%, 100% { opacity: 0.35; transform: translateY(0); }
  30% { opacity: 1; transform: translateY(-3px); }
}

@media (max-width: 720px) {
  .assistant-chat-thread {
    padding: 24px 14px;
  }

  .assistant-suggestions {
    grid-template-columns: 1fr;
  }

  .assistant-composer-shell {
    padding: 12px;
  }

  .assistant-composer-actions > span {
    display: none;
  }

  .assistant-composer-actions {
    justify-content: flex-end;
  }
}

@media (prefers-reduced-motion: reduce) {
  .assistant-suggestions button,
  .assistant-composer {
    transition: none;
  }

  .thinking-indicator span {
    animation: none;
  }
}
</style>
