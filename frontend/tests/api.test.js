import test from 'node:test'
import assert from 'node:assert/strict'
import { requestFailure, request } from '../src/services/api.js'
import { parseFinancial, serializeFinancial } from '../src/utils/money.js'
import { refund, transfer } from '../src/utils/operation.js'

test('Only a quota failure starts a cooldown and no transport details escape', () => {
  for (const status of [400, 401, 403, 404, 409, 429, 500, 502, 503]) {
    const error = requestFailure({ status, headers: { 'retry-after': '17' }, data: 'private response' })
    assert.equal(error.status, status)
    assert.equal(error.wait, status === 429 ? 17 : 0)
    assert(!String(error).includes('private response'))
    assert.deepEqual(Object.keys(error), ['status', 'wait'])
  }
  assert.notEqual(requestFailure().message, requestFailure({ status: 401 }).message)
  for (const value of ['0', '-2', 'invalid', '1.2']) {
    assert.equal(requestFailure({ status: 429, headers: { 'retry-after': value } }).wait, 60)
  }
})

test('Unexpected destinations are rejected before sending an authenticated request', async () => {
  for (const path of ['//example.invalid', 'https://example.invalid', '../wallets']) {
    await assert.rejects(request('', undefined, { resource: path }), /Invalid resource/)
    await assert.rejects(request('', undefined, { resource: 'wallets', id: path }), /Invalid resource/)
    await assert.rejects(
      request('', undefined, { resource: 'refunds', id: crypto.randomUUID(), entryId: path }),
      /Invalid resource/,
    )
  }
})

test('Changing the selected record cannot change a pending refund or transfer', () => {
  const owner = crypto.randomUUID()
  const record = parseFinancial(
    '{"amount":999999999999999.9999,"refundedAmount":0.0001,"remainingRefundableAmount":999999999999999.9998,"balance":999999999999999.9999}',
  )
  Object.assign(record, { status: 'SUCCESS', currency: 'INR', id: owner })
  const recipient = crypto.randomUUID()
  const paymentRefund = refund(record, record.remainingRefundableAmount, 'Original')
  const outgoing = transfer(record, recipient, record.balance)
  record.id = crypto.randomUUID()
  record.currency = 'USD'
  for (const intent of [paymentRefund, outgoing]) {
    assert.equal(intent.id, owner)
    assert.equal(intent.currency, 'INR')
    assert.throws(() => {
      intent.id = record.id
    })
  }
  assert.equal(serializeFinancial(paymentRefund.body), '{"amount":999999999999999.9998,"reason":"Original"}')
  assert.equal(outgoing.body.receiverWalletId, recipient)
  assert.equal(outgoing.amount, '999999999999999.9999')
})
