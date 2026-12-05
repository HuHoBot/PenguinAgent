import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { test } from 'node:test';
import worker, { handleRequest, normalizeBaseUrl } from '../src/worker.js';
import { onRequest as pagesOnRequest } from '../functions/[[path]].js';

// Test-only secret is generated at runtime; no reusable credential is checked in.
const ADMIN_TOKEN = Array.from(crypto.getRandomValues(new Uint8Array(32)),
  (byte) => byte.toString(16).padStart(2, '0')).join('');
const T0 = Date.UTC(2026, 0, 1);
const MIGRATION = readFileSync(new URL('../migrations/0001_initial.sql', import.meta.url), 'utf8');

// Real SQLite runs the actual D1 migration and the Worker's real SQL, including
// uniqueness, atomic conditional updates, counter upserts, and bounded LIMITs.
function setup(token = ADMIN_TOKEN) {
  const sqlite = new DatabaseSync(':memory:');
  sqlite.exec(MIGRATION);
  const db = {
    prepare(sql) {
      const statement = sqlite.prepare(sql);
      return {
        bind(...parameters) {
          return {
            async run() {
              const { changes } = statement.run(...parameters);
              return { success: true, meta: { changes: Number(changes) } };
            },
            async all() {
              return { success: true, results: statement.all(...parameters) };
            },
          };
        },
      };
    },
  };
  return { sqlite, env: { DB: db, ADMIN_TOKEN: token } };
}

async function call(env, path, { method = 'GET', body, token, ip = '203.0.113.42', at = T0, headers = {} } = {}) {
  const request = new Request(`https://discovery.example.org${path}`, {
    method,
    headers: {
      ...(ip === null ? {} : { 'CF-Connecting-IP': ip }),
      ...(token === undefined ? {} : { Authorization: `Bearer ${token}` }),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...headers,
    },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  const response = await handleRequest(request, env, () => at);
  return { status: response.status, body: await response.json(), response };
}

function addNode(sqlite, { status = 'approved', index = 1 } = {}) {
  const id = crypto.randomUUID();
  const baseUrl = `https://mirror${index}.volunteer.org`;
  sqlite.prepare(`
    INSERT INTO nodes (id, base_url, status, created_at, approved_at, verification_note)
    VALUES (?, ?, ?, ?, ?, ?)
  `).run(id, baseUrl, status, T0, status === 'approved' ? T0 : null,
    status === 'approved' ? 'Independently verified by test operator' : null);
  return { id, baseUrl };
}

test('Cloudflare fetch context cannot override the clock or empty discovery envelope', async () => {
  const { env, sqlite } = setup();
  try {
    const request = new Request('https://discovery.example.org/v1/discovery', {
      headers: { 'CF-Connecting-IP': '203.0.113.2' },
    });
    // Cloudflare passes an ExecutionContext as the third fetch argument. It must
    // never be mistaken for the injected test clock accepted by handleRequest.
    const context = { waitUntil() {}, passThroughOnException() {} };
    const response = await worker.fetch(request, env, context);
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { schema: 1, mirrors: [] });
    assert.equal(response.headers.get('cache-control'), 'no-store');
  } finally { sqlite.close(); }
});

test('public registration does not exist, cannot create a pending row, and cannot self-approve', async () => {
  const { env, sqlite } = setup();
  try {
    const attempt = await call(env, '/v1/nodes/register', {
      method: 'POST', body: { baseUrl: 'https://mirror.volunteer.org', approved: true },
    });
    assert.equal(attempt.status, 404);
    assert.equal((await call(env, '/v1/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN, body: { baseUrl: 'https://mirror.volunteer.org' },
    })).status, 404);
    assert.equal(sqlite.prepare('SELECT COUNT(*) AS n FROM nodes').get().n, 0);
    const forgedApprove = await call(env, `/v1/admin/nodes/${crypto.randomUUID()}/approve`, {
      method: 'POST', body: { outOfBandOwnershipVerified: true, verificationNote: 'Volunteer says they own it, no operator check' },
    });
    assert.equal(forgedApprove.status, 401);
    assert.deepEqual((await call(env, '/v1/discovery')).body, { schema: 1, mirrors: [] });
  } finally { sqlite.close(); }
});

test('admin pending, explicit out-of-band approval, exact discovery shape, and revoke', async () => {
  const { env, sqlite } = setup();
  try {
    const registered = await call(env, '/v1/admin/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN, body: { baseUrl: 'https://MIRROR.volunteer.org' },
    });
    assert.equal(registered.status, 201);
    const { id } = registered.body;
    assert.equal(registered.body.baseUrl, 'https://mirror.volunteer.org');
    assert.equal(registered.body.status, 'pending');
    assert.deepEqual((await call(env, '/v1/discovery')).body.mirrors, []);
    const pending = await call(env, '/v1/admin/nodes', { token: ADMIN_TOKEN });
    assert.equal(pending.body.nodes[0].status, 'pending');
    assert.equal(pending.body.nodes[0].id, id);
    const missingFlag = await call(env, `/v1/admin/nodes/${id}/approve`, {
      method: 'POST', token: ADMIN_TOKEN, body: { verificationNote: 'I independently verified the DNS TXT challenge' },
    });
    assert.equal(missingFlag.status, 400);
    const shortNote = await call(env, `/v1/admin/nodes/${id}/approve`, {
      method: 'POST', token: ADMIN_TOKEN,
      body: { outOfBandOwnershipVerified: true, verificationNote: 'yes' },
    });
    assert.equal(shortNote.status, 400);
    assert.deepEqual((await call(env, '/v1/discovery')).body.mirrors, []);
    const approved = await call(env, `/v1/admin/nodes/${id}/approve`, {
      method: 'POST', token: ADMIN_TOKEN,
      body: { outOfBandOwnershipVerified: true, verificationNote: 'Independently checked fresh DNS TXT and public HTTPS' },
    });
    assert.deepEqual([approved.status, approved.body], [200, { id, status: 'approved' }]);
    const discovery = await call(env, '/v1/discovery');
    assert.deepEqual(discovery.body, {
      schema: 1, mirrors: [{ id, baseUrl: 'https://mirror.volunteer.org' }],
    });
    assert.deepEqual(Object.keys(discovery.body), ['schema', 'mirrors']);
    assert.deepEqual(Object.keys(discovery.body.mirrors[0]), ['id', 'baseUrl']);
    assert.equal(sqlite.prepare('SELECT verification_note FROM nodes WHERE id = ?').get(id).verification_note,
      'Independently checked fresh DNS TXT and public HTTPS');
    assert.equal((await call(env, `/v1/admin/nodes/${id}/revoke`, {
      method: 'POST', token: ADMIN_TOKEN, body: { ignore: true },
    })).status, 400);
    const revoked = await call(env, `/v1/admin/nodes/${id}/revoke`, {
      method: 'POST', token: ADMIN_TOKEN,
    });
    assert.deepEqual([revoked.status, revoked.body], [200, { id, status: 'revoked' }]);
    assert.deepEqual((await call(env, '/v1/discovery')).body.mirrors, []);
    assert.equal((await call(env, `/v1/admin/nodes/${id}/approve`, {
      method: 'POST', token: ADMIN_TOKEN,
      body: { outOfBandOwnershipVerified: true, verificationNote: 'Stale, independently checked fresh DNS TXT and HTTPS' },
    })).status, 409);
    assert.equal((await call(env, '/v1/admin/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN, body: { baseUrl: 'https://mirror.volunteer.org' },
    })).status, 409);
  } finally { sqlite.close(); }
});

test('base URLs reject IP/private/local, userinfo, non-origin URL, IDN, rebinding helpers', async () => {
  for (const url of [
    'http://mirror.volunteer.org', 'https://localhost', 'https://node.localhost',
    'https://node.internal', 'https://node.home.arpa', 'https://node.local',
    'https://node.private', 'https://node.test', 'https://node.onion',
    'https://127.0.0.1', 'https://10.0.0.1', 'https://192.168.1.1',
    'https://[::1]', 'https://[fc00::1]', 'https://0x7f000001',
    'https://node', 'https://evil..org', 'https://-evil.org',
    'https://user@mirror.volunteer.org', 'https://user:pass@mirror.volunteer.org',
    'https://mirror.volunteer.org:443', 'https://mirror.volunteer.org:8443',
    'https://mirror.volunteer.org/', 'https://mirror.volunteer.org/v1/blob',
    'https://mirror.volunteer.org?x=1', 'https://mirror.volunteer.org#fragment',
    'https://☃.volunteer.org', 'https://127.0.0.1.nip.io',
    'https://anything.localtest.me', 'https://mirror.volunteer.org.',
    'https://mirror.volunteer.org%2f@public.org',
  ]) assert.equal(normalizeBaseUrl(url), null, url);
  assert.equal(normalizeBaseUrl('https://NODE.Volunteer.ORG'), 'https://node.volunteer.org');
  const { env, sqlite } = setup();
  try {
    const invalid = await call(env, '/v1/admin/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN, body: { baseUrl: 'https://127.0.0.1' },
    });
    assert.equal(invalid.status, 400);
    assert.equal(sqlite.prepare('SELECT COUNT(*) AS n FROM nodes').get().n, 0);
  } finally { sqlite.close(); }
});

test('no missing, placeholder, repeated, or incorrect admin secret grants access', async () => {
  for (const secret of [undefined, 'changeme', 'x'.repeat(64), ADMIN_TOKEN]) {
    const { env, sqlite } = setup(secret);
    if (secret === undefined) delete env.ADMIN_TOKEN;
    try {
      const response = await call(env, '/v1/admin/nodes/register', {
        method: 'POST', token: `${ADMIN_TOKEN.slice(0, -1)}${ADMIN_TOKEN.endsWith('0') ? '1' : '0'}`,
        body: { baseUrl: 'https://mirror.volunteer.org' },
      });
      assert.equal(response.status, secret === ADMIN_TOKEN ? 401 : 503);
      assert.equal(sqlite.prepare('SELECT COUNT(*) AS n FROM nodes').get().n, 0);
    } finally { sqlite.close(); }
  }
});

test('capacity checks are bounded and fail closed on overfull/corrupt D1 data', async () => {
  const { env, sqlite } = setup();
  try {
    for (let i = 1; i <= 32; i++) addNode(sqlite, { index: i });
    const full = await call(env, '/v1/discovery');
    assert.equal(full.status, 200);
    assert.equal(full.body.mirrors.length, 32);
    const pending = addNode(sqlite, { status: 'pending', index: 33 });
    const approval = await call(env, `/v1/admin/nodes/${pending.id}/approve`, {
      method: 'POST', token: ADMIN_TOKEN,
      body: { outOfBandOwnershipVerified: true, verificationNote: 'Fresh independent DNS and HTTPS ownership check' },
    });
    assert.equal(approval.status, 409);
    assert.equal(sqlite.prepare("SELECT status FROM nodes WHERE id = ?").get(pending.id).status, 'pending');
    addNode(sqlite, { index: 34 });
    assert.equal((await call(env, '/v1/discovery')).status, 503);
    assert.equal((await call(env, '/v1/admin/nodes', { token: ADMIN_TOKEN })).body.nodes.length, 34);
  } finally { sqlite.close(); }
});

test('pending capacity, extra JSON properties, and oversized payloads fail closed', async () => {
  const { env, sqlite } = setup();
  try {
    for (let i = 1; i <= 100; i++) addNode(sqlite, { status: 'pending', index: i });
    assert.equal((await call(env, '/v1/admin/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN, body: { baseUrl: 'https://mirror101.volunteer.org' },
    })).status, 409);
    assert.equal((await call(env, '/v1/admin/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN,
      body: { baseUrl: 'https://mirror101.volunteer.org', approved: true },
    })).status, 400);
    assert.equal((await call(env, '/v1/admin/nodes/register', {
      method: 'POST', token: ADMIN_TOKEN, body: { baseUrl: 'x'.repeat(2000) },
    })).status, 413);
  } finally { sqlite.close(); }
});

test('IP-based rate limits, untrusted headers, D1 failure and absent DB all fail closed', async () => {
  const { env, sqlite } = setup();
  try {
    for (let i = 0; i < 120; i++) assert.equal((await call(env, '/v1/discovery')).status, 200);
    assert.equal((await call(env, '/v1/discovery')).status, 429);
    assert.equal(sqlite.prepare('SELECT key FROM rate_limits').get().key.includes('203.0.113.42'), false);
    assert.equal((await call(env, '/v1/discovery', { at: T0 + 60_000 })).status, 200);
    assert.equal((await call(env, '/v1/discovery', {
      ip: null, headers: { 'X-Forwarded-For': '203.0.113.1' },
    })).status, 503);
    assert.equal((await call({ DB: { prepare: () => { throw Error('offline'); } } }, '/v1/discovery')).status, 503);
    assert.equal((await call({}, '/v1/discovery')).status, 503);
  } finally { sqlite.close(); }
});

test('Pages catch-all adapter delegates discovery without adding trust fields', async () => {
  const { env, sqlite } = setup();
  try {
    const request = new Request('https://directory.example.org/v1/discovery', {
      headers: { 'CF-Connecting-IP': '203.0.113.44' },
    });
    const response = await pagesOnRequest({ request, env });
    assert.equal(response.status, 200);
    assert.deepEqual(await response.json(), { schema: 1, mirrors: [] });
  } finally { sqlite.close(); }
});
