// Run from the repository root with Node 22+. Only the generated project can be stopped.
import { execFileSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { readFileSync, writeFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { setTimeout as sleep } from 'node:timers/promises'
import assert from 'node:assert/strict'

const random = () => randomBytes(16).toString('hex')
const project = 'urlha' + random().slice(0, 10)
const dir = mkdtempSync(join(tmpdir(), project))
const file = join(dir, 'compose.yml')
const env = { ...process.env, ADMIN_EMAIL: '', ADMIN_PASSWORD: '', AUTH_COOKIE_SECURE: 'false' }
delete env.COMPOSE_PROFILES
for (const key of [
  'MYSQL_ROOT_PASSWORD',
  'MYSQL_APP_PASSWORD',
  'JWT_SECRET',
  'SHORT_CODE_SECRET',
  'REDIS_PASSWORD',
])
  env[key] = random() + random()
// Preserve the fixed Sentinel addresses within a separate subnet and use loopback-only random ports.
writeFileSync(
  file,
  readFileSync('docker-compose.yml', 'utf8')
    .replace(/    container_name: .+\r?\n/g, '')
    .replaceAll('172.30.250.', '172.29.247.')
    .replace('8081:8081', '127.0.0.1::8081')
    .replaceAll('    expose:', '    ports: ["127.0.0.1::8081"]\n    expose:'),
)
const docker = (...args) =>
  execFileSync('docker', args, {
    env,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
    timeout: 600000,
  }).trim()
const compose = (...args) =>
  docker('compose', '--project-directory', '.', '-p', project, '--env-file', file + '.env', '-f', file, ...args)
writeFileSync(file + '.env', '')
const ids = [1, 2, 3, 4, 5]
const apps = ids.map((i) => 'app' + i)
const routers = ids.map((i) => 'router' + i)
const members = ['db1', 'db2', 'db3']
const order = ['12345', '23451', '34512', '45123', '51234']
const container = (s) => project + '-' + s + '-1'
const exec = (s, ...args) => docker('exec', container(s), ...args)
const stopped = new Set()
const started = new Set()
let start, errors, writer, token, test, current
const links = new Map()
const clock = () => (Date.now() - start) / 1000
function reset(id) {
  started.add(id)
  test = id
  start = Date.now()
  errors = []
}
function stop(...names) {
  names.forEach((n) => stopped.add(n))
  docker('stop', '-t', '45', ...names.map(container))
  start = Date.now()
}
function restore(...names) {
  if (!names.length) return
  docker('start', ...names.map(container))
  names.forEach((n) => stopped.delete(n))
}
async function until(fn, seconds = 120) {
  const deadline = Date.now() + seconds * 1000
  do {
    if (await fn()) return
    await sleep(800)
  } while (Date.now() < deadline)
  throw Error('Timed out in ' + test + ' ' + current)
}
async function healthy(...names) {
  await until(() =>
    docker('inspect', '-f', '{{.State.Health.Status}}', ...names.map(container))
      .split(/\s+/)
      .every((s) => s === 'healthy'),
  )
}
function sql(query, db = writer, user = 'root') {
  const auth = user === 'root' ? ['-uroot'] : ['-h127.0.0.1', '--ssl-mode=REQUIRED', '-uurl_app']
  env.MYSQL_PWD = user === 'root' ? env.MYSQL_ROOT_PASSWORD : env.MYSQL_APP_PASSWORD
  return docker('exec', '-e', 'MYSQL_PWD', container(db), 'mysql', ...auth, '-BN', '-e', query)
}
async function election(n) {
  const seed = members.find((s) => !stopped.has(s))
  await until(() => {
    const rows = sql(
      "SELECT member_host,member_role FROM performance_schema.replication_group_members WHERE member_state='ONLINE'",
      seed,
    ).split(/\r?\n/)
    const primary = rows.filter((r) => r.endsWith('PRIMARY'))
    if (rows.length !== n || primary.length !== 1) return false
    writer = primary[0].split('\t')[0]
    return members.includes(writer) && sql('SELECT @@super_read_only') === '0'
  })
}
function observed(app) {
  // Linux shows remote IPv4 addresses as little-endian hex, including mapped
  // IPv6 entries. 192E is port 6446 and 01 means ESTABLISHED.
  const sockets = exec(app, 'cat', '/proc/net/tcp', '/proc/net/tcp6')
  const ips = new Set(
    [...sockets.matchAll(/([0-9A-F]{8}):192E 01/g)].map((m) =>
      Array.from(Buffer.from(m[1], 'hex')).reverse().join('.'),
    ),
  )
  const names = docker(
    'inspect',
    '-f',
    '{{.Config.Hostname}} {{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}',
    ...routers.map(container),
  )
  return names
    .split(/\r?\n/)
    .filter((line) => line.split(' ').some((ip) => ips.has(ip)))
    .map((line) => line.split(' ')[0])
    .join(',')
}
const ports = {}
async function request(app, path, body, method = body ? 'POST' : 'GET') {
  ports[app] ??= docker('port', container(app), '8081')
  return fetch('http://' + ports[app] + path, {
    method,
    redirect: 'manual',
    signal: AbortSignal.timeout(29000),
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: JSON.stringify(body),
  })
}
const api = '/api/v1/url'
const account = { email: random() + '@example.com', password: random() }
async function login() {
  token = undefined
  const r = await request('nginx', '/api/v1/auth/login', account)
  assert.equal(r.status, 200)
  token = (await r.json()).accessToken
  assert.ok(token)
}
function report(app, expected, actual, check, seconds = clock()) {
  const row = [
    test,
    app,
    [...stopped].join(',') || '-',
    expected,
    actual,
    writer,
    seconds.toFixed(2),
    errors.length,
    errors.join(',') || '-',
    check,
  ]
  console.log(row.join(' '))
}
async function exercise(app, expected, alias = 'Ha' + random().slice(0, 15)) {
  current = app
  const url = 'https://example.com/' + random()
  // Poll only reads. Never replay an ambiguous POST.
  await until(async () => {
    let r
    try {
      r = await request(app, api)
    } catch (e) {
      errors.push(e.name)
      return false
    }
    if (r.ok) return true
    errors.push(r.status)
    assert.ok(r.status >= 500)
    return false
  })
  const response = await request(app, api, { name: 'drill', url, customAlias: alias })
  assert.equal(response.status, 200)
  const { shortCode: code } = await response.json()
  assert.match(code, /^[A-Za-z0-9]+$/)
  if (alias) assert.equal(code, alias)
  assert.ok(!links.has(code))
  links.set(code, { url, deleted: 0 })
  assert.equal(
    exec('redis-primary', 'sh', '-c', 'REDISCLI_AUTH=$REDIS_PASSWORD redis-cli DEL "$1"', 'redis', code),
    '1',
  )
  const redirect = await request(app, '/' + code)
  assert.equal(redirect.status, 302)
  assert.equal(redirect.headers.get('location'), url)
  const seconds = clock()
  const actual = app === 'nginx' ? '-' : observed(app)
  if (app !== 'nginx') assert.match(actual, /^router[1-5](,router[1-5])*$/)
  if (expected) assert.equal(actual, expected)
  const id = sql(
    "SELECT id FROM url_db.urls WHERE short_code='" + code + "' AND long_url='" + url + "' AND deleted_at IS NULL",
  )
  assert.match(id, /^\d+$/)
  report(app, expected || 'any', actual, code, seconds)
  return { id, code }
}
async function compare() {
  const query =
    "SELECT short_code,long_url,deleted_at IS NOT NULL FROM url_db.urls JOIN url_db.users ON owner_id=users.id WHERE email='" +
    account.email +
    "'"
  const expected = [...links].map(([code, v]) => [code, v.url, v.deleted].join('\t')).sort()
  for (const db of members)
    await until(() => JSON.stringify(sql(query, db).split(/\r?\n/).sort()) === JSON.stringify(expected), 30)
}

async function freshPreferred(app) {
  // Check new physical connections only between drills, never during live recovery.
  await until(async () => {
    const kills = sql(
      "SELECT CONCAT('KILL ',id,';') FROM information_schema.processlist WHERE user='url_app' AND command='Sleep'",
    )
    try {
      if (kills) sql(kills)
    } catch (error) {
      // A socket can close between listing the sessions and KILL. Refresh the list.
      if (error.stderr?.includes('ERROR 1094 (HY000)')) return false
      throw error
    }
    await sleep(600)
    return (await request(app, api)).ok && observed(app) === app.replace('app', 'router')
  })
}
async function primaryFailure(combined) {
  const old = writer
  stop(old, ...(combined ? ['router1'] : []))
  await election(2)
  assert.notEqual(writer, old)
  if (combined) await exercise('app1', 'router2')
  else for (const app of apps) await exercise(app, null)
  if (combined || old === 'db1') {
    if (!combined) stop('router1')
    restore('router1')
    await healthy('router1')
    await freshPreferred('app1')
    await exercise('app1', 'router1')
  }
  if (combined) for (const app of apps.slice(1)) await exercise(app, null)
  restore(old)
  await healthy(old)
  await election(3)
  await compare()
}
function regressions() {
  const image = docker('build', '-q', '--target', 'builder', '.')
  const log = docker(
    'run',
    '--rm',
    '--network',
    project + '_url-shortener-internal',
    '-e',
    'MYSQL_APP_PASSWORD',
    '-e',
    'SHORT_CODE_SECRET',
    '-e',
    'REDIS_PASSWORD',
    '-e',
    'ZOOKEEPER_CONNECT_STRING=zookeeper1:2181',
    '-e',
    'SPRING_DATASOURCE_USERNAME=url_app',
    '-e',
    'SPRING_FLYWAY_ENABLED=false',
    '-e',
    'SPRING_JPA_HIBERNATE_DDL_AUTO=none',
    '-e',
    'SPRING_DATASOURCE_URL=jdbc:mysql://router1:6446/url_db?sslMode=REQUIRED',
    '--entrypoint',
    'bash',
    image,
    '-ec',
    'SPRING_DATASOURCE_PASSWORD=$MYSQL_APP_PASSWORD mvn test',
  )
  assert.match(log, /BUILD SUCCESS/)
  console.log(
    log
      .split('\n')
      .filter((l) => l.includes('Tests run:'))
      .at(-1),
  )
}
async function backup() {
  const target = container('restore')
  const image = docker('inspect', '-f', '{{.Image}}', container(writer))
  exec(
    writer,
    'bash',
    '-ec',
    'umask 077; MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysqldump -uroot --single-transaction --set-gtid-purged=OFF --no-tablespaces url_db >/tmp/links.sql',
  )
  docker(
    'run',
    '--name',
    target,
    '-d',
    '--network',
    'none',
    '-e',
    'MYSQL_ROOT_PASSWORD',
    '-e',
    'MYSQL_DATABASE=url_db',
    image,
  )
  try {
    await until(() => {
      try {
        return sql('SELECT 1', 'restore') === '1' && exec('restore', 'cat', '/proc/1/comm') === 'mysqld'
      } catch {
        return false
      }
    })
    docker('cp', container(writer) + ':/tmp/links.sql', join(dir, 'links.sql'))
    docker('cp', join(dir, 'links.sql'), target + ':/tmp/links.sql')
    exec('restore', 'bash', '-ec', 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot url_db </tmp/links.sql')
    const query = 'SELECT id,short_code,long_url,owner_id,deleted_at FROM url_db.urls ORDER BY id'
    assert.equal(sql(query, 'restore') === sql(query), true)
    console.log('PASS isolated logical restore')
  } finally {
    docker('rm', '-fv', target)
  }
}
async function allRoutersDown() {
  current = 'app1'
  reset('HA-09')
  stop(...routers)
  const result = await request('app1', api, {
    name: 'outage',
    url: 'https://example.com/outage',
    customAlias: 'OutageProbe',
  })
  errors.push(result.status)
  assert.equal(result.status, 503)
  assert.ok(clock() < 29)
  assert.equal(sql("SELECT COUNT(*) FROM url_db.urls WHERE short_code='OutageProbe'"), '0')
  report('app1', 'none', 'none', 'bounded')
  restore('router5')
  reset('HA-09')
  for (const app of apps) await exercise(app, 'router5')
  restore(...stopped)
  await healthy(...routers)
}
async function run() {
  console.log('Disposable project', project)
  console.log('ID app stopped expected actual primary seconds failures errors data')
  reset('HA-01')
  compose('config', '--quiet')
  compose('up', '-d', '--wait', ...members)
  compose('run', '--rm', 'cluster', 'init')
  compose('up', '-d', '--wait', ...routers, 'sentinel-3', 'zookeeper1')
  compose('run', '--rm', '--build', 'migrate')
  compose('up', '-d', '--build', '--wait')
  await election(3)
  compose('run', '--rm', 'cluster', 'status')
  const registered = await request('nginx', '/api/v1/auth/register', { ...account, displayName: 'HA test' })
  assert.equal(registered.status, 201)
  await login()
  await exercise('nginx', null, null)
  compose('run', '--rm', 'cluster', 'init')
  compose('run', '--rm', 'migrate')
  await compare()
  assert.equal(sql('SELECT COUNT(DISTINCT router_id) FROM mysql_innodb_cluster_metadata.routers'), '5')
  for (const router of routers) {
    const tls = exec(
      router,
      'grep',
      '-E',
      '^(client|server)_ssl_mode=REQUIRED$',
      '/router/instance/mysqlrouter.conf',
    )
    assert.equal(tls.split(/\r?\n/).length, 2)
  }
  const encrypted =
    "SELECT COUNT(*) FROM performance_schema.threads t JOIN performance_schema.status_by_thread s USING(thread_id) WHERE t.processlist_user='url_app' AND s.variable_name='Ssl_cipher' AND s.variable_value<>''"
  await until(() => Number(sql(encrypted)) === 50)
  assert.equal(
    sql(
      "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='url_db' AND engine='InnoDB' AND table_name IN (SELECT table_name FROM information_schema.statistics WHERE table_schema='url_db' AND index_name='PRIMARY')",
    ),
    '4',
  )
  assert.equal(
    sql(
      "SELECT collation_name FROM information_schema.columns WHERE table_schema='url_db' AND column_name='short_code'",
    ),
    'utf8mb4_0900_as_cs',
  )
  reset('HA-02')
  for (const i of ids) await exercise('app' + i, 'router' + i)
  await compare()
  reset('HA-03')
  const secondaries = members.filter((db) => db !== writer)
  for (const db of secondaries)
    assert.throws(() => sql('UPDATE url_db.urls SET name=name LIMIT 1', db, 'app'), /ERROR 1290/)
  stop(secondaries[0])
  const { id, code } = await exercise('app2', 'router2')
  assert.ok((await request('app2', api + '/delete/' + id, undefined, 'DELETE')).ok)
  links.get(code).deleted = 1
  restore(secondaries[0])
  await healthy(secondaries[0])
  await election(3)
  await compare()
  await allRoutersDown()
  reset('HA-04')
  await primaryFailure(false)
  const stable = writer
  for (const depth of [1, 4]) {
    await login()
    for (const i of ids) {
      await healthy(...routers)
      const app = 'app' + i
      await freshPreferred(app)
      for (let j = 0; j < depth; j++) {
        reset(depth === 1 ? 'HA-05' : 'HA-06')
        stop('router' + order[i - 1][j])
        await exercise(app, 'router' + order[i - 1][j + 1])
        await election(3)
        assert.equal(writer, stable)
      }
      restore(...stopped)
    }
  }
  reset('HA-07')
  await healthy(...routers)
  await login()
  stop('app1', 'router1')
  restore('app1')
  await healthy('app1')
  delete ports.app1
  await exercise('app1', 'router2')
  restore('router1')
  await healthy('router1')
  await freshPreferred('app1')
  await exercise('app1', 'router1')
  reset('HA-08')
  await primaryFailure(true)
  reset('HA-10')
  for (const db of members) {
    stop(db)
    restore(db)
    await healthy(db)
    await election(3)
  }
  // Measure full capacity separately from live recovery. Idle slots may retain
  // stale sessions until borrowed, so start fresh pools with one Router.
  stop(...routers.slice(0, 4))
  docker('restart', ...apps.map(container))
  await healthy(...apps)
  for (const app of apps) delete ports[app]
  await until(() => Number(sql(encrypted)) === 50, 180)
  for (const app of apps) assert.equal(observed(app), 'router5')
  console.log('PASS 50 encrypted app sessions on router5')
  restore(...stopped)
  await healthy(...routers)
  await login()
  assert.equal((await request('app3', '/' + code)).status, 404)
  assert.ok((await request('app3', api + '/restore/' + id, {})).ok)
  links.get(code).deleted = 0
  assert.equal((await request('app3', '/' + code)).headers.get('location'), links.get(code).url)
  await exercise('nginx', null)
  await compare()
  await backup()
  regressions()
  console.log('PASS', links.size, 'acknowledged mappings on all three members')
}
try {
  await run()
} catch (e) {
  console.error(test, current, 'FAILED', [...stopped].join(','), errors, e.message.slice(0, 600))
  for (let i = 1; i <= 10; i++) {
    const id = 'HA-' + String(i).padStart(2, '0')
    if (!started.has(id)) console.log(id, 'UNTESTED')
  }
  process.exitCode = 1
} finally {
  try {
    restore(...stopped)
  } finally {
    compose('down', '-v')
    rmSync(dir, { recursive: true })
  }
}
