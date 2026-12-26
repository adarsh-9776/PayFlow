import assert from 'node:assert/strict'
import { randomUUID as id, randomBytes } from 'node:crypto'
import { setTimeout as delay } from 'node:timers/promises'
import { chromium } from 'playwright-core'
import axe from 'axe-core'
import { withStack } from './stack.js'

async function verify(
  browser,
  { origin: base, merchants: [a, b, c], passwords, sql, exposed, revoke, pauseRedis, exhaustQuota },
) {
  const mark = (message) => console.log(message)
  const p = await browser.newPage({ reducedMotion: 'reduce' })
  const errors = []
  const sessionIds = new Set()
  p.setDefaultTimeout(9000)
  p.on('pageerror', (e) => errors.push(e.name))
  p.on('console', (msg) => {
    if (exposed(msg.text()) || [...sessionIds].some(value => msg.text().includes(value))) errors.push('Credential in console')
    if (['error', 'warning'].includes(msg.type()) && !msg.text().includes('Failed to load resource'))
      errors.push(msg.type())
  })
  const calls = []
  const responses = []
  p.on('response', async (res) => {
    if (!res.url().startsWith(base + '/api/v1/')) return
    responses.push(res.status())
    const header = await res.headerValue('set-cookie')
    const value = header?.match(/(?:PAYFLOW_LOCAL|__Host-PAYFLOW)=([^;]+)/)?.[1]
    if (value) sessionIds.add(value)
    if (res.status() === 429 && !(Number(res.headers()['retry-after']) > 0)) errors.push('Missing Retry-After')
    if (process.argv.includes('--compose') && res.status() !== 500 &&
        !res.headers()['cache-control']?.includes('no-store')) errors.push('Missing API cache policy')
  })
  p.on('request', (req) => {
    if (exposed(req.url())) errors.push('Credential in URL')
    if (req.headers()['x-api-key']) errors.push('Unexpected merchant API key')
    if (req.headers()['x-csrf-token'] && !req.url().startsWith(base + '/api/v1/')) errors.push('External CSRF header')
    if (req.url().includes('/api/v1/') && !req.url().includes('/api/v1/auth/')) {
      if (!req.headers()['x-csrf-token']) errors.push('Missing session binding')
      if (!req.url().startsWith(base + '/api/v1/')) errors.push('Unexpected destination')
      calls.push(req.method() + ' ' + new URL(req.url()).pathname.replace(/[0-9a-f-]{36}/g, ':id'))
    }
  })
  const issues = new Set()
  async function scan() {
    // Run the local test library in the automation context without relaxing the site's CSP.
    if (!(await p.evaluate(() => Boolean(window.axe)))) await p.evaluate(axe.source)
    const failures = await p.evaluate(async () => {
      const result = await window.axe.run(document, {
        runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa'] },
      })
      return result.violations.flatMap((v) => v.nodes.map((n) => v.id + ' ' + n.target.join(' ')))
    })
    for (const issue of failures)
      if (!issues.has(issue)) {
        console.log('Accessibility:', issue)
        issues.add(issue)
      }
  }
  const sizes = [
    [1440, 900],
    [1280, 800],
    [768, 1024],
    [390, 844],
    [320, 800],
  ]
  async function responsive() {
    for (const [width, height] of sizes) {
      await p.setViewportSize({ width, height })
      await fits()
    }
    await p.setViewportSize({ width: 1440, height: 900 })
  }
  async function fits() {
    await p.waitForFunction(() => document.documentElement.scrollWidth <= innerWidth)
  }
  const find = (t) => p.getByText(t, { exact: false }).first().waitFor()
  const click = (name) => p.getByRole('button', { name }).click()
  const login = async (key) => {
    const index = [a, b, c].indexOf(key)
    await p.fill('#merchant', 'qa-' + Math.max(0, index))
    await p.fill('#password', passwords[index] ?? key)
    await click('Open dashboard')
  }
  console.log(browser.version())

  const button = (name) => p.getByRole('button', { name, exact: true })
  const nav = async (label) => {
    if (p.viewportSize().width < 1024) await click('Open navigation')
    await p.locator('nav:visible').getByRole('link', { name: label, exact: true }).click()
  }
  const form = (name) => p.locator('form').filter({ has: button(name) })
  const fill = async (name, amount, currency) => {
    const f = form(name)
    if (currency) await f.locator('[name=currency]').fill(currency)
    if (amount) await f.locator('[name=amount]').fill(amount)
    await button(name).click()
  }
  const confirm = async () => {
    await button('Confirm').click()
  }

  const exact = async (t) => p.getByText(t, { exact: true }).first().waitFor()

  const link = (name) => p.getByRole('link', { name, exact: true }).first().click()
  const open = async (label) => {
    await nav(label)
    await p.locator('.wallet-grid a').filter({ hasText: 'INR' }).click()
  }
  const sign = async (key) => {
    await click('Log out')
    await login(key)
    await find('Payments ·')
  }
  const create = async (currency) => {
    await nav('Wallets')
    await fill('Create wallet', null, currency)
    await confirm()
    await exact(currency + ' 0.0000')
    return p.url().split('/').pop()
  }
  const first = async () => p.locator('tbody a').first().click()
  const amount = async (value) => p.fill('input[name=amount]', value)

  async function lost(pattern) {
    let original
    // Commit the real write before withholding the response from the browser.
    await p.route(
      pattern,
      async (route) => {
        const req = route.request()
        const res = await route.fetch()
        original = {
          status: res.status(),
          key: req.headers()['idempotency-key'],
          body: req.postData(),
          url: req.url(),
        }
        await route.abort('failed')
      },
      { times: 1 },
    )
    const before = calls.length
    await button('Confirm').evaluate((el) => {
      el.click()
      el.click()
    })
    await find('may have succeeded')
    assert.equal(calls.length - before, 1)
    assert.equal(original.status, 201)
    await p.keyboard.press('Escape')
    const oldUrl = p.url()
    await p.evaluate(() => history.back())
    await p.waitForFunction((old) => location.href !== old, oldUrl)
    const [response] = await Promise.all([p.waitForResponse(pattern), click('Retry same operation')])
    const sent = response.request()
    assert(
      original.key &&
        original.key === sent.headers()['idempotency-key'] &&
        original.body === sent.postData() &&
        original.url === sent.url(),
    )
    assert.equal(response.status(), 200)
  }
  const balance = (wid, val) => assert.equal(sql("select balance from wallets where id='" + wid + "'"), val)
  const api = (key, path, body) =>
    fetch(base + '/api/v1/' + path, {
      method: body ? 'POST' : 'GET',
      headers: {
        'X-API-Key': key,
        ...(body ? { 'Content-Type': 'application/json', 'Idempotency-Key': id() } : {}),
      },
      body,
      signal: AbortSignal.timeout(5000),
    })

  for (const path of [
    'dashboard',
    'payments',
    'wallets',
    'transactions',
    'transfers',
    'settings',
    'refunds',
  ]) {
    await p.goto(base + '/' + path)
    await p.waitForURL('**/access')
  }
  await scan()
  await responsive()
  const zoom = await p.addStyleTag({ content: 'body { zoom: 2; }' })
  await fits()
  await zoom.evaluate((el) => el.remove())
  await link('Explore sample data')
  await find('Preview')
  await responsive()
  await p.setViewportSize({ width: 320, height: 800 })
  await click('Open navigation')
  await p.keyboard.press('Escape')
  await p.locator('dialog[open]').waitFor({ state: 'hidden' })
  assert(await button('Open navigation').evaluate((el) => el === document.activeElement))
  await p.setViewportSize({ width: 1440, height: 900 })
  assert.equal(calls.length, 0)
  await p.goto(base + '/access')
  await p.locator('#merchant').waitFor()
  await p.keyboard.press('Tab')
  assert.equal(await p.evaluate(() => document.activeElement.id), 'merchant')
  await login(randomBytes(32).toString('hex'))
  await find('Invalid username or password')
  await login(a)
  await find('No wallets yet')
  assert.equal(calls.length, 2)
  const sessionCookies = await p.context().cookies()
  assert.equal(sessionCookies.length, 1)
  assert(sessionIds.has(sessionCookies[0].value))
  assert.equal(await p.evaluate(async () => localStorage.length + sessionStorage.length +
    (await indexedDB.databases()).length), 0)
  assert(sessionCookies[0].httpOnly && sessionCookies[0].sameSite === 'Strict')
  assert.equal(await p.evaluate(() => document.cookie.length), 0)
  await p.reload()
  await find('No wallets yet')
  await click('Log out')
  await p.locator('#merchant').waitFor()
  await p.goto(base + '/refunds', { waitUntil: 'domcontentloaded' })
  await p.waitForURL('**/access')
  mark('Protected routes, preview, invalid credentials, reload and logout passed')
  await p.setViewportSize({ width: 1440, height: 900 })
  await login(a)
  await find('No wallets yet')
  const A = await create('INR')
  await sign(b)
  const B = await create('INR')
  await sign(a)
  await open('Wallets')
  await fill('Add simulated funds', '1000.0000')
  await p.keyboard.press('Escape')
  await p.locator('dialog[open]').waitFor({ state: 'hidden' })
  assert(await button('Add simulated funds').evaluate((el) => el === document.activeElement))
  await click('Add simulated funds')
  await confirm()
  await exact('INR 1000.0000')
  balance(A, '1000.0000')
  await nav('Payments')
  await fill('Create payment', '250', 'INR')
  await confirm()
  await exact('PENDING')
  balance(A, '1000.0000')
  const pid = p.url().split('/').pop()
  assert.equal((await api(a, 'payments/' + pid + '/refunds', '{"amount":1}')).status, 409)
  await click('Process payment')
  await p.route(
    '**/process',
    async (r) => {
      await r.fetch()
      await r.abort('failed')
    },
    { times: 1 },
  )
  await confirm()
  await find('may have succeeded')
  await click('Check records')
  await exact('SUCCESS')
  balance(A, '750.0000')
  mark('payment approved, pending refund rejected')
  await link('Manage refunds')
  await amount('250.0001')
  await click('Review refund')
  await find('exceeds the remaining')
  await amount('50')
  await p.fill('[name=reason]', '<b>Returned item</b>')
  await click('Review refund')
  await lost('**/refunds')
  await find('Current wallet balance · INR 800.0000')
  balance(A, '800.0000')
  const rid = p.url().split('/').pop()
  await exact('PARTIALLY REFUNDED')
  await exact('SUCCESS')
  await link('← Back to refunds')
  await find('1 total')
  await scan()
  await first()
  await find('Reason · <b>Returned item</b>')
  assert.equal(await p.locator('main b').filter({ hasText: 'Returned item' }).count(), 0)
  mark('refund retry, detail and history passed')
  await open('Transfers')
  const prepare = async (dest, val) => {
    await p.fill('[name=recipient]', dest)
    await amount(val)
    await click('Review transfer')
  }
  await prepare(A, '1')
  await find('different wallet')
  await prepare(B, '800.0001')
  await find('Insufficient available')
  await prepare(B, '150')
  await responsive()
  assert.equal(await p.evaluate(() => document.activeElement.id), 'confirm-heading')
  await p.keyboard.down('Enter')
  await p.keyboard.down('Enter')
  await p.keyboard.up('Enter')
  assert(await button('Confirm').isDisabled())
  await p.keyboard.press('Enter')
  assert(await button('Confirm').isDisabled())
  await p.getByRole('checkbox').check()
  await fits()
  await scan()
  await lost('**/transfers')
  await find('Outgoing transfer')
  await exact('INR 650.0000')
  const tid = p.url().split('/').pop()
  await link('← Back to transfers')
  await exact('Outgoing')
  await first()
  await find('Outgoing transfer')
  await open('Transactions')
  await find('4 total')
  await find('Outgoing transfer debit')
  await find('Refund credit')
  await find('Payment debit')
  await find('Manual credit')
  await responsive()
  await scan()
  await p.setViewportSize({ width: 768, height: 1024 })
  await sign(b)
  await exact('150.0000')
  await open('Transfers')
  await exact('Incoming')
  await fits()
  await scan()
  await first()
  await find('Incoming transfer')
  await p.setViewportSize({ width: 390, height: 844 })
  await open('Transactions')
  await find('Incoming transfer credit')
  await fits()
  await scan()
  balance(A, '650.0000')
  balance(B, '150.0000')
  // Check the baseline before exercising additional edge cases.
  const counts = sql(
    'select (select count(*) from payments),(select count(*) from refunds),(select count(*) from wallet_transfers),(select count(*) from wallet_transactions)',
  )
  assert.equal(counts, '1|1|1|5')
  const ledger = sql(
    "select case when wallet_id='" +
      A +
      "' then 'A' else 'B' end,transaction_type,amount,resulting_balance,payment_id is not null,refund_id is not null,transfer_id is not null from wallet_transactions order by sequence_number",
  )
  assert.equal(
    ledger,
    [
      'A|CREDIT|1000.0000|1000.0000|f|f|f',
      'A|DEBIT|250.0000|750.0000|t|f|f',
      'A|CREDIT|50.0000|800.0000|f|t|f',
      'A|DEBIT|150.0000|650.0000|f|f|t',
      'B|CREDIT|150.0000|150.0000|f|f|t',
    ].join('\n'),
  )
  console.log('counts', counts, ledger)
  assert.equal(sql('select status from payments'), 'SUCCESS')
  assert.equal((await api(b, 'wallets/' + A)).status, 404)
  assert.equal((await api(b, 'payments/' + pid)).status, 404)
  for (const path of [
    'wallets/' + A + '/credit',
    'wallets/' + A + '/debit',
    'payments/' + pid + '/refunds',
    'wallets/' + A + '/transfers',
  ]) {
    const body = path.endsWith('transfers')
      ? { receiverWalletId: B, amount: 1 }
      : path.endsWith('refunds')
        ? { amount: 1 }
        : { amount: 1, currency: 'INR' }
    assert.equal((await api(b, path, JSON.stringify(body))).status, 404)
  }
  assert.equal(
    (
      await fetch(base + '/api/v1/payments/' + pid + '/process', {
        method: 'POST',
        headers: { 'X-API-Key': b },
        signal: AbortSignal.timeout(5000),
      })
    ).status,
    404,
  )
  for (const path of ['wallets', 'payments']) {
    const rows = await (await api(b, path)).json()
    assert.deepEqual(
      rows.items.map((row) => row.id),
      path === 'wallets' ? [B] : [],
    )
  }
  for (const path of [
    'wallets/' + A + '/transfers',
    'payments/' + pid + '/refunds',
    'payments/' + pid + '/refunds/' + rid,
    'wallets/' + A + '/transactions',
    'wallets/' + A + '/transfers/' + tid,
  ])
    assert.equal((await api(b, path)).status, 404)
  assert.equal((await api(c, 'wallets/' + B + '/transfers/' + tid)).status, 404)
  mark('main workflow, isolation complete')
  // A competing refund makes the open confirmation stale.
  await p.setViewportSize({ width: 1440, height: 900 })
  await sign(a)
  await nav('Refunds')
  await first()
  await click('Use full remaining amount')
  await click('Review refund')
  assert.equal((await api(a, 'payments/' + pid + '/refunds', '{"amount":25.0001}')).status, 201)
  await confirm()
  await find('Check eligibility')
  await click('Check records')
  await exact('INR 174.9999')
  await click('Use full remaining amount')
  assert.equal(await p.inputValue('[name=amount]'), '174.9999')
  await click('Review refund')
  const writesBefore = calls.filter((path) => path.startsWith('POST')).length
  await p.route('**/refunds/*', (r) => r.fulfill({ status: 500, json: {} }), { times: 1 })
  await confirm()
  await find('Refund completed.')
  await find('without repeating')
  await click('Refresh records')
  await find('Current wallet balance · INR 850.0000')
  await exact('FULLY REFUNDED')
  await exact('SUCCESS')
  balance(A, '850.0000')
  assert.equal(calls.filter((path) => path.startsWith('POST')).length, writesBefore + 1)
  assert.equal((await api(a, 'payments/' + pid + '/refunds', '{"amount":1}')).status, 409)
  mark('multiple partial and full remaining, refresh failure passed')
  const usd = await create('USD')
  const other = id()
  sql(
    "insert into wallets(id,merchant_id,currency,balance) values ('" + other + "',gen_random_uuid(),'USD',1)",
  )
  const overflow = id()
  sql(
    "insert into wallets(id,merchant_id,currency,balance) values ('" +
      overflow +
      "',gen_random_uuid(),'INR',999999999999999.9999)",
  )
  await open('Transfers')
  for (const [dest, code] of [
    [usd, 409],
    [other, 409],
    [overflow, 409],
    [id(), 404],
  ]) {
    await prepare(dest, '1')
    await p.getByRole('checkbox').check()
    const [resp] = await Promise.all([p.waitForResponse('**/transfers'), confirm()])
    assert.equal(resp.status(), code)
    if (code === 409) {
      await click('Check records')
      await find('INR 850.0000')
    } else await click('Cancel')
  }
  balance(A, '850.0000')
  assert.equal(
    (await api(a, 'wallets/' + A + '/transfers', '{"receiverWalletId":"' + B + '","amount":851}')).status,
    409,
  )
  assert.equal(
    (await api(a, 'wallets/' + A + '/transfers', '{"receiverWalletId":"' + A + '","amount":1}')).status,
    409,
  )
  mark('transfer conflicts and 404 passed')
  await open('Wallets')
  await fill('Withdraw simulated funds', '851')
  await confirm()
  await find('Insufficient funds')
  await click('Check records')
  await exact('INR 850.0000')
  await fill('Withdraw simulated funds', '1')
  await confirm()
  await exact('INR 849.0000')
  await fill('Add simulated funds', '999999999999150.9999')
  await confirm()
  await exact('INR 999999999999999.9999')
  await responsive()
  await nav('Dashboard')
  await find('Payments · 1 total')
  await scan()
  await responsive()
  await p.locator('.skip').focus()
  await p.keyboard.press('Enter')
  await p.waitForFunction(() => document.activeElement.id === 'main')
  mark('Five viewport sizes, focus, skip link and maximum balance passed')
  for (let i = 0; i < 15; i++)
    assert.equal((await api(a, 'wallets/' + A + '/debit', '{"currency":"INR","amount":1}')).status, 200)
  await open('Transactions')
  await find('23 total')
  await find('Manual debit')
  await click('Next')
  await find('Page 2')
  assert.equal(await p.locator('tbody tr').count(), 3)
  mark('maximum and ledger pagination passed')
  await open('Transfers')
  await find('1 total')
  pauseRedis(true)
  try {
    await prepare(B, '1')
    await p.getByRole('checkbox').check()
    await confirm()
    await find('required service')
    await click('Cancel')
  } finally {
    pauseRedis(false)
  }
  await click('Refresh')
  await find('1 total')
  exhaustQuota()
  await prepare(B, '1')
  await p.getByRole('checkbox').check()
  await confirm()
  await find('Request limit reached')
  await button('Confirm').waitFor()
  await click('Cancel')
  assert(responses.includes(503) && responses.includes(429))
  mark('503 and quota passed')

  await click('Refresh')
  await find('1 total')
  assert.equal(responses.at(-1), 200)
  let release, ready
  const delayed = new Promise((r) => (release = r)),
    reached = new Promise((r) => (ready = r))
  await p.route(
    '**/transfers',
    async (route) => {
      const res = await route.fetch()
      ready(res.status())
      await delayed
      await route.fulfill({ response: res }).catch(() => {})
    },
    { times: 1 },
  )
  await prepare(B, '1')
  await p.getByRole('checkbox').check()
  await confirm()
  assert.equal(await Promise.race([reached, delay(5000)]), 201)
  await p.locator('dialog[open]').getByText('Log out').click()
  await login(c)
  await find('No wallets yet')
  release()
  await nav('Transfers')
  await find('No matching records')
  assert(!(await p.getByText(B).count()))
  await nav('Refunds')
  await find('No matching records')
  await nav('Transactions')
  await find('No matching records')
  mark('pending logout passed')

  revoke(2)
  await nav('Wallets')
  await find('expired or was revoked')
  assert.equal(responses.at(-1), 401)
  const storage = await p.evaluate(async () => [
    localStorage.length,
    sessionStorage.length,
    (await indexedDB.databases()).length,
    document.cookie.length,
  ])
  assert.deepEqual(storage, [0, 0, 0, 0])
  assert.equal((await p.context().cookies()).length, 0)
  await p.addInitScript(() => {
    JSON.rawJSON = undefined
  })
  await p.reload()
  await find('lacks required')
  assert.equal(await p.locator('#merchant').count(), 0)
  console.log(new Set(calls).size, 'endpoint patterns', errors, 'unexpected console or security findings')
  assert.equal(new Set(calls).size, 16)
  assert.deepEqual(errors, [])
  assert.equal(issues.size, 0)
  return [...sessionIds]
}

withStack(async (stack) => {
  const browser = await chromium.launch({ channel: process.argv.includes('msedge') ? 'msedge' : 'chrome' })
  try {
    return await verify(browser, stack)
  } finally {
    await browser.close()
  }
}).catch((error) => {
  console.error(
    error.message.replace(/[a-f0-9]{64}/gi, '[redacted]').slice(0, 450),
    error.stack
      .split('\n')
      .filter((line) => line.includes('/qa/'))
      .at(0),
  )
  process.exitCode = 1
})
