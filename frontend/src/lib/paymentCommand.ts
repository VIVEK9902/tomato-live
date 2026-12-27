const UUID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

const AMOUNT_PATTERN = /^\d+(?:\.\d{1,2})?$/

export function isValidUuid(value: string): boolean {
  return UUID_PATTERN.test(value.trim())
}

/**
 * Builds the exact local terminal payment simulation command strictly from a
 * validated server UUID and exact order total. Never embeds any secret.
 */
export function buildLocalPaymentCommand(orderId: string, total: number | string): string | null {
  const cleanId = orderId.trim()
  if (!UUID_PATTERN.test(cleanId)) {
    return null
  }
  const amountStr = typeof total === 'number' ? total.toFixed(2) : total.trim()
  if (!AMOUNT_PATTERN.test(amountStr) || Number(amountStr) <= 0) {
    return null
  }
  const normalized = Number(amountStr).toFixed(2)
  return `python scripts/send-payment.py --order-id ${cleanId} --amount ${normalized}`
}
