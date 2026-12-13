# Independent heartbeat configuration and real-time online statistics

## Separate configuration

- Legacy production `/c001apk/heartbeat/`: existing `/c001apk/heartbeat/beat.json`, unchanged by this package.
- New registration/heartbeat: existing private `/c001apk/data/heartbeat_v2/config.log`, JSON with endpoint/interval/retry/session retention/commands. No fallback to the legacy configuration.
- Statistics current heartbeat interval uses the new configuration. Historical duration sums each complete log row's own recorded `iv`; old rows with missing/invalid `iv` retain their legacy fallback. Missing v2 `iv` uses the new fallback only. Changing one config never rewrites past durations.

## Deployment mapping

| Package | Live path beside existing `conf.php` |
| --- | --- |
| `../heartbeat-v2/heartbeat_runtime_lib.php` | `heartbeat_runtime_lib.php` |
| `../heartbeat-v2/heartbeat_session_lib.php` | `heartbeat_session_lib.php` |
| `../heartbeat-v2-stat-compat/stat_lib.php` | `stat_lib.php` |
| `stats.php` | `stats.php` |
| `stats_compute.php` | `stats_compute.php` |

Deploy libraries before the page. Keep the existing cron timing; no new scheduled job is required. The two heartbeat configuration files, old handler and old logs are not migrated or reset.

## Current online definition

A new-protocol device is online only when all of the following are currently true:

1. The installation's current session pointer selects it; superseded/history sessions never count.
2. It has completed at least one accepted heartbeat (`generation >= 1`), not merely registered.
3. State is `active`, and it has a valid registration-IP binding.
4. Its most recent rotated-token issue time has not reached current new `interval * 1.5` seconds. With interval `0`, the validity is `10` seconds.

`offline`, `exit`, `register`, expired, unbound, future-timestamp and otherwise invalid sessions are excluded. A physical SSAID counts once even if several installation UIDs exist; the freshest valid heartbeat selects its signature group. This is a liveness window, not an instantaneous TCP connection count. A phone that goes offline without reporting can remain visible until its validity window expires. The page explicitly labels this as new-protocol-only, not all legacy users.

## Live read path

`GET /c001apk/stats.php?format=online&tab=all` returns only aggregate public fields:

```json
{"code":0,"online_count":1,"observed_at":1797151320.50286,"scope":"all","available":true}
```

`tab=main` uses current official signature prefixes; a signature prefix/full signature or `nosig` selects a branch. No device IDs, IPs, tokens, Cookie values or internal signature map are returned. Read/storage errors return HTTP503 and `online_count:null`, not a fabricated zero.

This branch runs before the history library/cache/schema path, takes one uncached snapshot and uses `Cache-Control: no-store, max-age=0, no-cache, must-revalidate`, `Pragma:no-cache`, `Expires:0`. HTML takes its own fresh initial count, then polls every five seconds while visible. Requests never overlap and time out after ten seconds; errors keep the prior number with a stale indicator. The page hides polling when backgrounded. The `format=data` response adds fresh global online fields with no-store. Historical badge/image responses retain existing caching and do not scan live sessions.

Snapshots scan current identity pointers and corresponding session rows, not historical access logs. Reader uses the same identity-before-session lock order as writers and shared locks per current installation; locks are not held over a full scan. This is a fresh rolling snapshot, not a globally frozen transaction. Very large installations may later replace file pointers with an indexed store without changing the HTTP response.

## Concurrent logs and caches

- New heartbeat holds the same per-file `LOCK_EX` as legacy `FILE_APPEND|LOCK_EX` writers for one full newline-terminated JSON row, loops over short writes, flushes before unlocking, and rolls back its own partial append on failure while still holding the lock.
- Historical access scans capture a committed byte-length prefix under `LOCK_SH`, then release the lock and parse only complete newline-terminated rows from that prefix. Newly appended rows wait until the next historical scan; writers are not blocked during the full scan.
- In-place quota/ID JSON readers use shared locks matching writers; inode-locked read-modify-write files stay in place.
- Whole-file cache replacements use exclusive-create unique same-directory temporary files and atomic rename. No fixed shared `.tmp` path is reused by competing writers.
- `stats_compute.php` and the page's rare missing-cache fallback share `stats_cache.lock`, recheck cache state, and publish atomically. An overlapping aggregate writer skips, and a failed scan preserves the last good cache. Online fields never enter the half-hour aggregate cache.

## Isolated tests

```sh
php ../heartbeat-v2/tests/run.php
php ../heartbeat-v2/tests/legacy_stats.php
php ../heartbeat-v2/tests/runtime.php
php ../heartbeat-v2-stat-compat/test.php
php ../heartbeat-v2-stat-compat/concurrency_test.php
php tests/stats_page.php
php tests/cache_job.php
```

The tests generate their own temporary directories and do not contact production endpoints. They cover new/old configuration isolation, 0/day/fractional expiry, deduplication, offline/exit/registration exclusion, real legacy statistics, six mixed appenders and six atomic JSON writers, held partial writes, chunk-boundary rows, snapshot tail exclusion, live endpoint cache bypass/privacy/failure states, page polling and aggregate cache serialization. Assertion counts in concurrent tests vary with actual parallel interleaving.
