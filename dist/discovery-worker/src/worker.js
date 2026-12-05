// Standalone Cloudflare Worker/Pages Function handler. No dependency on the app or blob node.
const MAX_MIRRORS = 32;
const MAX_PENDING = 100;
const MAX_BODY_BYTES = 1024;
const PUBLIC_REQUESTS_PER_MINUTE = 120;
const ADMIN_REQUESTS_PER_MINUTE = 20;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;
const PRIVATE_TLDS = new Set([
  'localhost', 'local', 'localdomain', 'internal', 'lan', 'home', 'corp',
  'intranet', 'private', 'test', 'invalid', 'example', 'arpa', 'onion',
]);
const REBINDING_DOMAINS = [
  'nip.io', 'sslip.io', 'xip.io', 'localtest.me', 'lvh.me', 'localhost.direct',
];
const encoder = new TextEncoder();

function json(value, status = 200) {
  return new Response(JSON.stringify(value), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff',
    },
  });
}

function error(status, message) {
  return json({ error: message }, status);
}

// Only canonical HTTPS origins with public-looking DNS names are accepted. DNS can
// subsequently change: an operator MUST check actual DNS/ownership out of band.
export function normalizeBaseUrl(value) {
  if (typeof value !== 'string' || value.length > 261) return null;
  const match = /^https:\/\/([a-zA-Z0-9.-]+)$/.exec(value);
  if (!match) return null; // No userinfo, IP literals, port, path, query or fragment.
  const host = match[1].toLowerCase();
  if (host.length > 253) return null;
  const labels = host.split('.');
  if (labels.length < 2 || labels.some((label) => !LABEL.test(label))) return null;
  const tld = labels.at(-1);
  if (!/^[a-z]{2,63}$/.test(tld) || PRIVATE_TLDS.has(tld)) return null;
  if (labels.some((label) => ['localhost', 'local', 'internal', 'private', 'loopback'].includes(label))) return null;
  if (REBINDING_DOMAINS.some((domain) => host === domain || host.endsWith(`.${domain}`))) return null;
  // In particular, numeric IPv4, alternate numeric IPv4, bracketed IPv6 and
  // single-label intranet names cannot pass the label/TLD/origin checks above.
  return `https://${host}`;
}

function isUuid(id) {
  return typeof id === 'string' && UUID.test(id);
}

async function hashBytes(text) {
  return new Uint8Array(await crypto.subtle.digest('SHA-256', encoder.encode(text)));
}

// Both sides are SHA-256 digests of a fixed length; comparison never exits early.
// An absent/invalid configured secret fails closed, not to a known default token.
async function adminAuthorized(request, env) {
  const secret = env.ADMIN_TOKEN;
  if (typeof secret !== 'string' || !/^[A-Za-z0-9_-]{43,128}$/.test(secret) ||
      /^(.)\1+$/.test(secret) || /^(?:changeme|replace|default|password)/i.test(secret)) {
    return { configured: false, authorized: false };
  }
  const header = request.headers.get('Authorization') || '';
  const candidate = header.startsWith('Bearer ') && header.length <= 160 ? header.slice(7) : '';
  const [expected, received] = await Promise.all([hashBytes(secret), hashBytes(candidate)]);
  let difference = 0;
  for (let i = 0; i < expected.length; i++) difference |= expected[i] ^ received[i];
  return { configured: true, authorized: difference === 0 };
}

function clientIp(request) {
  // Only use the Cloudflare-supplied connecting IP, never X-Forwarded-For.
  const ip = request.headers.get('CF-Connecting-IP');
  return ip && ip.length <= 64 && /^[0-9a-fA-F:.]+$/.test(ip) ? ip.toLowerCase() : null;
}

async function rateLimit(db, request, kind, limit, now) {
  const ip = clientIp(request);
  if (!ip) return 'unavailable'; // No trustworthy IP => no bypass of the limiter.
  const digest = await hashBytes(ip);
  const key = `${kind}:${Array.from(digest, (b) => b.toString(16).padStart(2, '0')).join('')}`;
  const windowId = Math.floor(now / 60_000);
  // One atomic statement per request: concurrency cannot overrun this counter.
  let result;
  try {
    result = await db.prepare(`
      INSERT INTO rate_limits (key, window_id, hits) VALUES (?, ?, 1)
      ON CONFLICT(key) DO UPDATE SET
        window_id = excluded.window_id,
        hits = CASE WHEN rate_limits.window_id = excluded.window_id
                    THEN rate_limits.hits + 1 ELSE 1 END
      WHERE rate_limits.window_id != excluded.window_id OR rate_limits.hits < ?
    `).bind(key, windowId, limit).run();
  } catch {
    console.error('discovery-worker: rate counter query failed');
    return 'unavailable';
  }
  if (!result?.success || typeof result.meta?.changes !== 'number') {
    console.error('discovery-worker: rate counter metadata unavailable');
    return 'unavailable';
  }
  if (result.meta.changes === 0) return 'limited';
  // Fixed maximum of eight stale records per allowed request; no unbounded scan
  // result or bulk deletion. The index supports this lookup.
  let cleaned;
  try {
    cleaned = await db.prepare(`
      DELETE FROM rate_limits WHERE key IN (
        SELECT key FROM rate_limits WHERE window_id < ?
        ORDER BY window_id, key LIMIT 8
      )
    `).bind(windowId - 2).run();
  } catch {
    console.error('discovery-worker: rate cleanup query failed');
    return 'unavailable';
  }
  if (!cleaned?.success) console.error('discovery-worker: rate cleanup metadata unavailable');
  return cleaned?.success ? 'allowed' : 'unavailable';
}

async function readJsonObject(request, expectedFields) {
  if (!/^application\/json(?:\s*;\s*charset=utf-8)?$/i.test(request.headers.get('Content-Type') || '')) {
    return { problem: error(415, 'application/json required') };
  }
  const contentLength = request.headers.get('Content-Length');
  if (contentLength !== null && Number(contentLength) > MAX_BODY_BYTES) {
    return { problem: error(413, 'request too large') };
  }
  const reader = request.body?.getReader();
  if (!reader) return { problem: error(400, 'JSON object required') };
  let length = 0;
  const chunks = [];
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      length += value.byteLength;
      if (length > MAX_BODY_BYTES || chunks.length >= 64) {
        await reader.cancel();
        return { problem: error(413, 'request too large') };
      }
      chunks.push(value);
    }
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.byteLength;
    }
    const value = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
    if (!value || typeof value !== 'object' || Array.isArray(value) ||
        Object.keys(value).some((key) => !expectedFields.includes(key))) {
      return { problem: error(400, 'invalid JSON object') };
    }
    return { value };
  } catch {
    return { problem: error(400, 'invalid JSON object') };
  }
}

async function discovery(db) {
  const rows = await db.prepare(`
    SELECT id, base_url FROM nodes WHERE status = 'approved'
    ORDER BY approved_at DESC, id ASC LIMIT ?
  `).bind(MAX_MIRRORS + 1).all();
  if (!rows?.success || !Array.isArray(rows.results) || rows.results.length > MAX_MIRRORS) {
    return error(503, 'discovery unavailable');
  }
  const mirrors = [];
  for (const row of rows.results) {
    const baseUrl = normalizeBaseUrl(row.base_url);
    if (!isUuid(row.id) || baseUrl !== row.base_url) return error(503, 'discovery unavailable');
    mirrors.push({ id: row.id, baseUrl });
  }
  // Discovery supplies transport hints ONLY; no hash, version, manifest or key.
  return json({ schema: 1, mirrors });
}

async function listNodes(db) {
  const rows = await db.prepare(`
    SELECT id, base_url, status, created_at, approved_at FROM nodes
    WHERE status IN ('pending', 'approved')
    ORDER BY created_at DESC, id ASC LIMIT ?
  `).bind(MAX_PENDING + MAX_MIRRORS + 1).all();
  if (!rows?.success || !Array.isArray(rows.results) || rows.results.length > MAX_PENDING + MAX_MIRRORS) {
    return error(503, 'nodes unavailable');
  }
  if (rows.results.some((row) => !isUuid(row.id) || normalizeBaseUrl(row.base_url) !== row.base_url ||
      !['pending', 'approved'].includes(row.status) || !Number.isSafeInteger(row.created_at) ||
      (row.approved_at !== null && !Number.isSafeInteger(row.approved_at)))) {
    return error(503, 'nodes unavailable');
  }
  return json({ nodes: rows.results.map((row) => ({
    id: row.id, baseUrl: row.base_url, status: row.status,
    createdAt: row.created_at, approvedAt: row.approved_at,
  })) });
}

async function register(db, request, now) {
  const body = await readJsonObject(request, ['baseUrl']);
  if (body.problem) return body.problem;
  const baseUrl = normalizeBaseUrl(body.value.baseUrl);
  if (!baseUrl) return error(400, 'invalid HTTPS origin');
  const id = crypto.randomUUID();
  const result = await db.prepare(`
    INSERT OR IGNORE INTO nodes (id, base_url, status, created_at)
    SELECT ?, ?, 'pending', ?
    WHERE (SELECT COUNT(*) FROM nodes WHERE status = 'pending') < ?
  `).bind(id, baseUrl, now, MAX_PENDING).run();
  if (!result?.success || typeof result.meta?.changes !== 'number') return error(503, 'registration unavailable');
  if (result.meta.changes !== 1) return error(409, 'node already recorded or pending capacity reached');
  return json({ id, baseUrl, status: 'pending' }, 201);
}

async function approve(db, request, id, now) {
  const body = await readJsonObject(request, ['outOfBandOwnershipVerified', 'verificationNote']);
  if (body.problem) return body.problem;
  const note = body.value.verificationNote;
  if (body.value.outOfBandOwnershipVerified !== true || typeof note !== 'string' ||
      note.trim().length < 24 || note.trim().length > 512) {
    return error(400, 'explicit ownership verification and audit note required');
  }
  // An admin, not the registrant, has verified ownership offline (see README).
  // No public or automatic approval pathway exists.
  const result = await db.prepare(`
    UPDATE nodes SET status = 'approved', approved_at = ?, verification_note = ?
    WHERE id = ? AND status = 'pending'
      AND (SELECT COUNT(*) FROM nodes WHERE status = 'approved') < ?
  `).bind(now, note.trim(), id, MAX_MIRRORS).run();
  if (!result?.success || typeof result.meta?.changes !== 'number') return error(503, 'approval unavailable');
  return result.meta.changes === 1
    ? json({ id, status: 'approved' })
    : error(409, 'node not pending or approved capacity reached');
}

async function revoke(db, request, id, now) {
  if (request.body !== null) return error(400, 'body not allowed');
  const result = await db.prepare(`
    UPDATE nodes SET status = 'revoked', revoked_at = ?
    WHERE id = ? AND status IN ('pending', 'approved')
  `).bind(now, id).run();
  if (!result?.success || typeof result.meta?.changes !== 'number') return error(503, 'revocation unavailable');
  return result.meta.changes === 1 ? json({ id, status: 'revoked' }) : error(409, 'node not active');
}

export async function handleRequest(request, env, now = () => Date.now()) {
  const path = new URL(request.url).pathname;
  if (path.length > 128) return error(404, 'not found');
  const isDiscovery = path === '/v1/discovery';
  const isAdmin = path === '/v1/admin/nodes' || path === '/v1/admin/nodes/register' ||
    /^\/v1\/admin\/nodes\/[0-9a-f-]+\/(?:approve|revoke)$/.test(path);
  // The public registration API is intentionally absent: the independent blob
  // nodes do not implement a challenge endpoint, so use the admin-only fallback.
  if (!isDiscovery && !isAdmin) return error(404, 'not found');
  if (isDiscovery && request.method !== 'GET') return error(405, 'method not allowed');
  if (isAdmin && ((path === '/v1/admin/nodes' && request.method !== 'GET') ||
      (path !== '/v1/admin/nodes' && request.method !== 'POST'))) {
    return error(405, 'method not allowed');
  }
  if (!env?.DB || typeof env.DB.prepare !== 'function') return error(503, 'service unavailable');
  try {
    const limited = await rateLimit(env.DB, request, isAdmin ? 'admin' : 'public',
      isAdmin ? ADMIN_REQUESTS_PER_MINUTE : PUBLIC_REQUESTS_PER_MINUTE, now());
    if (limited === 'limited') return error(429, 'rate limit exceeded');
    if (limited !== 'allowed') return error(503, 'service unavailable');
    if (isDiscovery) return await discovery(env.DB);
    const authorization = await adminAuthorized(request, env);
    if (!authorization.configured) return error(503, 'admin token not configured');
    if (!authorization.authorized) return error(401, 'unauthorized');
    if (path === '/v1/admin/nodes') return await listNodes(env.DB);
    if (path === '/v1/admin/nodes/register') return await register(env.DB, request, now());
    const match = /^\/v1\/admin\/nodes\/([0-9a-f-]+)\/(approve|revoke)$/.exec(path);
    if (!match || !isUuid(match[1])) return error(404, 'not found');
    if (match[2] === 'approve') return await approve(env.DB, request, match[1], now());
    return await revoke(env.DB, request, match[1], now());
  } catch {
    // Never log authorization headers, request bodies, or D1 record values.
    console.error('discovery-worker: operation failed');
    return error(503, 'service unavailable');
  }
}

// Cloudflare supplies ExecutionContext as the third fetch argument. The exported
// adapter must not pass it as handleRequest's optional injected test clock.
export default { fetch: (request, env) => handleRequest(request, env) };
