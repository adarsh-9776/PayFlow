const fields = new Set(['balance', 'amount', 'refundedAmount', 'remainingRefundableAmount'])

export function supportsExactMoney() {
  const sample = '999999999999999.9999'
  return typeof BigInt === 'function' && typeof JSON.rawJSON === 'function' &&
    JSON.parse(sample, (key, value, context) => context?.source) === sample
}

export function units(value) {
  if (typeof value !== 'string' || !/^(0|[1-9]\d{0,14})(\.\d{1,4})?$/.test(value)) {
    throw new RangeError('Expected a nonnegative decimal with up to four fractional digits.')
  }
  const [whole, fraction = ''] = value.split('.')
  return BigInt(whole + fraction.padEnd(4, '0'))
}

export function decimal(value) {
  if (typeof value !== 'bigint' || value < 0n) throw new RangeError('Invalid monetary units.')
  return value / 10000n + '.' + String(value % 10000n).padStart(4, '0')
}

export function parseFinancial(text) {
  // Read the original token, never the rounded JS number supplied to the reviver.
  return JSON.parse(text, (key, value, context) => {
    if (!fields.has(key)) return value
    const token = context?.source
    units(token)
    return token
  })
}

export function serializeFinancial(body) {
  return JSON.stringify(body, (key, value) =>
    fields.has(key) ? JSON.rawJSON(decimal(units(value))) : value)
}
