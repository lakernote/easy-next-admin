<template>
  <section class="resource-page assistant-chat-page">
    <div class="resource-hero assistant-chat-hero">
      <div>
        <h1>智能对话</h1>
        <p>Agentic Workflow 示例：助手可以查帮助文档（读），也可以帮你发起请假（写）；写操作必须你确认后才提交。</p>
      </div>
      <div class="resource-actions">
        <el-button :icon="Plus" @click="newConversation">新对话</el-button>
      </div>
    </div>

    <section class="surface assistant-chat-workbench">
      <aside class="assistant-history" aria-label="历史会话">
        <div v-loading="historyLoading" class="history-list">
          <p v-if="!conversations.length && !historyLoading" class="history-empty">暂无历史会话</p>
          <div
            v-for="item in conversations"
            :key="item.id"
            class="history-item"
            :class="{ 'is-active': item.id === activeConversationId }"
            role="button"
            tabindex="0"
            @click="openConversation(item)"
            @keydown.enter="openConversation(item)"
          >
            <span class="history-title">{{ item.title || '未命名会话' }}</span>
            <small>{{ formatTime(item.lastMessageAt) }}</small>
            <el-button
              class="history-more"
              link
              :icon="Delete"
              aria-label="删除会话"
              @click.stop="removeConversation(item)"
            />
          </div>
          <el-button v-if="conversations.length < total" link type="primary" class="history-load-more" @click="loadMore">
            加载更多
          </el-button>
        </div>
      </aside>

      <AssistantChatPanel
        ref="panelRef"
        class="assistant-chat-main"
        @conversation-change="activeConversationId = $event"
        @turn-finished="loadConversations"
      />
    </section>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Delete, Plus } from '@element-plus/icons-vue'
import { deleteAssistantConversation, pageAssistantConversations } from '@/features/assistant/api'
import type { ConversationView } from '@/features/assistant/types'
import AssistantChatPanel from './components/AssistantChatPanel.vue'

const PAGE_SIZE = 30

const panelRef = ref<InstanceType<typeof AssistantChatPanel>>()
const conversations = ref<ConversationView[]>([])
const total = ref(0)
const page = ref(1)
const historyLoading = ref(false)
const activeConversationId = ref<string | null>(null)

async function loadConversations() {
  page.value = 1
  await fetchPage(false)
}

async function loadMore() {
  page.value += 1
  await fetchPage(true)
}

async function fetchPage(append: boolean) {
  historyLoading.value = true
  try {
    const result = await pageAssistantConversations({ page: page.value, limit: PAGE_SIZE })
    conversations.value = append ? [...conversations.value, ...result.list] : result.list
    total.value = result.total
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载历史会话失败')
  } finally {
    historyLoading.value = false
  }
}

function openConversation(item: ConversationView) {
  if (panelRef.value?.submitting) {
    ElMessage.warning('请等待当前回复完成')
    return
  }
  activeConversationId.value = item.id
  void panelRef.value?.loadConversation(item.id)
}

function newConversation() {
  panelRef.value?.startNewConversation()
}

async function removeConversation(item: ConversationView) {
  try {
    await ElMessageBox.confirm(`删除会话“${item.title}”后不可恢复，是否继续？`, '删除会话', { type: 'warning' })
    await deleteAssistantConversation(item.id)
    if (item.id === activeConversationId.value) newConversation()
    await loadConversations()
    ElMessage.success('会话已删除')
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(error instanceof Error ? error.message : '删除失败')
    }
  }
}

function formatTime(value?: string) {
  if (!value) return ''
  const today = new Date().toISOString().slice(0, 10)
  return value.startsWith(today) ? value.slice(11, 16) : value.slice(5, 10)
}

onMounted(loadConversations)
</script>

<style scoped>
.assistant-chat-page {
  min-height: calc(100vh - 112px);
}

.assistant-chat-hero {
  align-items: center;
}

.assistant-chat-workbench {
  display: grid;
  grid-template-columns: 248px minmax(0, 1fr);
  height: calc(100vh - 260px);
  min-height: 520px;
  overflow: hidden;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 12px;
  background: var(--el-bg-color);
}

.assistant-history {
  display: grid;
  grid-template-rows: minmax(0, 1fr);
  min-height: 0;
  border-right: 1px solid var(--el-border-color-lighter);
  background: var(--el-fill-color-extra-light);
}

.history-list {
  min-height: 0;
  padding: 8px;
  overflow-y: auto;
}

.history-empty {
  margin: 12px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}

.history-item {
  position: relative;
  display: grid;
  gap: 2px;
  padding: 9px 30px 9px 10px;
  border-radius: 8px;
  cursor: pointer;
}

.history-item:hover,
.history-item:focus-visible {
  background: var(--el-fill-color-light);
  outline: none;
}

.history-item.is-active {
  background: var(--el-color-primary-light-9);
}

.history-title {
  overflow: hidden;
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.history-item small {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.history-more {
  position: absolute;
  top: 50%;
  right: 6px;
  transform: translateY(-50%);
}

.history-load-more {
  width: 100%;
  margin-top: 6px;
}

.assistant-chat-main {
  min-width: 0;
}

@media (max-width: 900px) {
  .assistant-chat-workbench {
    grid-template-columns: 1fr;
    height: calc(100vh - 220px);
  }

  .assistant-history {
    display: none;
  }
}
</style>
