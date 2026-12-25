import { positiveAmount } from './money.js'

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
