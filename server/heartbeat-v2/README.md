# Staged heartbeat session server v2

This directory is a review package. It does not change, execute, or import either legacy heartbeat/update entrypoint. No live access, deployment, build, or commit is part of this package.

## File mapping and dependencies

The c001apk application root already contains the existing `conf.php`, `stat_lib.php`, and `ip_lib.php`. The new library requires those three **library files** using `require_once`; it never includes an old executable endpoint.

| Package file | Intended server path |
| --- | --- |
| `heartbeat_session_lib.php` | `/c001apk/heartbeat_session_lib.php` |
| `heartbeat_registration_endpoint/index.php` | `/c001apk/heartbeat_registration_endpoint/index.php` |
| `heartbeat_endpoint/index.php` | `/c001apk/heartbeat_endpoint/index.php` |
| `config.example.json` | Copy/edit as `DATA_DIR . '/heartbeat_v2/config.log'` (the live file stays private) |
| `cleanup.php` | Optional CLI-only script beside the new library |
| `tests/` | Review/test only; keep outside production webroot |

The local `_rev/update_files/conf.php` only sets timezone, `DATA_DIR`, and `STATS_KEY`; it does not set cookies. The new library removes any `Set-Cookie` header after includes and immediately before output so future bootstrap/session side effects cannot attach cookies to the skinny response. Neither endpoint starts a PHP session or reads cookies.

The fixed bootstrap URL is **`https://service.houlangs.cn/c001apk/heartbeat_registration_endpoint/`**. The normal heartbeat endpoint is **`https://service.houlangs.cn/c001apk/heartbeat_endpoint/`**. Existing `heartbeat_register_sub/` and `heartbeat_sub1/` handlers are retained as compatibility entrypoints for already-installed test clients; they use the same session library/store and do not redirect or duplicate requests. The original production `heartbeat/` remains unchanged. Changing the configured heartbeat endpoint never changes that registration URL. Another heartbeat host must have this handler and access to the same private session/identity store, statistics libraries, `STATS_KEY`, and shared access-log directory. Pointing at an unrelated server cannot transfer file sessions.

## HTTP API

Optional reporting: deploy the adjacent `server/report` package's `report_session_lib.php`
beside this library. Successful registration/heartbeat with exactly `X-Request-Session: true`
adds an independent 24-hour `session` bearer and Unix `session_expires_at`; defaults remain
unchanged. Every explicit opt-in mints a fresh hash-only bearer while older bearers keep their
expiry. Report requests do not use or consume rotating `requestid`, and do not write heartbeat
access/statistics data. See the report package README for deployment and the full report API.

Both routes accept **GET only**, use JSON UTF-8 and `Cache-Control: no-store`, and send no cookies. Non-GET returns HTTP 405 `{ "code": 405, "time": epoch }` with `Allow: GET`. Invalid configuration/storage returns HTTP 503 `{ "code": 503, "time": epoch }`.

### Registration

`GET /c001apk/heartbeat_registration_endpoint/` carries the full existing application headers plus `X-Client-Network`. Required validation preserves the old heartbeat rules:

- `X-App-UserRandomId`: 32 hex characters, normalized lowercase.
- `X-Client-Ssaid`: 8 through 32 hex characters, normalized lowercase. Existing `stat_touch()` retains its own unchanged 16-character nonzero SSAID dedup convention.
- `User-Agent`: Android starts `Dalvik/` and contains `okhttp/`; Windows requires `X-Client-Platform: windows` and UA starting `c001apk-flutter/`. Old browser/crawler exclusion words are retained.
- `X-Client-Network`: exactly **`cellular`** or **`non_cellular`**. No aliases, trimming, case folding, or extra transport states.

The saved snapshot also retains `X-Client-Api`, `X-Client-Improve`, `X-Client-Version`, `X-Client-Code`, `X-Install-Source`, `X-Install-Origin`, `X-Install-Time`, `X-Update-Time`, `X-App-Signature`, and platform. As with the old endpoint, these other fields may be empty. Signature is sanitized and logged only; it is never an admission rule. Invalid required metadata returns HTTP 400 `{ "code": 400, "time": epoch }` without a session or shared access row.

New clients advertise **`X-Heartbeat-Capabilities: set_szlmid` on registration only**. This optional, non-identity header is a comma-separated, case-sensitive list (surrounding spaces are trimmed). Only the exact supported token is retained in private session `meta.heartbeat_capabilities`, an array; unknown tokens are ignored. Non-ASCII/control-containing or over-4096-byte headers are ignored. Without the header, the legacy metadata shape is unchanged. Capabilities add no response or access/registration-log fields and do not alter report sessions. Skinny headers cannot change the registered capabilities. Legacy clients and pre-feature sessions never receive `set_szlmid`, because their command parsers may reject unknown types.

The default successful HTTP 200 response is:

```json
{
  "code": 0,
  "time": 1800000000,
  "endpoint": "https://service.houlangs.cn/c001apk/heartbeat_endpoint/",
  "requestid": "v2.<32 lowercase hex random session ID>.<64 lowercase hex random nonce>",
  "interval": 30,
  "retry_count": 3,
  "retry_interval": 5
}
```

Registering the same exact `(ssaid, uid)` installation supersedes its old session. A lost registration response can be recovered by registering again. Command delivery IDs persist across that registration to prevent repeated `offline`/`register` reconnect loops. Another UID has a separate installation identity. Registration is not an online heartbeat; the client sends the first skinny heartbeat **immediately** after successful registration.

### Registered client IP binding

Registration stores a private `registration_ip` obtained from the existing trusted `cdn_client_ip()` helper (ESA `Ali-Real-Client-IP`, then the last validated X-Forwarded-For address, then the direct peer). Origin-node address changes do not count as client IP changes when the forwarded real-client address remains the same.

After verifying a live bearer, every heartbeat compares its current real IP with that binding. A different or unavailable address returns HTTP 409 with the existing `register` command, with no token rotation, heartbeat log, statistics touch, or queued command delivery. The client re-registers normally and the new session binds the new IP. It continues to send only `requestid`; no IP request header is added.

Comparison canonicalizes IPv6 case/compression and treats IPv4-mapped IPv6 as the same IPv4 address. Different addresses, including IPv4/IPv6 family changes or IPv6 privacy-address changes, require registration. An existing session created before this rule has no binding and receives one registration challenge on its next heartbeat, rather than trusting the first sender as its registered IP. Registration without a valid real IP returns 400.

### Skinny heartbeat and freshness

`GET` the complete configured endpoint with just the **`requestid` application header**. Normal HTTP transport headers may exist; UA, signature, network, metadata headers, query parameters, body, and cookies are not required for authentication. The token is not accepted from a query parameter, `Authorization`, `X-Request-Id`, or `X-Requestid` alias.

A normal success is exactly:

```json
{"code":0,"requestid":"v2.<same random session ID>.<new random nonce>"}
```

`interval`, `retry_count`, and `retry_interval` appear at the root only when their configured values changed since this session's last accepted request. Omitted settings remain unchanged. **Zero is a real value**. All timings/retry counts are nonnegative PHP integers without application-level ceilings. In particular interval `0`, `1`, `86400`, and longer than a day are returned exactly. There is no old 30-second clamp, maximum day clamp, or server rate floor: newly rotated tokens are accepted even in the same second. The access row records the exact current interval as `iv`.

Every requestid is **single-use**, including the initial token returned by registration. On success the old token is consumed and the new nonce becomes the only valid token. Freshness is separate from long file retention:

```text
token freshness TTL = current configured interval * 1.5 seconds
interval == 0       = 10 seconds explicitly
valid age           = 0 <= microtime(now) - issued_at < TTL
```

The exact boundary is expired. Fractional values are preserved: interval 1 has TTL 1.5 seconds, interval 3 has TTL 4.5 seconds, interval 86400 has TTL 129600 seconds. The **current server config** determines freshness even if it changed after a token was issued. New tokens record a float `microtime(true)` issue time. The client should not wait for the interval before the first heartbeat.

A missing, malformed, unknown, already consumed, expired, or superseded token returns **HTTP 409**:

```json
{"code":409,"time":1800000000,"commands":[{"id":"hbs-register-<opaque id>","type":"register"}]}
```

The server-generated register ID is stable for the same rejected token without echoing it. A client inspects the 409 JSON and registers using the fixed bootstrap URL. A response lost after processing therefore leads to re-registration on the next attempt with that consumed token. There is **no cached successful replay**. Consumption is persisted under locks before output; duplicate requests cannot count another heartbeat or apply the original command again. The 409 register recovery command is separate from the original command. Keep one request in flight per engine and deduplicate command IDs on the client.

### Commands

Commands are optional root entries:

```json
{
  "code": 0,
  "requestid": "v2.<session>.<new nonce>",
  "interval": 86400,
  "commands": [{"id":"incident-20261212-a","type":"offline"}]
}
```

Types are exactly `register`, `offline`, `refresh_notice`, `check_update`, `broadcast`, `exit`, and `set_szlmid`. Optional `title` and `message` are passed through. The client owns execution: `register` uses the fixed bootstrap, `offline` stops the current engine, and `exit` with a message must show the broadcast before the main process is killed. Notice refresh/update/broadcast are dispatched by the client agent. The server marks `register`/`offline`/`exit` sessions terminal. Both consumed and newly issued tokens from that terminal session receive 409 until a new registration. Registration itself never delivers a configured command.

`set_szlmid` requires a `szlmid` string: **1..4096 bytes of visible ASCII (`0x21`..`0x7e`), excluding semicolon (`;`)**. Empty values, whitespace, controls, Unicode and non-string values are invalid; there is no trimming/coercion. The field is forbidden on every other command type. Delivery requires both the explicit audience match and the registered `set_szlmid` capability. Unsupported clients skip the command without marking its ID delivered, so upgrading and re-registering can receive it. It does not terminate the heartbeat session. For example, a targeted private-config command (not an enabled default) is:

```json
{"id":"set-szlmid-device-20261220-v1","type":"set_szlmid","szlmid":"new-device-id","target":{"ssaids":["1234567890abcdef"]}}
```

## Private configuration schema

`DATA_DIR . '/heartbeat_v2/config.log'` is JSON despite its private `.log` suffix. Missing config uses the example defaults. Malformed JSON, unsupported keys, invalid URLs, duplicate IDs, or commands without an explicit audience fail closed with 503. Replace config using a same-directory temporary file and rename; no config mutation route is public.

| Key | Type and behavior | Default |
| --- | --- | --- |
| `endpoint` | Complete HTTPS URL with arbitrary host and optional port/path/query; no credentials, fragment, whitespace, or relative path | `https://service.houlangs.cn/c001apk/heartbeat_endpoint/` |
| `interval` | Nonnegative integer seconds; exact, no policy ceiling | 30 |
| `retry_count` | Nonnegative integer; exact, no policy ceiling | 3 |
| `retry_interval` | Nonnegative integer seconds; exact, no policy ceiling | 5 |
| `session_ttl` | Nonnegative integer idle storage-retention seconds; effective retention formula below | 2592000 (30 days) |
| `commands` | Array of commands with explicit audiences; empty by default | `[]` |

Numbers must fit PHP's native signed integer representation. Internal retention addition/multiplication saturates at `PHP_INT_MAX` to avoid overflow; public interval/retry values are never altered by that calculation.

A targeted example, **not an enabled default**:

```json
{
  "endpoint": "https://another.example.net:8443/custom/heartbeat/",
  "interval": 86400,
  "retry_count": 3,
  "retry_interval": 5,
  "session_ttl": 2592000,
  "commands": [
    {
      "id": "notice-refresh-20261212-v1",
      "type": "refresh_notice",
      "target": {"ssaids": ["1234567890abcdef"]},
      "enabled": true,
      "expires_at": 1800000000
    }
  ]
}
```

Each command has:

- Required `id`: unique within config, 1..128 ASCII characters. Start alphanumeric, then alphanumeric or `_ . : -`. Prefix `hbs-` is reserved for server recovery. IDs are immutable: changed action/text requires a **new ID**. Delivered IDs survive re-registration for the identity's retention lifetime.
- Required `type`: one of the seven types above.
- Required `target`: `ssaids` and/or `uids` arrays of complete lowercase hex IDs, or an explicit boolean `all: true` for a deliberate production broadcast. SSAID length 8..32; UID exactly 32. Either exact ID matches; there are no prefixes, substring, IP, regex, or implicit global audiences. `all: false` alone does not match anyone and is rejected as empty.
- Optional `title` (string, at most 256 bytes) and `message` (string, at most 8192 bytes).
- Required `szlmid` for `set_szlmid` only: the exact visible-ASCII, semicolon-free 1..4096-byte value described above.
- Optional `enabled` boolean, defaults true.
- Optional `expires_at` integer epoch, expired when `now >= expires_at`.

Only `id`, `type`, `title`, `message`, and (for `set_szlmid`) `szlmid` are sent. Delivery is once per exact `(ssaid, uid)` identity while retained, including `set_szlmid` across re-registration. Use a new ID when changing the value. Remove completed commands periodically. The supplied default/example has **no commands**; every delivery test targets an exact test SSAID/UID. Explicit all-audience support is covered only by schema validation, with no global test command enabled or delivered.

## File storage, concurrency, retention, and cleanup

Storage is `DATA_DIR . '/heartbeat_v2'` because the existing conf/stat libraries own `DATA_DIR`. Prefer an existing `DATA_DIR` outside webroot. Do not relocate the entire statistics store as a side effect of staging this package. If `DATA_DIR` is under `/c001apk/data`, the site's existing `.log` deny rule covers secrets; add a whole-directory deny when deploying (nginx `location ^~ /c001apk/data/ { deny all; }`). Generated `.htaccess` and `index.html` help Apache, but **nginx does not read `.htaccess`**. Verify private-directory denial before deployment. Directories/files are created with 0700/0600 and should belong only to the PHP worker.

```text
heartbeat_v2/
  config.log
  register-YYYYMMDD.log
  identities/<sha256(ssaid|uid) first2>/<sha256(ssaid|uid)>.log
  sessions/<sha256(random session ID) first2>/<sha256(random session ID)>.log
  locks/identity-<00..ff>.lock.log
  locks/session-<00..ff>.lock.log
```

The token combines a random 128-bit session ID and random 256-bit nonce, 100 ASCII characters total. It contains no SSAID, UID, IP, signature, or identity digest. The session ID hashes directly to a row path: every heartbeat has bounded exact file reads, with no directory scan. Only the current bearer SHA-256 digest is stored, and comparison uses `hash_equals()`. There is no stored plaintext token or cached bearer-bearing response. Access and private registration logs never include tokens, nonces, session IDs, or token hashes. Keep `requestid` out of webserver request-header logs too.

Identity locks precede session locks. Stable lock files use 256-way striping, so atomic row replacement never replaces the inode being locked. Each row is written to a unique same-directory `.tmp.log`, flushed, optionally fsynced, and renamed. The consumed-token hash and delivered IDs persist before output. Duplicate requests serialize, then receive 409. Both identity and session rows retain delivery IDs, allowing registration to recover if a worker stops between the two row writes.

**Storage retention is not token freshness.** Effective idle row retention is:

```text
max(session_ttl, 7 days,
    2 * max(current configured interval, previous session interval)
      + (retry_count + 1) * retry_interval)
```

Default row retention is 30 idle days and slides on accepted heartbeats. Increasing the interval/retry allowance can extend row validity. Tokens still expire by the 1.5x/10-second rule above; long row retention preserves metadata and command dedup while awaiting re-registration. Consumed/expired-token requests do not extend retention.

`php cleanup.php` performs a dry run. `php cleanup.php --delete` removes only expired session/identity rows under locks. Directory scanning exists only in explicit CLI maintenance, never in a request handler. Operator-managed daily cron is suitable after review; this package creates no scheduled task. Lock files stay stable. Register/access logs follow the site's separate retention policy. If a process dies between persisting consumption and appending the independent legacy access log, it can lose that one statistics row; retry cannot append a duplicate. This file implementation does not claim a transaction across separate legacy logs and private rows.

## Independent configuration and live statistics

Legacy `heartbeat/beat.json` and private new `data/heartbeat_v2/config.log` remain separate sources. The statistics reader now takes its current interval from the new config while retaining each historical row's recorded `iv` (and legacy-only fallback for incomplete legacy rows). `heartbeat_runtime_lib.php` reads current valid new sessions without the half-hour aggregate cache; `stats.php?format=online` and a visible-page five-second card display SSAID-deduplicated current online devices. See sibling `server/heartbeat-v2-stats/README.md` for exact eligibility, deployment, privacy, cache and concurrency contracts.

The new log writer uses the same inode `LOCK_EX` as legacy appenders for a complete line and rolls back its own short failed append. Statistics readers capture committed complete-line prefixes briefly under `LOCK_SH`; parsing historical files never holds the append lock for the whole scan.

## Existing statistics compatibility

Registration calls existing `stat_touch(uid, stat_ip_key(ip), fullAttrs)` to preserve unchanged new-user quota, first-seen, retention, and SSAID rules. Heartbeats call it at most once per calendar day with the **complete saved model/system/version/source/SSAID**, including installations previously quota blocked. Skinny requests never overwrite old attributes with empty metadata. Registering does not reset first-seen. Counting each heartbeat in access logs is separate from this daily aggregate metadata touch.

Registration writes `src: "beat_register"` in its private registration log. It does not enter shared access logs because the inspected old aggregator treats every non-`beat` row as an update check. The first accepted skinny heartbeat is the online event. After validating `requestid`, the server locates its session and restores the registered device snapshot; request headers cannot override that identity. `hbs_log_heartbeat()` appends to the original `DATA_DIR/access-YYYYMMDD.log`, with the exact legacy names/types: `api`, `improve`, `time`, `ts`, `ip`, `uid`, `ua`, `app_ver`, `app_code`, `install_source`, `install_origin`, `platform`, `ssaid`, `install_time`, `update_time`, `sig`, `src: "beat"`, `iv`, `remote`, `xff`. Current IP/transport fields come from the current request, while device/installation fields come from registration. `hb_protocol: 2` and `network` are additive. Rejected duplicate/expired tokens write no beat row. The isolated real-statistics test validates multiple devices and legacy statistics-reader ingestion, not just mocked row construction.

The sibling `server/heartbeat-v2-stat-compat/stat_lib.php` preserves legacy aggregation and accepts every nonnegative `iv` specifically for `hb_protocol == 2`. Unmarked rows retain the old 30..86400 fallback. It also keeps the per-device hourly loop counter separate from the aggregate heartbeat count; otherwise the old reader would overwrite its total with the last device's hourly count. Deploy that reviewed compatibility copy with the endpoint library. `php tests/legacy_stats.php` exercises the real reader against two devices, exact restored log rows, duplicate/expired rejection, first-seen preservation, heartbeat counts, active time, versions, and signature groups.

## Isolated tests and PHP API

PHP CLI 7.3+ is required (PHP 8.x recommended), with stock JSON/hash/filesystem. No Composer, network, or production dependencies:

```sh
php tests/run.php
php tests/legacy_stats.php
php -l heartbeat_session_lib.php
php -l heartbeat_registration_endpoint/index.php
php -l heartbeat_endpoint/index.php
php -l cleanup.php
```

The suite creates a unique system-temp c001apk root, copies the staged library/wrappers, and uses only `tests/fixtures/{conf,stat_lib,ip_lib}.php` stubs. It never imports parent-site libraries or contacts an endpoint. Shutdown cleanup verifies its generated-root prefix and system-temp parent. Coverage includes immediate first beat, rotation, consumed-token 409 without double logs/stat effects, unknown/expired errors, fractional exact expiry boundaries, interval0's 10 seconds, current-config freshness, no timing/retry policy caps, zero/day/no-rate-floor behavior, command targeting and once-only delivery, all seven types including exit message and capability-gated `set_szlmid`, strict SZLMID validation and once-only delivery across re-registration, unchanged legacy/report response and log shapes, both network states, saved metadata/stat first-seen, complete HTTPS endpoint, fail-closed config, long row cleanup, real wrapper delegation, and token exclusion from logs.

`hbs_dispatch('register'|'beat', array $server, ?float $clock = null)` returns `['status' => HTTP code, 'body' => JSON array]` and supports an injected microsecond-capable test clock. Production `hbs_serve()` uses `microtime(true)`, emits transport headers and JSON. `hbs_cleanup(?int $now = null, bool $delete = false)` is explicit maintenance only. `hbs_validate_config()` validates a supplied configuration without changing disk.

CLI cannot consistently inspect HTTP headers. The deliberately cookie-setting fixture exercises removal; an isolated HTTP runtime check can inspect actual header lists. No PHP executable was on this workspace's PATH at implementation time; the parent owns the authorized isolated CLI execution and final results.
