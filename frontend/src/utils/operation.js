import { positiveAmount, units, decimal } from './money.js'

export function operation(kind, currency, input, id) {
  if (!/^[A-Z]{3}$/.test(currency)) throw new Error('Enter three uppercase letters, for example INR.')
  const amount = kind === 'wallet' ? undefined : positiveAmount(input)
  const resource = ['payment', 'process'].includes(kind) ? 'payments' : 'wallets'
  const action = ['credit', 'debit', 'process'].includes(kind) ? kind : undefined
  const token = ['payment', 'credit', 'debit'].includes(kind) ? crypto.randomUUID() : undefined
  const body = kind === 'process' ? undefined : Object.freeze(amount ? { currency, amount } : { currency })
  return Object.freeze({ resource, id, kind, action, token, body, currency, amount })
}

export function uncertain(status) {
  return !status || status === 408 || (status >= 500 && status !== 503)
}

// Wallet listings are sorted by currency. Search pages without scanning every wallet.
export async function findWallet(currency, send) {
  let low = 0
  let high = 0
  while (low <= high) {
    const page = Math.floor((low + high) / 2)
    const result = await send({ resource: 'wallets', page })
    if (!result) return
    const { items, totalElements, size } = result
    if (!items.length) return null
    const match = items.find(wallet => wallet.currency === currency)
    if (match) return match
    if (page === 0) high = Math.ceil(totalElements / size) - 1
    if (currency > items.at(-1).currency) low = page + 1
    else high = page - 1
  }
  return null
}

// Claim the intent synchronously, including double clicks before React renders.
export async function submitOnce(lock, intent, send) {
  if (lock.current) return
  lock.current = intent
  try {
    return await send(intent)
  } finally {
    if (lock.current === intent) lock.current = null
  }
}

export function remaining(payment) {
  if (payment.status !== 'SUCCESS') return '0.0000'
  const available = units(payment.remainingRefundableAmount)
  const difference = units(payment.amount) - units(payment.refundedAmount)
  // Historical standalone payments may have no associated wallet debit.
  return available === difference ? decimal(available) : '0.0000'
}

// Java treats control separators as whitespace but preserves nonbreaking spaces.
function isWhitespace(character) {
  const code = character.charCodeAt(0)
  return (code >= 9 && code <= 13) || (code >= 28 && code <= 32) ||
    /[\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]/.test(character)
}

function stripReason(reason) {
  let start = 0
  let end = reason.length
  while (start < end && isWhitespace(reason[start])) start++
  while (end > start && isWhitespace(reason[end - 1])) end--
  return reason.slice(start, end)
}

export function refund(payment, input, reason = '') {
  const amount = positiveAmount(input)
  const limit = units(remaining(payment))
  if (!limit) throw new Error('This payment has no refundable balance.')
  if (units(amount) > limit) throw new Error('Amount exceeds the remaining refundable balance.')
  const text = stripReason(reason)
  if (text.length > 255 || text.includes('\0') || /[a-f0-9]{64}/i.test(text)) {
    throw new Error('Use up to 255 characters without credentials or invalid characters.')
  }
  const body = Object.freeze(text ? { amount, reason: text } : { amount })
  return Object.freeze({ kind: 'refund', resource: 'refunds', id: payment.id,
    currency: payment.currency, amount, body, token: crypto.randomUUID() })
}

export function transfer(wallet, recipient, input) {
  const receiverWalletId = recipient.trim().toLowerCase()
  if (!/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(receiverWalletId)) {
    throw new Error('Enter a complete destination wallet UUID.')
  }
  if (receiverWalletId === wallet.id.toLowerCase()) throw new Error('Choose a different wallet.')
  const amount = positiveAmount(input)
  if (units(amount) > units(wallet.balance)) throw new Error('Insufficient available balance.')
  return Object.freeze({ kind: 'transfer', resource: 'transfers', id: wallet.id,
    currency: wallet.currency, amount, token: crypto.randomUUID(),
    body: Object.freeze({ receiverWalletId, amount }) })
}

export function source(row) {
  const references = [row.paymentId, row.refundId, row.transferId].filter(Boolean)
  if (references.length > 1 || !['CREDIT', 'DEBIT'].includes(row.type) ||
      (row.paymentId && row.type !== 'DEBIT') || (row.refundId && row.type !== 'CREDIT')) return null
  if (row.paymentId) return 'Payment debit'
  if (row.refundId) return 'Refund credit'
  if (row.transferId) return row.type === 'DEBIT' ? 'Outgoing transfer debit' : 'Incoming transfer credit'
  return row.type === 'DEBIT' ? 'Manual debit' : 'Manual credit'
}
