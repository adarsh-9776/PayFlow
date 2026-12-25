import test from 'node:test'
import assert from 'node:assert/strict'
import { refund, remaining, transfer, source, submitOnce, uncertain } from '../src/utils/operation.js'
import { serializeFinancial } from '../src/utils/money.js'

const payment = { id: crypto.randomUUID(), currency: 'INR', status: 'SUCCESS',
  amount: '250', refundedAmount: '50.0001', remainingRefundableAmount: '199.9999' }
const wallet = { id: crypto.randomUUID(), currency: 'INR', balance: '999999999999999.9999' }
const recipient = crypto.randomUUID()

test('Reason normalization matches server whitespace and UTF-16 length rules', () => {
  assert.equal(refund(payment, '1', '\u001cReturned\u001f').body.reason, 'Returned')
  assert.equal(refund(payment, '1', '\u00a0Returned\u00a0').body.reason, '\u00a0Returned\u00a0')
  assert.throws(() => refund(payment, '1', '🚚'.repeat(128)))
})

test('Conflicting ledger sources and invalid directions cannot be labelled as valid entries', () => {
  assert.equal(source({ type: 'CREDIT', paymentId: payment.id }), null)
  assert.equal(source({ type: 'DEBIT', refundId: crypto.randomUUID() }), null)
  assert.equal(source({ type: 'DEBIT', transferId: crypto.randomUUID(), paymentId: payment.id }), null)
  assert.equal(source({ type: 'UNKNOWN' }), null)
})

test('Partial and full refunds preserve the exact remainder and normalized reason', () => {
  assert.equal(remaining(payment), '199.9999')
  assert.deepEqual(refund(payment, '0.00010', '  Returned  ').body, { amount: '0.0001', reason: 'Returned' })
  assert.equal(serializeFinancial(refund(payment, remaining(payment), ' ').body), '{"amount":199.9999}')
  assert.equal(payment.status, 'SUCCESS')
})

test('Refunds reject invalid amounts, unsafe reasons and unavailable balances', () => {
  for (const input of ['0', '-1', '200', '0.00001']) assert.throws(() => refund(payment, input))
  for (const reason of ['x'.repeat(256), 'a'.repeat(64), 'bad\0value']) {
    assert.throws(() => refund(payment, '1', reason))
  }
  for (const status of ['PENDING', 'PROCESSING', 'FAILED']) {
    assert.throws(() => refund({ ...payment, status }, '1'))
  }
  assert.throws(() => refund({ ...payment, remainingRefundableAmount: '0' }, '1'))
  assert.throws(() => refund({ ...payment, refundedAmount: '250', remainingRefundableAmount: '0' }, '1'))
})

test('Transfers require a distinct valid UUID and an exact affordable amount', () => {
  for (const target of [wallet.id.toUpperCase(), 'unknown', '', recipient + '0']) {
    assert.throws(() => transfer(wallet, target, '1'))
  }
  for (const amount of ['-1', '0', '0.00001', '1.0001', '1000000000000000']) {
    assert.throws(() => transfer({ ...wallet, balance: '1' }, recipient, amount))
  }
  assert.equal(serializeFinancial(transfer(wallet, recipient.toUpperCase(), wallet.balance).body),
    '{"receiverWalletId":"' + recipient + '","amount":999999999999999.9999}')
})

test('Concurrent submissions and explicit retries keep one immutable intent per operation', async () => {
  for (const create of [() => refund(payment, '1', 'Reason'), () => transfer(wallet, recipient, '1')]) {
    const intent = create()
    const lock = { current: null }
    const attempts = []
    const send = async request => {
      attempts.push([request.token, serializeFinancial(request.body)])
      if (attempts.length === 1) throw new Error('Lost response')
    }
    const first = submitOnce(lock, intent, send)
    await submitOnce(lock, intent, send)
    await assert.rejects(first, /Lost response/)
    assert.equal(attempts.length, 1)
    assert(uncertain(502))
    assert(Object.isFrozen(intent.body))
    await submitOnce(lock, intent, send)
    assert.deepEqual(attempts[0], attempts[1])
    assert.match(intent.token, /^[a-f0-9-]{36}$/)
    assert.notEqual(create().token, intent.token)
  }
})

test('Transaction sources use direction and linked references', () => {
  assert.equal(source({ type: 'CREDIT' }), 'Manual credit')
  assert.equal(source({ type: 'DEBIT' }), 'Manual debit')
  assert.equal(source({ type: 'DEBIT', paymentId: payment.id }), 'Payment debit')
  assert.equal(source({ type: 'CREDIT', refundId: crypto.randomUUID() }), 'Refund credit')
  assert.equal(source({ type: 'DEBIT', transferId: crypto.randomUUID() }), 'Outgoing transfer debit')
  assert.equal(source({ type: 'CREDIT', transferId: crypto.randomUUID() }), 'Incoming transfer credit')
})
