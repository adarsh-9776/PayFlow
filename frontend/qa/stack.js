import assert from 'node:assert/strict'
import { execFileSync, spawn, spawnSync } from 'node:child_process'
import { createHash, pbkdf2Sync, randomBytes, randomUUID } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { setTimeout as delay } from 'node:timers/promises'
import { createServer } from 'vite'

const secret = () => randomBytes(32).toString('hex')
const jar = '../payment-service/target/payment-service-0.0.1-SNAPSHOT.jar'

async function waitFor(check, description) {
  const deadline = Date.now() + 60000
  while (Date.now() < deadline) {
    if (await check()) return
    await delay(500)
  }
  throw new Error('Timeout waiting for ' + description)
}

// Only containers started here are eligible for cleanup. All database data is temporary.
export async function withStack(run) {
  // The isolated Compose launcher owns these containers and their cleanup.
  const stack = process.argv.includes('--compose') ? JSON.parse(readFileSync(0, 'utf8')) : null
  const postgres = stack?.postgres ?? 'pf-qa-' + randomUUID()
  const redis = stack?.redis ?? 'pf-qa-' + randomUUID()
  const containers = []
  const dbPassword = secret()
  const redisPassword = secret()
  const monitoringToken = secret()
  const merchants = [secret(), secret(), secret()]
  const passwords = merchants.map(secret)
  const secrets = [...passwords, ...merchants, dbPassword, redisPassword, monitoringToken]
  const exposed = (text) => secrets.some((value) => text.includes(value))
  let java, vite
  let log = ''

  function docker(...args) {
    return execFileSync('docker', args, {
      timeout: args[0] === 'run' ? 60000 : 10000,
      encoding: 'utf8',
      windowsHide: true,
      stdio: ['pipe', 'pipe', 'pipe'],
      env: { ...process.env, POSTGRES_PASSWORD: dbPassword, REDIS_PASSWORD: redisPassword },
    }).trim()
  }

  function start(name, port, memory, ...args) {
    docker('run', '--rm', '-d', '--name', name, '--memory', memory, '-p', '127.0.0.1::' + port, ...args)
    containers.push(name)
    const address = docker('port', name, String(port))
    assert.match(address, /^127\.0\.0\.1:\d+$/)
    return address.split(':')[1]
  }

  function sql(query) {
    const user = stack ? 'smoke' : 'postgres'
    const result = spawnSync('docker', [
      'exec', '-i', postgres, 'psql', '-XqAt', '-U', user, '-d', 'payment_service', '-v', 'ON_ERROR_STOP=1',
    ], { input: query, encoding: 'utf8', timeout: 10000, windowsHide: true })
    if (result.status !== 0) throw new Error('Isolated database operation failed.')
    return result.stdout.trim().replaceAll('\r', '')
  }

  function revoke(index) {
    sql("UPDATE merchant_accounts SET enabled=false WHERE username='qa-" + index + "'")
  }

  function digest(index) {
    return createHash('sha256').update(merchants[index]).digest('hex')
  }

  // Exit handlers must be synchronous. Never stop resources selected by a shared prefix.
  function stopServices() {
    try {
      if (java?.pid && java.exitCode === null && !java.killed) {
        if (!java.kill()) process.exitCode = 1
      }
    } catch {
      console.error('Check temporary Java process', java.pid)
      process.exitCode = 1
    }
    for (const name of containers.splice(0).reverse()) {
      try {
        docker('stop', '-t', '5', name)
      } catch {
        console.error('Check temporary container', name)
        process.exitCode = 1
      }
    }
  }

  const interrupt = () => process.exit(130)
  process.once('SIGINT', interrupt)
  process.once('SIGTERM', interrupt)
  process.once('exit', stopServices)
  const deadline = setTimeout(() => {
    console.error('Browser verification exceeded five minutes.')
    process.exit(1)
  }, 300000)

  async function startLocal() {
    assert(existsSync(jar), 'Build the backend with the Maven Wrapper first.')
    const dbPort = start(
      postgres,
      5432,
      '200m',
      '--tmpfs',
      '/var/lib/postgresql/data',
      '-e',
      'POSTGRES_PASSWORD',
      '-e',
      'POSTGRES_DB=payment_service',
      'postgres:17.12',
      '-c',
      'shared_buffers=24MB',
    )
    const redisPort = start(
      redis,
      6379,
      '64m',
      '--tmpfs',
      '/data',
      '-e',
      'REDIS_PASSWORD',
      'redis:8.2.3-alpine',
      'sh',
      '-c',
      'exec redis-server --requirepass "$REDIS_PASSWORD" --save ""',
    )
    await waitFor(() => {
      try {
        docker('exec', postgres, 'pg_isready', '-h', '127.0.0.1')
        return true
      } catch {
        return false
      }
    }, 'temporary PostgreSQL')

    // Do not inherit Spring overrides, user credentials or development service addresses.
    const env = {}
    for (const key of ['PATH', 'JAVA_HOME', 'SystemRoot', 'TEMP', 'TMP', 'HOME', 'USERPROFILE']) {
      if (process.env[key]) env[key] = process.env[key]
    }
    java = spawn('java', ['-Xmx224m', '-XX:ActiveProcessorCount=2', '-jar', jar], {
      windowsHide: true,
      env: {
        ...env,
        SERVER_PORT: '0',
        PAYFLOW_BROWSER_ORIGIN: 'http://127.0.0.1:15173',
        SERVER_ADDRESS: '127.0.0.1',
        SPRING_CONFIG_LOCATION: 'classpath:/application.properties',
        PAYFLOW_DB_PORT: dbPort,
        PAYFLOW_DB_USER: 'postgres',
        PAYFLOW_DB_PASSWORD: dbPassword,
        PAYFLOW_REDIS_PORT: redisPort,
        PAYFLOW_REDIS_PASSWORD: redisPassword,
        PAYFLOW_MONITORING_TOKEN: monitoringToken,
        PAYFLOW_EVENTS_ENABLED: 'false',
        PAYFLOW_RATE_LIMIT: '150',
        PAYFLOW_RATE_WINDOW_SECONDS: '60',
      },
    })
    let failed = false
    java.on('error', () => {
      failed = true
    })
    for (const stream of [java.stdout, java.stderr])
      stream.on('data', (chunk) => {
        log += chunk
      })
    await waitFor(() => {
      assert(!failed && java.exitCode === null, 'Temporary backend startup failed')
      return /Tomcat started on port \d+/.test(log)
    }, 'Java server')
    const target = 'http://127.0.0.1:' + log.match(/Tomcat started on port (\d+)/)[1]
    await waitFor(async () => {
      const response = await fetch(target + '/actuator/health', { signal: AbortSignal.timeout(3000) })
      return response.ok
    }, 'application health')
    process.env.PAYFLOW_API_TARGET = target
    vite = await createServer({ logLevel: 'silent', server: { port: 15173 } })
    assert.equal(vite.config.server.proxy['/api/v1/'].target, target)
    await vite.listen()
    return 'http://127.0.0.1:' + vite.httpServer.address().port
  }

  try {
    if (stack) {
      assert.match(stack.project, /^pf114-[a-f0-9]{12}$/)
      for (const [service, container] of Object.entries({
        postgres, redis, frontend: stack.frontend, 'payment-service': stack['payment-service'],
      })) {
        assert.match(container, /^[a-f0-9]{12,64}$/)
        assert.equal(docker('ps', '--no-trunc', '-q', '--filter', 'label=com.docker.compose.project=' + stack.project,
          '--filter', 'label=com.docker.compose.service=' + service), container)
      }
      assert.equal(docker('port', stack.frontend, '8080'), '127.0.0.1:28080')
      assert.equal(sql('SELECT count(*) FROM merchant_api_keys'), '0')
    }
    const origin = stack ? 'http://127.0.0.1:28080' : await startLocal()
    const ids = merchants.map(() => randomUUID())
    ids.forEach((id, i) => sql("INSERT INTO merchant_api_keys VALUES ('" + id + "','" + digest(i) + "')"))
    ids.forEach((id, i) => {
      const salt = randomBytes(16)
      const hash = salt.toString('hex') + pbkdf2Sync(passwords[i], salt, 600000, 32, 'sha256').toString('hex')
      sql("INSERT INTO merchant_accounts(merchant_id,username,password_hash) VALUES ('" +
        id + "','qa-" + i + "','" + hash + "')")
    })
    const pauseRedis = (paused) => docker(paused ? 'pause' : 'unpause', redis)
    const exhaustQuota = () =>
      docker(
        'exec',
        redis,
        'sh',
        '-c',
        'REDISCLI_AUTH="${REDISCLI_AUTH:-$REDIS_PASSWORD}" redis-cli set payflow:rate:v1:' + ids[0] + ' 150 EX 4',
      )
    const cookies = await run({ origin, merchants, passwords, sql, revoke, exposed, pauseRedis, exhaustQuota })
    for (const cookie of cookies || []) secrets.push(cookie, Buffer.from(cookie, 'base64').toString())
    if (stack) {
      for (const container of [stack.frontend, stack['payment-service']]) {
        const output = spawnSync('docker', ['logs', container], { encoding: 'utf8', timeout: 10000 })
        assert.equal(output.status, 0)
        assert(!exposed(output.stdout + output.stderr), 'Credential appeared in container logs')
      }
    }
    assert(!exposed(log), 'Credential appeared in server output')
  } finally {
    try {
      await vite?.close()
    } finally {
      clearTimeout(deadline)
      process.off('SIGINT', interrupt)
      process.off('SIGTERM', interrupt)
      process.off('exit', stopServices)
      stopServices()
    }
  }
}
