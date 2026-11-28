import { ref } from 'vue'
import { streamAssistantChat } from './api'
import type { ChatRequest, ChatResponse } from './types'

/** 一轮 SSE 对话：进度文字、流式文本、停止。 */
export function useAssistantStream() {
  const progressText = ref('')
  const streamingText = ref('')
  const stopping = ref(false)
  let controller: AbortController | null = null

  async function run(payload: ChatRequest, onUpdate?: () => void): Promise<ChatResponse> {
    progressText.value = ''
    streamingText.value = ''
    stopping.value = false
    controller = new AbortController()
    let result: ChatResponse | undefined
    try {
      await streamAssistantChat(
        payload,
        event => {
          if (event.event === 'progress') {
            // 新的一步开始：上一步调用 Tool 前的过渡文字作废
            progressText.value = event.text || ''
            streamingText.value = ''
          } else if (event.event === 'delta') {
            streamingText.value += event.text || ''
          } else if (event.event === 'error') {
            throw new Error(event.text || '消息发送失败，请稍后重试')
          } else if (event.event === 'done' && event.response) {
            result = event.response
          }
          onUpdate?.()
        },
        controller.signal
      )
    } finally {
      controller = null
    }
    if (!result) throw new Error('助手连接已结束，但没有返回结果')
    return result
  }

  function stop() {
    stopping.value = true
    controller?.abort()
  }

  function reset() {
    progressText.value = ''
    streamingText.value = ''
    stopping.value = false
  }

  return { progressText, streamingText, stopping, run, stop, reset }
}
