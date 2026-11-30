<template>
  <section class="assistant-action-card" :class="{ 'is-inactive': !active }">
    <header>
      <span class="action-kicker">{{ kicker }}</span>
      <strong v-if="action.tool">{{ action.title }}</strong>
    </header>

    <dl v-if="action.fields.length" class="action-fields">
      <template v-for="field in action.fields" :key="field.label">
        <dt>{{ field.label }}</dt>
        <dd :class="{ 'is-changed': changed.has(field.label) }">
          {{ field.value }}
          <el-tag v-if="changed.has(field.label)" size="small" type="success" effect="plain">已修改</el-tag>
        </dd>
      </template>
    </dl>

    <!-- 选项 A/B/C + 自定义回答：都作为一条普通消息发给模型 -->
    <div v-if="action.options.length" class="action-options">
      <button
        v-for="(option, index) in action.options"
        :key="option"
        type="button"
        class="action-option"
        :class="{ 'is-selected': selected.includes(option) }"
        :disabled="!active || busy"
        @click="pick(option)"
      >
        <span class="option-letter">{{ letter(index) }}</span>
        <span>{{ option }}</span>
      </button>
      <div v-if="active" class="action-option is-custom">
        <span class="option-letter">{{ letter(action.options.length) }}</span>
        <el-input
          v-model="custom"
          size="small"
          maxlength="200"
          placeholder="其他，直接输入"
          :disabled="busy"
          @keydown.enter.prevent="send"
        />
      </div>
    </div>

    <p v-if="active && hint" class="action-hint">{{ hint }}</p>

    <footer v-if="active">
      <span v-if="expiresText" class="action-expire">{{ expiresText }} 前有效</span>
      <div class="action-buttons">
        <el-button :disabled="busy" @click="emit('decide', action, 'CANCEL')">
          {{ action.write ? '取消' : '跳过' }}
        </el-button>
        <el-button v-if="action.options.length" type="primary" :disabled="busy || !answer" @click="send">
          发送
        </el-button>
        <el-button v-if="confirmable" type="primary" :loading="busy" @click="emit('decide', action, 'CONFIRM')">
          确认提交
        </el-button>
      </div>
    </footer>
    <p v-else class="action-inactive">该卡片已处理、已过期或已被新卡片替代</p>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { isConfirmable, type ActionDecision, type PendingAction } from '@/features/assistant/types'

const props = defineProps<{ action: PendingAction; active: boolean; busy?: boolean }>()

const emit = defineEmits<{
  /** 确认 / 取消（跳过）：直接调后端，不经过模型 */
  decide: [action: PendingAction, decision: ActionDecision]
  /** 选项或自定义回答：作为一条普通消息发给模型，有 Tool 的由后端合并进草稿 */
  reply: [text: string]
}>()

const selected = ref<string[]>([])
const custom = ref('')
const confirmable = computed(() => isConfirmable(props.action))
const changed = computed(() => new Set(props.action.changed ?? []))
const kicker = computed(() => (confirmable.value ? '待确认' : props.action.tool ? '待补充' : '请选择'))
const hint = computed(() => {
  if (confirmable.value) return '要修改直接在下方说，例如“改成后天下午”。'
  if (!props.action.options.length) return '直接在下方告诉助手，例如“明天全天，回老家”。'
  return props.action.multiple ? '可多选，选好后点“发送”。' : ''
})
const answer = computed(() => [...selected.value, custom.value.trim()].filter(Boolean).join('、'))
const expiresText = computed(() => props.action.expiresAt?.slice(11, 16) || '')
const letter = (index: number) => String.fromCharCode(65 + index)

/** 单选点了就发；多选先勾选，再点“发送” */
function pick(option: string) {
  if (!props.action.multiple) {
    emit('reply', option)
    return
  }
  selected.value = selected.value.includes(option)
    ? selected.value.filter(item => item !== option)
    : [...selected.value, option]
}

function send() {
  if (answer.value && !props.busy) emit('reply', answer.value)
}

watch(
  () => props.action.id,
  () => {
    selected.value = []
    custom.value = ''
  }
)
</script>

<style scoped>
.assistant-action-card {
  display: grid;
  gap: 12px;
  max-width: 560px;
  margin-top: 10px;
  padding: 14px 16px;
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: 10px;
  background: var(--el-bg-color);
}

.assistant-action-card.is-inactive {
  border-color: var(--el-border-color-lighter);
  background: var(--el-fill-color-extra-light);
}

header {
  display: grid;
  gap: 2px;
}

header strong {
  color: var(--el-text-color-primary);
  font-size: 15px;
}

.action-kicker,
.action-inactive,
.action-hint,
.action-expire {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.action-fields {
  display: grid;
  grid-template-columns: max-content minmax(0, 1fr);
  gap: 6px 16px;
  margin: 0;
  font-size: 13px;
}

.action-fields dt {
  color: var(--el-text-color-secondary);
}

.action-fields dd {
  margin: 0;
  overflow-wrap: anywhere;
}

.action-fields dd.is-changed {
  color: var(--el-color-success-dark-2);
  font-weight: 600;
}

.action-fields dd .el-tag {
  margin-left: 6px;
  font-weight: normal;
}

.action-options {
  display: grid;
  gap: 6px;
}

.action-option {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 10px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  background: var(--el-bg-color);
  color: var(--el-text-color-primary);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}

.action-option:hover:not(:disabled),
.action-option.is-selected {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.action-option:disabled {
  cursor: default;
  color: var(--el-text-color-secondary);
}

.action-option.is-custom {
  cursor: default;
}

.option-letter {
  flex: none;
  width: 20px;
  height: 20px;
  border-radius: 4px;
  background: var(--el-fill-color);
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 20px;
  text-align: center;
}

footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.action-buttons {
  display: flex;
  gap: 8px;
  margin-left: auto;
}
</style>
