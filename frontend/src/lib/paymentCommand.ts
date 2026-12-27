const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

const AMOUNT_PATTERN = /^\d+(?:\.\d{1,2})?$/

export function isValidUuid(value: string): boolean {
  return UUID_PATTERN.test(value.trim())
}

/**
 * Build a terminal command for the configured API origin.
 * Only canonical web origins with a restricted ASCII host are safe to copy into a shell.
 */
export function buildPaymentCommand(orderId: string, total: number | string, apiBaseUrl: string): string | null {
  let api: URL
  try {
    api = new URL(apiBaseUrl)
  } catch {
    return null
  }
  // Never put URL credentials, arbitrary paths, query strings or shell syntax on the clipboard.
  if (apiBaseUrl !== api.origin && apiBaseUrl !== api.origin + '/') return null
  if (!/^[a-z0-9.-]+$/.test(api.hostname)) return null
  const loopback = api.hostname === 'localhost' || api.hostname === '127.0.0.1'
  if (api.protocol !== 'https:' && !(loopback && api.protocol === 'http:')) return null

  const cleanId = orderId.trim()
  if (!UUID_PATTERN.test(cleanId)) {
    return null
  }
  const amountStr = typeof total === 'number' ? total.toFixed(2) : total.trim()
  if (!AMOUNT_PATTERN.test(amountStr) || Number(amountStr) <= 0) {
    return null
  }
  const normalized = Number(amountStr).toFixed(2)
  return `python scripts/send-payment.py --base-url ${api.origin} --order-id ${cleanId} --amount ${normalized}`
}
