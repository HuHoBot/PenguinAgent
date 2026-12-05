# Independent discovery Worker

A standalone Cloudflare Worker (also usable as a Pages Function handler) backed by D1. It publishes **transport locations only**. It does **not** sign releases, host a signing key, publish SHA-256 digests or versions, or decide whether downloaded bytes are trusted. Clients must verify a release manifest using their separately provisioned offline public key, then verify blob digests from that authenticated manifest; a discovery response is never an authority for either.

## Public contract

`GET /v1/discovery` returns at most **32** manually approved nodes:

```json
{"schema":1,"mirrors":[{"id":"a6f7a281-0fb8-4687-a39c-855d6847f191","baseUrl":"https://mirror.volunteer.org"}]}
```

An empty list is valid. The response has `Cache-Control: no-store`; revoke an unhealthy/malicious node promptly. No other fields (in particular no hash, version, signing key or manifest URL) are returned. Discovery may return 429 or 503, and clients must not treat it as required to validate software updates.

**No public registration endpoint exists:** `POST /v1/nodes/register` returns 404. The independent volunteer blob-node implementation has no `/v1/ownership/<token>` endpoint, so it would be unsafe to expose a public challenge/approval workflow that cannot actually verify ownership. Registration is **admin-only**, pending by default; it cannot approve itself. Operators verify control out of band and explicitly approve separately. This is the contract's admin-only fallback, not a claim that a public challenge exists.

## Deploy (your own account and domain)

From this directory:

1. `npm test` (Node 22.13+ with built-in `node:sqlite`; no install needed for tests). Copy `wrangler.toml.example` to `wrangler.toml` and set **your own** D1 database ID. `wrangler.toml`, `.dev.vars` and `.wrangler/` are locally ignored; never commit secrets or account credentials.
2. Authenticate with your own Cloudflare account. For a remote/headless machine use `npx wrangler@4 login --device --browser=false`, open the official device-login URL in your own browser, and enter the short-lived code; do not send API tokens in chat. Then run `npx wrangler@4 d1 create penguin-discovery` and paste the returned `database_id` into `wrangler.toml`. Rename the database in both commands and config if desired.
3. Run `npx wrangler@4 d1 migrations apply penguin-discovery --remote --config wrangler.toml`. Do not deploy before migration; D1 failures return 503, never an unbounded/unchecked list.
4. Generate a unique, unpredictable secret of at least 32 random bytes (for example, `openssl rand -hex 32`); store it as `ADMIN_TOKEN` using `npx wrangler@4 secret put ADMIN_TOKEN --config wrangler.toml` and the interactive prompt. The token must be 43–128 URL-safe characters; hex from this example is valid. **No default token works**. Keep it out of command histories, code, the config, and volunteer nodes. Rotate it immediately on exposure.
5. Deploy with `npx wrangler@4 deploy --config wrangler.toml`. Set `preview_urls = false` to avoid unintended preview endpoints. Configure your own Cloudflare Worker custom domain or route, its DNS and TLS in your account. `workers.dev` can be DNS-poisoned or blocked on some networks; verify reachability from the target server and use an owned custom domain if necessary. There is no project-controlled or hard-coded Worker domain. On a route, restrict direct unintended entry points via Cloudflare account settings if necessary; enable account-level WAF/bot/request-rate controls as additional DDoS protection.
6. For local Wrangler testing only, create a local ignored `.dev.vars` containing `ADMIN_TOKEN=<your randomly generated secret>`, then run `npx wrangler@4 dev --config wrangler.toml`. Production requires Cloudflare's `CF-Connecting-IP` header. If your local test environment does not provide it, set it explicitly on **local test curl requests only**; never trust a client-supplied forwarding header through an alternative public proxy.

For Pages Functions, the included `functions/[[path]].js` delegates to the same handler. Bind D1 as `DB` and the secret as `ADMIN_TOKEN` in the Pages project, then deploy this directory as the Pages project root. The Wrangler example and D1 migrations otherwise target ordinary Workers.

## Admin-only workflow

All `/v1/admin/*` requests require `Authorization: Bearer <ADMIN_TOKEN>`. Neither query strings nor cookies authenticate. There is no public endpoint that writes nodes. Use a private operator shell; do not put the secret into browser JavaScript or volunteer clients.

1. Admin registers a pending node:

   ```http
   POST /v1/admin/nodes/register
   Authorization: Bearer <secret>
   Content-Type: application/json

   {"baseUrl":"https://mirror.volunteer.org"}
   ```

   Response: `201 {"id":"<uuid>","baseUrl":"https://mirror.volunteer.org","status":"pending"}`. Duplicate origins or a full pending queue (100) return 409. The string must be a bare HTTPS DNS origin: ASCII public-looking hostname, no IP literal, localhost/private/test/local suffix, username/password, nonstandard port, path (including `/`), query or fragment. DNS can change, so syntax validation **does not prove public routability or ownership**.

2. **Before approval, perform an out-of-band ownership check yourself.** Contact the volunteer through an independently verified channel, issue a fresh random nonce, and have them publish a DNS TXT record such as `_penguin-discovery-ownership.mirror.volunteer.org` containing it (or use another independently verifiable proof of control of the exact hostname). Resolve authoritative DNS yourself, inspect the public A/AAAA/CNAME chain and reject private, loopback, link-local or internal endpoints; verify public HTTPS certificate/host binding and that the node actually serves the expected blob protocol. Do not use the Worker's database entry alone as evidence. Recheck DNS and node health after approval, as DNS rebinding and ownership changes are possible. Record what you checked and when in your private operations log.

3. A **separate, authenticated** request records the human operator's explicit verification and audit note. The Worker cannot itself verify DNS TXT or intent; this flag is an admin assertion, not an automated challenge check:

   ```http
   POST /v1/admin/nodes/<id>/approve
   Authorization: Bearer <secret>
   Content-Type: application/json

   {"outOfBandOwnershipVerified":true,"verificationNote":"Checked fresh DNS TXT nonce and HTTPS hostname on 2026-01-01"}
   ```

   The audit note (24–512 characters) stays in D1; the public response never exposes it. The conditional D1 update atomically accepts only pending nodes while fewer than 32 are approved. A missing verification flag or note never approves anything.

4. `GET /v1/admin/nodes` lists at most 132 pending/approved rows with IDs for operating the queue; this is authenticated. `POST /v1/admin/nodes/<id>/revoke` (no body) removes an approved **or pending** node from discovery. Revoked IDs/origins cannot be reused directly (the unique origin remains reserved): investigate and migrate deliberately rather than silently reinstating a compromised entry.

The Worker checks a fixed-length SHA-256 digest of each provided/configured admin token in a byte-by-byte non-early-exit comparison. A missing, short, placeholder, or repeated-character configured token fails closed (503). Token security still depends on keeping the random secret private and on TLS/account access controls.

## Bounds and failure policy

- Discovery reads at most 33 D1 rows, then rejects data outside the 32-mirror limit; pending registration has a 100-row cap, and admin listing reads at most 133 rows. Updates/registrations enforce capacity in their **single atomic SQL statement**, not by a racy application pre-check. JSON request bodies are capped at 1,024 bytes, and unknown properties are rejected.
- For each known endpoint, D1 stores per-IP fixed-minute counters keyed by SHA-256 of Cloudflare's `CF-Connecting-IP` (not raw IP); the write is atomic. Discovery allows 120/minute/IP, admin 20/minute/IP. At most eight expired counter rows are pruned after each allowed request. A missing client IP, missing D1 binding, failed D1 query, or counter error returns 503; exceeding a limit returns 429. No KV or external signing credentials are needed. Account WAF rules should still set **global** request limits because per-IP limits alone cannot stop distributed attacks.
- The Worker does **not** fetch volunteer URLs; DNS rebinding cannot cause server-side SSRF here. Client consumers should also reject private-address resolution when using mirror hints. Operator out-of-band DNS and TLS checks are essential; hostname syntax checks alone cannot ensure that a domain currently resolves to a public address.
- Maintain D1 backups and audit access. The rate-limit table opportunistically prunes old rows but is not a replacement for account-wide DDoS controls. Keep any operator notes free of passwords and private tokens.

Tests: `npm test`; syntax check: `npm run check`. Both operate entirely within this directory and require no root Gradle build.
