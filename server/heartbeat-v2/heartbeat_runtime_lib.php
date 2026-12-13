<?php
/** Read-only, uncached new-heartbeat configuration and current-online snapshots. */
declare(strict_types=1);
if (isset($_SERVER['SCRIPT_FILENAME']) && realpath((string) $_SERVER['SCRIPT_FILENAME']) === __FILE__) {
    http_response_code(404);
    exit;
}
require_once __DIR__ . '/conf.php';

function hbr_private_dir(): string
{
    return rtrim((string) DATA_DIR, '/\\') . '/heartbeat_v2';
}

/** Config writers use same-directory atomic rename, so this sees one complete revision. */
function hbr_new_interval(): ?int
{
    $path = hbr_private_dir() . '/config.log';
    if (!is_file($path)) {
        return 30; // Same isolated default as hbs_default_config(), never read legacy beat.json.
    }
    $raw = @file_get_contents($path);
    if ($raw === false) {
        return null;
    }
    $config = json_decode($raw, true);
    if (!is_array($config)) {
        return null;
    }
    $interval = array_key_exists('interval', $config) ? $config['interval'] : 30;
    return is_int($interval) && $interval >= 0 ? $interval : null;
}

function hbr_read_row(string $path): ?array
{
    if (!is_file($path)) {
        if (!is_executable(dirname($path)) || file_exists($path) || is_link($path)) {
            throw new RuntimeException('Live heartbeat storage inaccessible');
        }
        return null;
    }
    $raw = @file_get_contents($path);
    if ($raw === false) {
        throw new RuntimeException('Live heartbeat storage unavailable');
    }
    $row = json_decode($raw, true);
    if (!is_array($row)) {
        throw new RuntimeException('Invalid live heartbeat storage');
    }
    return $row;
}

/** Reuse writer lock stripes in shared mode, identity first then session. No creation on reads. */
function hbr_read_lock(string $kind, string $key)
{
    if (!in_array($kind, array('identity', 'session'), true) || !preg_match('/^[a-f0-9]{64}$/D', $key)) {
        throw new RuntimeException('Invalid heartbeat storage key');
    }
    $path = hbr_private_dir() . '/locks/' . $kind . '-' . substr($key, 0, 2) . '.lock.log';
    $handle = @fopen($path, 'rb');
    if ($handle === false || !flock($handle, LOCK_SH)) {
        if (is_resource($handle)) { fclose($handle); }
        throw new RuntimeException('Live heartbeat lock unavailable');
    }
    return $handle;
}

function hbr_unlock($handle): void
{
    flock($handle, LOCK_UN);
    fclose($handle);
}

function hbr_unavailable(float $clock, ?int $interval): array
{
    return array('available' => false, 'online_count' => null, 'observed_at' => $clock,
        'interval' => $interval, 'branches' => array());
}

/**
 * Scan current installation pointers, not historical logs/superseded sessions. Each pointer+row
 * is read under the same ordered locks used by writers. No lock is held across the full scan.
 * It is a fresh rolling snapshot, not a global stop-the-world transaction or 30-minute cache.
 */
function hbr_online_snapshot(?float $clock = null): array
{
    $fixedClock = $clock;
    $began = $clock ?? microtime(true);
    $interval = hbr_new_interval();
    if ($interval === null || !is_finite($began) || $began < 0) {
        return hbr_unavailable($began, $interval);
    }
    $ttl = $interval === 0 ? 10.0 : (float) $interval * 1.5;
    $identitiesDir = hbr_private_dir() . '/identities';
    if (!is_dir($identitiesDir)) {
        // Only an accessible, genuinely uninitialized store means zero. An inaccessible
        // parent must not be confused with a missing directory by stat()/is_dir().
        $parent = hbr_private_dir();
        if (!is_dir($parent) || !is_readable($parent) || !is_executable($parent)
            || file_exists($identitiesDir) || is_link($identitiesDir)) {
            return hbr_unavailable($began, $interval);
        }
        return array('available' => true, 'online_count' => 0, 'observed_at' => $began,
            'interval' => $interval, 'branches' => array());
    }
    if (!is_readable($identitiesDir) || !is_executable($identitiesDir)) {
        return hbr_unavailable($began, $interval);
    }
    // glob can silently skip inaccessible shards even with GLOB_ERR on some platforms.
    $shards = @scandir($identitiesDir, SCANDIR_SORT_NONE);
    if ($shards === false) { return hbr_unavailable($began, $interval); }
    $paths = array();
    foreach ($shards as $shard) {
        if (!preg_match('/^[a-f0-9]{2}$/D', $shard)) { continue; }
        $dir = $identitiesDir . '/' . $shard;
        $entries = is_executable($dir) ? @scandir($dir, SCANDIR_SORT_NONE) : false;
        if ($entries === false) { return hbr_unavailable($began, $interval); }
        foreach ($entries as $entry) {
            if (preg_match('/^[a-f0-9]{64}\.log$/D', $entry)) { $paths[] = $dir . '/' . $entry; }
        }
    }
    // Only aggregate a deduplicated device and signature in memory; never return identifiers.
    $devices = array();
    try {
        foreach ($paths as $path) {
            $identityKey = basename($path, '.log');
            if (!preg_match('/^[a-f0-9]{64}$/D', $identityKey)) { continue; }
            $identityLock = hbr_read_lock('identity', $identityKey);
            $sessionLock = null;
            try {
                $identity = hbr_read_row($path);
                if ($identity === null) { continue; } // Explicit cleanup can remove an old row.
                $sessionKey = $identity['session_key'] ?? '';
                if (!is_string($sessionKey) || !preg_match('/^[a-f0-9]{64}$/D', $sessionKey)) {
                    throw new RuntimeException('Invalid live session pointer');
                }
                $sessionPath = hbr_private_dir() . '/sessions/' . substr($sessionKey, 0, 2) . '/' . $sessionKey . '.log';
                // A just-created session has no session-lock stripe until its first heartbeat.
                // The held identity lock excludes registration/beat changes during this probe.
                $probe = hbr_read_row($sessionPath);
                if ($probe === null || ($probe['generation'] ?? 0) < 1) { continue; }
                $sessionLock = hbr_read_lock('session', $sessionKey);
                $session = hbr_read_row($sessionPath);
                if ($session === null || ($session['identity_key'] ?? null) !== $identityKey) { continue; }
                if (($session['version'] ?? null) !== 2 || ($session['state'] ?? '') !== 'active'
                    || !is_int($session['generation'] ?? null) || $session['generation'] < 1
                    || !is_string($session['registration_ip'] ?? null)
                    || filter_var($session['registration_ip'], FILTER_VALIDATE_IP) === false) { continue; }
                $issued = $session['issued_at'] ?? null;
                $lastSeen = $session['last_seen'] ?? null;
                if ((!is_int($issued) && !is_float($issued)) || !is_finite((float) $issued)
                    || !is_int($lastSeen) || $lastSeen <= 0) { continue; }
                $meta = $session['meta'] ?? null;
                if (!is_array($meta)) { continue; }
                $ssaid = $meta['ssaid'] ?? '';
                $uid = $meta['uid'] ?? '';
                if (!is_string($ssaid) || !preg_match('/^[a-f0-9]{8,32}$/D', $ssaid)
                    || trim($ssaid, '0') === '' || !is_string($uid) || !preg_match('/^[a-f0-9]{32}$/D', $uid)
                    || hash('sha256', $ssaid . '|' . $uid) !== $identityKey) { continue; }
                $now = $fixedClock ?? microtime(true);
                $age = $now - (float) $issued;
                if ($age < 0 || $age >= $ttl) { continue; }
                $sig = strtolower((string) ($meta['sig'] ?? ''));
                if (!preg_match('/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/D', $sig)) { $sig = 'nosig'; }
                // Reinstalls can leave several UID sessions. Count a physical SSAID once, latest first.
                $candidate = array('issued_at' => (float) $issued, 'signature' => $sig,
                    'tie' => $identityKey);
                $previous = $devices[$ssaid] ?? null;
                if ($previous === null || $candidate['issued_at'] > $previous['issued_at']
                    || ($candidate['issued_at'] === $previous['issued_at'] && strcmp($candidate['tie'], $previous['tie']) > 0)) {
                    $devices[$ssaid] = $candidate;
                }
            } finally {
                if ($sessionLock !== null) { hbr_unlock($sessionLock); }
                hbr_unlock($identityLock);
            }
        }
        $observed = $fixedClock ?? microtime(true);
        $branches = array();
        foreach ($devices as $device) {
            // A session may expire during a scan; never publish an already-stale device.
            $age = $observed - $device['issued_at'];
            if ($age < 0 || $age >= $ttl) { continue; }
            $sig = $device['signature'];
            $branches[$sig] = ($branches[$sig] ?? 0) + 1;
        }
        return array('available' => true, 'online_count' => array_sum($branches),
            'observed_at' => $observed, 'interval' => $interval, 'branches' => $branches);
    } catch (Throwable $error) {
        // Never turn an I/O/corruption failure into a misleading zero-online assertion.
        return hbr_unavailable($fixedClock ?? microtime(true), $interval);
    }
}
