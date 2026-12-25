import test from 'node:test'
import assert from 'node:assert/strict'
import { units, decimal, parseFinancial, serializeFinancial, supportsExactMoney } from '../src/utils/money.js'

const maximum = '999999999999999.9999'

test('Browsers without original JSON tokens cannot enable live access', t => {
  assert.equal(supportsExactMoney(), true)
  const parse = JSON.parse
  t.mock.method(JSON, 'parse', (text, revive) => parse(text, (key, value) => revive(key, value)))
  assert.equal(supportsExactMoney(), false)
  assert.throws(() => parseFinancial('{"balance":999999999999999.9999}'), RangeError)
})

test('Listing preserves original decimal tokens and numeric pagination', () => {
  const page = parseFinancial('{"items":[{"balance":999999999999999.9999,"amount":1.2300,"refundedAmount":0,"remainingRefundableAmount":1.23}],"page":0}')
  assert.deepEqual(page, { items: [{ balance: maximum, amount: '1.2300',
    refundedAmount: '0', remainingRefundableAmount: '1.23' }], page: 0 })
})

test('Formatting and sums stay exact across the safe integer boundary', () => {
  assert.equal(decimal(units('0')), '0.0000')
  assert.equal(decimal(units('0.1') + units('0.2')), '0.3000')
  assert.equal(decimal(units(maximum) - 1n), '999999999999999.9998')
  assert.equal(decimal(units(maximum) + 1n), '1000000000000000.0000')
})

test('Writes preserve numeric JSON contracts without floating point', () => {
  assert.equal(serializeFinancial({ amount: maximum }), '{"amount":999999999999999.9999}')
  assert.equal(serializeFinancial({ amount: '0.1' }), '{"amount":0.1000}')
})

test('Invalid, oversized or rounded input fails closed', () => {
  for (const amount of [1.2, '1.23456', '-1', '1e3', '1000000000000000', '']) {
    assert.throws(() => serializeFinancial({ amount }), RangeError)
  }
  assert.throws(() => parseFinancial('{"balance":0.00001}'), RangeError)
})
