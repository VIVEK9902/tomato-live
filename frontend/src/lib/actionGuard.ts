/**
 * Lightweight single-flight guard ensuring rapid duplicate clicks cannot fire
 * concurrent identical mutations (e.g. demo provisioning, accept, status updates).
 */
export class ActionGuard {
  private readonly pendingKeys = new Set<string>()

  isPending(key: string): boolean {
    return this.pendingKeys.has(key)
  }

  async run<T>(key: string, fn: () => Promise<T>): Promise<{ executed: true; value: T } | { executed: false }> {
    if (this.pendingKeys.has(key)) {
      return { executed: false }
    }
    this.pendingKeys.add(key)
    try {
      const value = await fn()
      return { executed: true, value }
    } finally {
      this.pendingKeys.delete(key)
    }
  }
}
