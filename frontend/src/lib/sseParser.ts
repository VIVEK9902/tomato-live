export interface ParsedSseEvent {
  event: string
  id: string | null
  data: string
}

/**
 * Incremental Server-Sent Events parser compliant with the EventSource framing rules:
 * - Handles LF, CRLF, and CR line endings split arbitrarily across chunks.
 * - Handles multi-line `data:` fields joined with `\n`.
 * - Ignores `: comment` heartbeats while invoking `onComment`.
 * - Buffers incomplete trailing frames until terminated by a blank line.
 */
export class SseStreamParser {
  private buffer = ''
  private pendingCR = false
  private eventType = 'message'
  private eventId: string | null = null
  private dataLines: string[] = []
  private readonly onEvent: (event: ParsedSseEvent) => void
  private readonly onComment?: (comment: string) => void

  constructor(options: {
    onEvent: (event: ParsedSseEvent) => void
    onComment?: (comment: string) => void
  }) {
    this.onEvent = options.onEvent
    this.onComment = options.onComment
  }

  push(chunk: string): void {
    let input = chunk
    if (this.pendingCR) {
      this.pendingCR = false
      if (input.startsWith('\n')) {
        input = input.slice(1)
      }
    }

    let lineStart = 0
    for (let i = 0; i < input.length; i++) {
      const ch = input[i]
      if (ch === '\n' || ch === '\r') {
        const line = this.buffer + input.slice(lineStart, i)
        this.buffer = ''
        if (ch === '\r') {
          if (i + 1 < input.length) {
            if (input[i + 1] === '\n') {
              i++
            }
          } else {
            this.pendingCR = true
          }
        }
        lineStart = i + 1
        this.processLine(line)
      }
    }

    if (lineStart < input.length) {
      this.buffer += input.slice(lineStart)
    }
  }

  /**
   * Discards any incomplete trailing frame without dispatching partial data.
   */
  reset(): void {
    this.buffer = ''
    this.pendingCR = false
    this.eventType = 'message'
    this.eventId = null
    this.dataLines = []
  }

  private processLine(line: string): void {
    if (line === '') {
      this.dispatch()
      return
    }
    if (line.startsWith(':')) {
      this.onComment?.(line.slice(1).trimStart())
      return
    }
    const colonIdx = line.indexOf(':')
    const field = colonIdx === -1 ? line : line.slice(0, colonIdx)
    let value = colonIdx === -1 ? '' : line.slice(colonIdx + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }

    if (field === 'event') {
      this.eventType = value || 'message'
    } else if (field === 'data') {
      this.dataLines.push(value)
    } else if (field === 'id' && !value.includes('\0')) {
      this.eventId = value
    }
  }

  private dispatch(): void {
    if (this.dataLines.length === 0) {
      this.eventType = 'message'
      this.eventId = null
      return
    }
    const parsed: ParsedSseEvent = {
      event: this.eventType || 'message',
      id: this.eventId,
      data: this.dataLines.join('\n'),
    }
    this.eventType = 'message'
    this.eventId = null
    this.dataLines = []
    this.onEvent(parsed)
  }
}
