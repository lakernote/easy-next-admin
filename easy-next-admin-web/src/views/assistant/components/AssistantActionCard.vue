<template>
  <section class="assistant-action-card" :class="{ 'is-inactive': !active }">
    <header>
      <span class="action-kicker">{{ confirmable ? '待确认操作' : '待补充信息' }}</span>
      <strong>{{ action.title }}</strong>
    </header>

    <dl v-if="action.fields.length" class="action-fields">
      <template v-for="field in action.fields" :key="field.label">
        <dt>{{ field.label }}</dt>
        <dd>{{ field.value }}</dd>
      </template>
    </dl>

    <!-- 必填：缺了不能继续；选填：可不填。有候选值的直接点选，其余在对话框里说 -->
    <div v-if="action.missing.length || action.optional?.length" class="action-missing">
      <p v-if="action.missing.length">还需要补充：{{ labels(action.missing) }}</p>
      <small v-if="action.optional?.length">选填（可不填）：{{ labels(action.optional) }}</small>
      <template v-if="active">
        <div v-for="item in pickable" :key="item.name" class="action-options">
          <span>{{ item.label }}</span>
          <el-button
            v-for="option in item.options"
            :key="option.value"
            size="small"
            :disabled="busy"
            @click="emit('supply', `${item.label}：${option.label}`)"
          >
            {{ option.label }}
          </el-button>
        </div>
        <small>其他信息请直接在对话框里告诉助手。</small>
      </template>
    </div>

    <el-input
      v-if="active && cancelling"
      v-model="reason"
      type="textarea"
      :autosize="{ minRows: 1, maxRows: 3 }"
      maxlength="200"
      placeholder="取消理由（可选）"
    />

    <footer v-if="active">
      <span v-if="expiresText" class="action-expire">{{ expiresText }} 前有效</span>
      <div v-if="cancelling" class="action-buttons">
        <el-button :disabled="busy" @click="cancelling = false">返回</el-button>
        <el-button type="danger" plain :loading="busy" @click="emit('decide', action, 'CANCEL', reason.trim())">
          确认取消
        </el-button>
      </div>
      <div v-else class="action-buttons">
        <el-button :disabled="busy" @click="cancelling = true">取消</el-button>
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
import { isConfirmable, type ActionDecision, type ActionInput, type PendingAction } from '@/features/assistant/types'

const props = defineProps<{ action: PendingAction; active: boolean; busy?: boolean }>()

const emit = defineEmits<{
  /** 确认 / 取消：直接调后端，不经过模型 */
  decide: [action: PendingAction, decision: ActionDecision, reason?: string]
  /** 补充参数：作为一条普通消息发给模型 */
  supply: [text: string]
}>()

const cancelling = ref(false)
const reason = ref('')
const confirmable = computed(() => isConfirmable(props.action))
const pickable = computed(() =>
  [...props.action.missing, ...(props.action.optional ?? [])].filter(item => item.options?.length)
)
const labels = (items: ActionInput[]) => items.map(item => item.label).join('、')
const expiresText = computed(() => props.action.expiresAt?.slice(11, 16) || '')

watch(
  () => props.action.id,
  () => {
    cancelling.value = false
    reason.value = ''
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
.action-expire,
.action-missing small {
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

.action-missing {
  display: grid;
  gap: 8px;
}

.action-missing p {
  margin: 0;
  color: var(--el-color-warning-dark-2);
  font-size: 13px;
}

.action-options {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

.action-options .el-button {
  margin: 0;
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
