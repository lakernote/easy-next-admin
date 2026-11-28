import { describe, expect, it, vi } from 'vitest'

vi.mock('@/api/request', () => ({ default: {} }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({}) }))

import { consumeSseBuffer } from './api'
import type { ChatStreamEvent } from './types'

describe('consumeSseBuffer', () => {
  it('parses complete blocks and keeps the unfinished tail', () => {
    const events: ChatStreamEvent[] = []
    const rest = consumeSseBuffer(
      'event:progress\ndata:{"event":"progress","text":"正在思考"}\n\n' +
        'event:delta\r\ndata:{"event":"delta","text":"你"}\r\n\r\n' +
        'event:done\ndata:{"event":"do',
      e => events.push(e)
    )

    expect(events.map(e => e.text)).toEqual(['正在思考', '你'])
    expect(rest).toBe('event:done\ndata:{"event":"do')
  })

  it('ignores heartbeat comments', () => {
    const events: ChatStreamEvent[] = []
    consumeSseBuffer(':heartbeat\n\n', e => events.push(e))
    expect(events).toHaveLength(0)
  })
})
