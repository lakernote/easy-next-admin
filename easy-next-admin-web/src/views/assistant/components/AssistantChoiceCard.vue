<template>
  <section class="assistant-choice-card">
    <p>{{ choice.question }}</p>
    <div v-if="!choice.multiple" class="choice-options">
      <el-button v-for="option in choice.options" :key="option" :disabled="!active" @click="emit('choose', option)">
        {{ option }}
      </el-button>
    </div>
    <template v-else>
      <el-checkbox-group v-model="selected" :disabled="!active">
        <el-checkbox v-for="option in choice.options" :key="option" :value="option">{{ option }}</el-checkbox>
      </el-checkbox-group>
      <el-button
        v-if="active"
        type="primary"
        size="small"
        :disabled="!selected.length"
        @click="emit('choose', selected.join('、'))"
      >
        提交选择
      </el-button>
    </template>
  </section>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import type { UserChoice } from '@/features/assistant/types'

defineProps<{ choice: UserChoice; active: boolean }>()
/** 选中的文字作为下一条普通消息发给模型 */
const emit = defineEmits<{ choose: [text: string] }>()
const selected = ref<string[]>([])
</script>

<style scoped>
.assistant-choice-card {
  display: grid;
  gap: 10px;
  max-width: 560px;
  margin-top: 10px;
  padding: 12px 14px;
  border: 1px solid var(--el-color-primary-light-7);
  border-radius: 10px;
}

.assistant-choice-card p {
  margin: 0;
  font-size: 13px;
}

.choice-options {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.choice-options .el-button {
  margin: 0;
}

.assistant-choice-card > .el-button {
  justify-self: start;
}
</style>
