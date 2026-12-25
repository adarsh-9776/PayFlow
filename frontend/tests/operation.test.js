import test from 'node:test'
import assert from 'node:assert/strict'
import { positiveAmount, serializeFinancial, parseFinancial } from '../src/utils/money.js'
import { findWallet, operation, submitOnce, uncertain } from '../src/utils/operation.js'

test('Wallet recovery locates a currency beyond the first page without another write', async () => {
  const currencies = ['AUD', 'CAD', 'EUR', 'INR', 'USD']
  const read = async ({ resource, page, body }) => {
    assert.equal(resource, 'wallets')
    assert.equal(body, undefined)
    const items = currencies.slice(page * 2, page * 2 + 2).map(currency => ({ currency }))
    return { items, size: 2, totalElements: currencies.length }
  }
  assert.equal((await findWallet('USD', read)).currency, 'USD')
  assert.equal((await findWallet('INR', read)).currency, 'INR')
  assert.equal(await findWallet('GBP', read), null)
  assert.equal(await findWallet('USD', async () => undefined), undefined)
})

test('Positive amounts accept equivalent trailing zeros without rounding', () => {
  assert.equal(positiveAmount('0001.020000'), '1.0200')
  assert.equal(positiveAmount('0.00010'), '0.0001')
  for (const bad of ['0', '0.00000', '-2', '+2', '.2', '1.', '1e5', '1.23451', '1000000000000000', 1, ' 1']) {
    assert.throws(() => positiveAmount(bad))
  }
  for (const currency of ['inr', 'IN', 'INRR', '12?']) {
    assert.throws(() => operation('wallet', currency))
  }
})

test('Exact request and historical transaction balance survive the maximum value', () => {
  const maximum = '999999999999999.9999'
  const intent = operation('credit', 'USD', maximum)
  assert.equal(serializeFinancial(intent.body), '{"currency":"USD","amount":999999999999999.9999}')
  assert.equal(parseFinancial('{"resultingBalance":999999999999999.9999}').resultingBalance, maximum)
})

test('Explicit retries reuse frozen details and key after a lost response', async () => {
  for (const kind of ['credit', 'debit', 'payment']) {
    const intent = operation(kind, 'INR', '12.3')
    const lock = { current: null }
    const send = async request => {
      assert.equal(request.token, intent.token)
      assert.equal(serializeFinancial(request.body), '{"currency":"INR","amount":12.3000}')
      throw new Error('Timeout')
    }
    await assert.rejects(submitOnce(lock, intent, send), /Timeout/)
    assert.throws(() => { intent.body.amount = '99' })
    assert.equal(await submitOnce(lock, intent, async retry => retry.token), intent.token)
    assert.match(intent.token, /^[a-f0-9-]{36}$/)
    assert.notEqual(operation(kind, 'INR', '12.3').token, intent.token)
  }
})

test('Concurrent clicks submit one operation and release the lock on completion', async () => {
  const lock = { current: null }
  const intent = operation('payment', 'USD', '2')
  let calls = 0
  const send = async () => ++calls
  await Promise.all([submitOnce(lock, intent, send), submitOnce(lock, intent, send)])
  assert.equal(calls, 1)
  assert.equal(lock.current, null)
})

test('Processing sends no body or retry key and ambiguous failures require reconciliation', () => {
  const process = operation('process', 'INR', '1', crypto.randomUUID())
  assert.equal(process.body, undefined)
  assert.equal(process.token, undefined)
  assert.equal(operation('wallet', 'INR').token, undefined)
  for (const status of [undefined, 408, 500, 502, 504]) assert.equal(uncertain(status), true)
  for (const status of [400, 401, 403, 404, 409, 429, 503]) assert.equal(uncertain(status), false)
})
