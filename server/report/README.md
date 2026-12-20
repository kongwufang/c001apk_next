# Independent report endpoint

Install `report_session_lib.php` at `/c001apk/report_session_lib.php` and `index.php` at
`/c001apk/report/index.php`. Deploy with the updated heartbeat session library. Dependencies:
existing library-only `conf.php` (`DATA_DIR`) and `ip_lib.php` (`cdn_client_ip`). The report
handler never includes legacy executable endpoints, heartbeat libraries, or statistics libraries.

## Contract

On a successful heartbeat registration or heartbeat, the exact request header
`X-Request-Session: true` adds `session` and `session_expires_at` (Unix seconds) to the
otherwise unchanged response. Other values are ignored. Rejected requests never issue bearers.
The opt-in response also includes `time` for clock-skew-safe expiry calculation.
`session` is `r1.` plus 32 random bytes in lowercase hex, unrelated to heartbeat `requestid`.
It is reusable for 24 hours, independent of heartbeat age, client IP changes, and re-registration.
Only its SHA-256 lookup hash is stored, in a private filename; the bearer is never persisted.
An explicit re-request therefore mints a fresh bearer rather than recovering a prior one;
previous bearers remain valid until their individual expiry. Clients should request only when
reports are pending and no unexpired bearer is held. Protect bearer transport with HTTPS.

`GET` or `POST /c001apk/report/` requires the `session` and `function` headers.
Function syntax is `[a-z][a-z0-9_]{0,63}`; initial function is `szlmid_rotation`, and future
syntactically valid functions are accepted without dispatching executable code.
POST can have no body or a UTF-8 JSON object of at most 65,536 bytes. Arrays, scalars, null,
malformed JSON and objects nested beyond the parser depth are rejected. GET has no payload.
POST input is read at most 65,537 bytes, so missing/chunked/forged Content-Length cannot
bypass the limit. No cookies are read or set. Responses are JSON with no-store headers:

For a `szlmid_rotation` object, `result` must be `success`, `failure`, or `discarded`.
Success requires a nonempty string `szlmid` of at most 4096 bytes; failure/discarded requires
`szlmid` null or absent, never a retained old ID. Other function objects have no event-specific
schema. Bodyless reports remain allowed.

* 200 `{ "code": 0, "time": epoch }`
* 400 missing required headers, invalid function/JSON/event ID
* 401 malformed, unknown, future-dated or expired bearer (expiry boundary is exclusive)
* 405 unsupported method (`Allow: GET, POST`)
* 413 body too large
* 503 storage failure (no exception text or secrets returned)

## Private records and retries

All state is independent under `DATA_DIR/report/`, directories mode 0700 and files 0600
where supported. `sessions/<hash-prefix>/<token-hash>.log` stores only creation, expiry and
the immutable full device metadata snapshot obtained during verified heartbeat processing.
`events/<hash-prefix>/<event-key>.log` is the canonical report: timestamp, function, current
trusted client IP, metadata snapshot, and parsed JSON payload. Payload-provided identity never
overrides the registered metadata. No report request writes shared access or statistics data.
Do not put credentials or bearer tokens inside report payloads: arbitrary application payload
is intentionally retained as submitted. Event records do not automatically include bearer/hash.

Optional `payload.event_id` (1–128 ASCII letters/digits/`_.:-`) deduplicates retries within
the same registered installation `(ssaid, uid)` and function, even across midnight, refreshed
bearers, or heartbeat re-registration. The first accepted payload wins.
Without event_id each request records separately. Stable 256-way striped flock
files serialize writers; complete records use same-directory atomic rename. A crash before
rename leaves no accepted canonical record, so a retry can write it; after rename a retry is
acknowledged without duplicating. Temporary files may need offline cleanup after a crash.

The root `.htaccess` and index are defense in depth only. Production nginx must deny access
to the entire `DATA_DIR` tree (and `.log` files), as with heartbeat private state. Verify this
rule before deploying. Logs contain sensitive device identifiers and report content: restrict
operator access and choose an explicit retention/backup policy. No per-request sweeping is
performed. Expired session files can be removed offline after their expiry; event retention is
independent. Do not delete active lock files while request workers may use them.

## Isolated tests

Run `php server/heartbeat-v2/tests/run.php` from the review root. Its temporary deployment
copies this library beside heartbeat fixtures and covers opt-in/default compatibility, report
TTL, changed IP, stale heartbeat, re-registration, metadata recovery, no stats/access mutation,
idempotent retry, payload validation and the exact 64KiB boundary. No live service is called.
Run `php server/report/concurrency_test.php` for eight parallel retries using two independent
bearers for the same installation; all must succeed while producing one complete event record.
Requires the standard PHP CLI `proc_open` capability and uses only a unique temporary root.
