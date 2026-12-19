<?php
/** Staged heartbeat v2 library. Install beside the existing c001apk conf/stat/ip libraries. */
declare(strict_types=1);

if (isset($_SERVER['SCRIPT_FILENAME']) && realpath((string) $_SERVER['SCRIPT_FILENAME']) === __FILE__) {
    http_response_code(404);
    header('Content-Type: text/plain; charset=utf-8');
    echo 'Not Found';
    exit;
}

// These are libraries only. Never include the old heartbeat or update entrypoint.
require_once __DIR__ . '/conf.php';
require_once __DIR__ . '/stat_lib.php';
require_once __DIR__ . '/ip_lib.php';
// conf.php currently has no cookies; suppress any future bootstrap/session side effects too.
header_remove('Set-Cookie');

function hbs_default_config(): array
{
    return array(
        'endpoint' => 'https://service.houlangs.cn/c001apk/heartbeat_endpoint/',
        'interval' => 30,
        'retry_count' => 3,
        'retry_interval' => 5,
        'session_ttl' => 30 * 86400,
        'commands' => array(),
    );
}

function hbs_private_dir(): string
{
    return rtrim((string) DATA_DIR, '/\\') . '/heartbeat_v2';
}

function hbs_mkdir(string $dir): void
{
    if (!is_dir($dir) && !@mkdir($dir, 0700, true) && !is_dir($dir)) {
        throw new RuntimeException('private storage unavailable');
    }
}

function hbs_storage_init(): void
{
    $dir = hbs_private_dir();
    hbs_mkdir($dir);
    // .log is also blocked by the existing vhost. Keep all config/session secrets in .log files.
    // These files help Apache; nginx still needs the documented ^~ /c001apk/data/ deny rule.
    foreach (array('.htaccess' => "Require all denied\nDeny from all\n", 'index.html' => '') as $name => $text) {
        $path = $dir . '/' . $name;
        if (!is_file($path)) {
            $fh = @fopen($path, 'x');
            if ($fh !== false) {
                @chmod($path, 0600);
                fwrite($fh, $text);
                fclose($fh);
            }
        }
    }
}

/** Same-directory temporary + rename: readers never see a partial row/config. Caller holds its stable lock. */
function hbs_atomic_json(string $path, array $value): void
{
    hbs_mkdir(dirname($path));
    $json = json_encode($value, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
    $tmp = dirname($path) . '/.' . bin2hex(random_bytes(12)) . '.tmp.log';
    $fh = @fopen($tmp, 'xb');
    if ($fh === false) {
        throw new RuntimeException('private write unavailable');
    }
    try {
        @chmod($tmp, 0600);
        $length = strlen($json);
        $offset = 0;
        while ($offset < $length) {
            $written = fwrite($fh, substr($json, $offset));
            if ($written === false || $written === 0) {
                throw new RuntimeException('private write failed');
            }
            $offset += $written;
        }
        if (!fflush($fh)) {
            throw new RuntimeException('private flush failed');
        }
        if (function_exists('fsync')) {
            fsync($fh);
        }
    } finally {
        fclose($fh);
    }
    if (!@rename($tmp, $path)) {
        @unlink($tmp);
        throw new RuntimeException('private replace failed');
    }
    @chmod($path, 0600);
}

function hbs_read_json(string $path): ?array
{
    if (!is_file($path)) {
        return null;
    }
    $raw = @file_get_contents($path);
    if ($raw === false) {
        throw new RuntimeException('private read failed');
    }
    $value = json_decode($raw, true, 512, JSON_THROW_ON_ERROR);
    if (!is_array($value)) {
        throw new RuntimeException('invalid private data');
    }
    return $value;
}

function hbs_nonnegative_int(array $config, string $key): int
{
    if (!isset($config[$key]) || !is_int($config[$key]) || $config[$key] < 0) {
        throw new RuntimeException('invalid configuration');
    }
    return $config[$key];
}

function hbs_validate_config(array $config): array
{
    $known = array_keys(hbs_default_config());
    if (array_diff(array_keys($config), $known)) {
        throw new RuntimeException('unknown configuration key');
    }
    $config = array_replace(hbs_default_config(), $config);
    $url = $config['endpoint'];
    $parts = is_string($url) ? parse_url($url) : false;
    if (!is_string($url) || strlen($url) > 2048 || preg_match('/[\x00-\x20\x7f]/', $url)
        || filter_var($url, FILTER_VALIDATE_URL) === false || !is_array($parts)
        || strtolower((string) ($parts['scheme'] ?? '')) !== 'https' || empty($parts['host'])
        || isset($parts['user']) || isset($parts['pass']) || isset($parts['fragment'])) {
        throw new RuntimeException('endpoint must be a full HTTPS URL');
    }
    // No policy ceiling or old timing clamp. Only PHP's native nonnegative integer representation applies.
    hbs_nonnegative_int($config, 'interval');
    hbs_nonnegative_int($config, 'retry_count');
    hbs_nonnegative_int($config, 'retry_interval');
    hbs_nonnegative_int($config, 'session_ttl');
    if (!is_array($config['commands']) || array_values($config['commands']) !== $config['commands']) {
        throw new RuntimeException('commands must be a list');
    }
    $ids = array();
    $clean = array();
    foreach ($config['commands'] as $command) {
        if (!is_array($command) || array_diff(array_keys($command), array('id', 'type', 'title', 'message', 'target', 'enabled', 'expires_at', 'szlmid'))) {
            throw new RuntimeException('invalid command');
        }
        $id = $command['id'] ?? null;
        if (!is_string($id) || !preg_match('/^[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,127}$/D', $id)
            || strpos($id, 'hbs-') === 0 || isset($ids[$id])) {
            throw new RuntimeException('command IDs must be unique and must not start hbs-');
        }
        $ids[$id] = true;
        if (!in_array($command['type'] ?? null, array('register', 'offline', 'refresh_notice', 'check_update', 'broadcast', 'exit', 'set_szlmid'), true)) {
            throw new RuntimeException('invalid command type');
        }
        if ($command['type'] === 'set_szlmid') {
            $szlmid = $command['szlmid'] ?? null;
            if (!is_string($szlmid) || strlen($szlmid) < 1 || strlen($szlmid) > 4096
                || preg_match('/[^\x21-\x7e]|;/', $szlmid)) {
                throw new RuntimeException('invalid command szlmid');
            }
        } elseif (array_key_exists('szlmid', $command)) {
            throw new RuntimeException('unexpected command szlmid');
        }
        foreach (array('title' => 256, 'message' => 8192) as $field => $limit) {
            if (isset($command[$field]) && (!is_string($command[$field]) || strlen($command[$field]) > $limit)) {
                throw new RuntimeException('invalid command text');
            }
        }
        if (isset($command['enabled']) && !is_bool($command['enabled'])) {
            throw new RuntimeException('invalid command enabled');
        }
        if (isset($command['expires_at']) && (!is_int($command['expires_at']) || $command['expires_at'] < 0)) {
            throw new RuntimeException('invalid command expiry');
        }
        $target = $command['target'] ?? null;
        if (!is_array($target) || array_diff(array_keys($target), array('ssaids', 'uids', 'all'))) {
            throw new RuntimeException('explicit command target required');
        }
        if (isset($target['all']) && !is_bool($target['all'])) {
            throw new RuntimeException('target all must be boolean');
        }
        $hasTarget = ($target['all'] ?? false) === true;
        foreach (array('ssaids' => '/^[a-f0-9]{8,32}$/D', 'uids' => '/^[a-f0-9]{32}$/D') as $field => $pattern) {
            $values = $target[$field] ?? array();
            if (!is_array($values) || array_values($values) !== $values) {
                throw new RuntimeException('target must be a list');
            }
            foreach ($values as $value) {
                if (!is_string($value) || !preg_match($pattern, $value)) {
                    throw new RuntimeException('targets must be exact lowercase hex IDs');
                }
                $hasTarget = true;
            }
        }
        if (!$hasTarget) {
            throw new RuntimeException('empty command target');
        }
        $clean[] = $command;
    }
    $config['commands'] = $clean;
    return $config;
}

function hbs_config(): array
{
    $config = hbs_read_json(hbs_private_dir() . '/config.log');
    return hbs_validate_config($config ?? array());
}

/** No fixed short expiry: changing to a day interval cannot expire a valid sleeping session. */
function hbs_saturating_seconds(float $seconds): int
{
    return $seconds >= PHP_INT_MAX ? PHP_INT_MAX : (int) ceil($seconds);
}

function hbs_retention(array $config, int $lastInterval = 0): int
{
    $retryBudget = ((float) $config['retry_count'] + 1.0) * (float) $config['retry_interval'];
    return max($config['session_ttl'], 7 * 86400,
        hbs_saturating_seconds(2.0 * max($config['interval'], $lastInterval) + $retryBudget));
}

function hbs_expiry(int $now, int $retention): int
{
    return $retention > PHP_INT_MAX - $now ? PHP_INT_MAX : $now + $retention;
}

function hbs_header(array $server, string $key, int $max): string
{
    $value = isset($server[$key]) && is_string($server[$key]) ? $server[$key] : '';
    $value = preg_replace('/[\x00-\x1f\x7f]/', '', $value);
    return substr(trim((string) $value), 0, $max);
}

function hbs_ip(array $server): string
{
    // The shared CDN helper reads $_SERVER. Keep the adapter explicit for isolated dispatch tests.
    $before = $_SERVER;
    $_SERVER = $server;
    try {
        $ip = cdn_client_ip();
        return is_string($ip) ? substr($ip, 0, 64) : '';
    } finally {
        $_SERVER = $before;
    }
}

/** Compare addresses, not textual spelling; IPv4-mapped IPv6 is the same IPv4 peer. */
function hbs_normalize_ip(string $ip): string
{
    $ip = trim($ip);
    if (filter_var($ip, FILTER_VALIDATE_IP) === false) {
        return '';
    }
    $packed = inet_pton($ip);
    if ($packed === false) {
        return '';
    }
    if (strlen($packed) === 16 && substr($packed, 0, 12) === str_repeat("\x00", 10) . "\xff\xff") {
        $packed = substr($packed, 12);
    }
    $canonical = inet_ntop($packed);
    return $canonical === false ? '' : strtolower($canonical);
}

/** Return the old access-row metadata snapshot; later skinny requests never overwrite it. */
function hbs_metadata(array $server): array
{
    $uid = strtolower(hbs_header($server, 'HTTP_X_APP_USERRANDOMID', 64));
    $ssaid = strtolower(hbs_header($server, 'HTTP_X_CLIENT_SSAID', 64));
    $ua = hbs_header($server, 'HTTP_USER_AGENT', 512);
    $network = $server['HTTP_X_CLIENT_NETWORK'] ?? '';
    if (!preg_match('/^[a-f0-9]{32}$/D', $uid)) {
        throw new InvalidArgumentException('bad uid');
    }
    if (!preg_match('/^[a-f0-9]{8,32}$/D', $ssaid)) {
        throw new InvalidArgumentException('missing ssaid');
    }
    if (!is_string($network) || !in_array($network, array('cellular', 'non_cellular'), true)) {
        throw new InvalidArgumentException('bad network');
    }
    $platform = strtolower(hbs_header($server, 'HTTP_X_CLIENT_PLATFORM', 16)) === 'windows' ? 'windows' : 'android';
    if ($platform === 'windows') {
        $validUa = strpos($ua, 'c001apk-flutter/') === 0;
    } else {
        $validUa = strpos($ua, 'Dalvik/') === 0 && strpos($ua, 'okhttp/') !== false;
    }
    if (!$validUa) {
        throw new InvalidArgumentException('ua not app');
    }
    $lower = strtolower($ua);
    foreach (array('mozilla', 'chrome', 'safari', 'firefox', 'curl', 'wget', 'python', 'requests',
        'java/', 'okhttp/2', 'go-http-client', 'axios', 'dart/dio', 'headless', 'crawler', 'spider', 'bot/') as $word) {
        if (strpos($lower, $word) !== false) {
            throw new InvalidArgumentException('ua blocked');
        }
    }
    $meta = array(
        'api' => hbs_header($server, 'HTTP_X_CLIENT_API', 64),
        'improve' => hbs_header($server, 'HTTP_X_CLIENT_IMPROVE', 8),
        'uid' => $uid,
        'ua' => $ua,
        'app_ver' => hbs_header($server, 'HTTP_X_CLIENT_VERSION', 64),
        'app_code' => hbs_header($server, 'HTTP_X_CLIENT_CODE', 32),
        'install_source' => hbs_header($server, 'HTTP_X_INSTALL_SOURCE', 128),
        'install_origin' => hbs_header($server, 'HTTP_X_INSTALL_ORIGIN', 128),
        'platform' => $platform,
        'ssaid' => $ssaid,
        'install_time' => hbs_header($server, 'HTTP_X_INSTALL_TIME', 32),
        'update_time' => hbs_header($server, 'HTTP_X_UPDATE_TIME', 32),
        'sig' => strtolower(hbs_header($server, 'HTTP_X_APP_SIGNATURE', 128)), // Log only, never an admission rule.
        'network' => $network,
    );
    // Optional non-identity feature negotiation. Never let sanitization turn an invalid
    // token into a supported capability, or trust a skinny request to upgrade a session.
    $capabilities = $server['HTTP_X_HEARTBEAT_CAPABILITIES'] ?? null;
    if (is_string($capabilities) && strlen($capabilities) <= 4096
        && !preg_match('/[^\x20-\x7e]/', $capabilities)) {
        $tokens = array_map('trim', explode(',', $capabilities));
        $meta['heartbeat_capabilities'] = in_array('set_szlmid', $tokens, true) ? array('set_szlmid') : array();
    }
    return $meta;
}

function hbs_stat_touch(array $meta, string $ip): string
{
    $model = '';
    if (preg_match('/#Build;\s*([^;]+);\s*([^;]+);/', $meta['ua'], $match)) {
        $model = trim($match[1] . ' ' . $match[2]);
    }
    $system = '';
    if (preg_match('/Android\s+([0-9.]+)/', $meta['ua'], $match)) {
        $system = 'Android ' . $match[1];
    }
    try {
        return (string) @stat_touch($meta['uid'], stat_ip_key($ip), array(
            'model' => $model,
            'system' => $system,
            'version' => $meta['app_code'] !== '' ? $meta['app_ver'] . '(' . $meta['app_code'] . ')' : $meta['app_ver'],
            'source' => $meta['install_source'],
            'ss' => $meta['ssaid'],
        ));
    } catch (Throwable $error) {
        return 'io'; // As with the old endpoint, optional statistics cannot block the transport.
    }
}

function hbs_row_path(string $kind, string $key): string
{
    if (!in_array($kind, array('identities', 'sessions'), true) || !preg_match('/^[a-f0-9]{64}$/D', $key)) {
        throw new RuntimeException('invalid storage key');
    }
    return hbs_private_dir() . '/' . $kind . '/' . substr($key, 0, 2) . '/' . $key . '.log';
}

function hbs_lock(string $kind, string $key)
{
    if (!in_array($kind, array('identity', 'session'), true) || !preg_match('/^[a-f0-9]{64}$/D', $key)) {
        throw new RuntimeException('invalid lock key');
    }
    // Stable 256-way lock striping: row renames never replace the inode being flock'ed.
    $path = hbs_private_dir() . '/locks/' . $kind . '-' . substr($key, 0, 2) . '.lock.log';
    hbs_mkdir(dirname($path));
    $fh = @fopen($path, 'c+');
    if ($fh === false) {
        throw new RuntimeException('lock unavailable');
    }
    @chmod($path, 0600);
    if (!flock($fh, LOCK_EX)) {
        fclose($fh);
        throw new RuntimeException('lock unavailable');
    }
    return $fh;
}

function hbs_unlock($fh): void
{
    flock($fh, LOCK_UN);
    fclose($fh);
}

/** No bearer token, token hash, session ID, or nonce is written to access/reject/register logs. */
function hbs_log(string $path, array $row): void
{
    $json = json_encode($row, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR) . "\n";
    hbs_mkdir(dirname($path));
    // The old heartbeat uses FILE_APPEND|LOCK_EX on this same inode. Match that lock,
    // keep it for the entire line, and handle partial writes without interleaving rows.
    $handle = @fopen($path, 'ab');
    if ($handle === false) {
        throw new RuntimeException('log unavailable');
    }
    $locked = false;
    $initialSize = null;
    try {
        if (!flock($handle, LOCK_EX)) { throw new RuntimeException('log lock unavailable'); }
        $locked = true;
        $info = fstat($handle);
        if ($info === false) { throw new RuntimeException('log size unavailable'); }
        $initialSize = $info['size'];
        $offset = 0;
        $length = strlen($json);
        while ($offset < $length) {
            $written = fwrite($handle, substr($json, $offset));
            if ($written === false || $written === 0) { throw new RuntimeException('log write failed'); }
            $offset += $written;
        }
        if (!fflush($handle)) { throw new RuntimeException('log flush failed'); }
        @chmod($path, 0600);
    } catch (Throwable $error) {
        // A failed short append must not leave a half-line that a later legacy writer joins.
        // No other writer can have appended since initialSize while this inode remains locked.
        if ($locked && $initialSize !== null) { @ftruncate($handle, $initialSize); @fflush($handle); }
        throw $error;
    } finally {
        if ($locked) { flock($handle, LOCK_UN); }
        fclose($handle);
    }
}

function hbs_access_row(array $meta, array $server, int $now, int $interval, string $src): array
{
    // Keep heartbeat/index.php's field names and value types. Identity/installation fields
    // come exclusively from the registered session, never from a skinny request's headers.
    return array(
        'api' => (string) ($meta['api'] ?? ''),
        'improve' => (string) ($meta['improve'] ?? ''),
        'time' => date('Y-m-d H:i:s', $now),
        'ts' => $now,
        'ip' => hbs_ip($server),
        'uid' => (string) $meta['uid'],
        'ua' => (string) $meta['ua'],
        'app_ver' => (string) ($meta['app_ver'] ?? ''),
        'app_code' => (string) ($meta['app_code'] ?? ''),
        'install_source' => (string) ($meta['install_source'] ?? ''),
        'install_origin' => (string) ($meta['install_origin'] ?? ''),
        'platform' => (string) ($meta['platform'] ?? 'android'),
        'ssaid' => (string) $meta['ssaid'],
        'install_time' => (string) ($meta['install_time'] ?? ''),
        'update_time' => (string) ($meta['update_time'] ?? ''),
        'sig' => (string) ($meta['sig'] ?? ''),
        'src' => $src,
        'iv' => $interval,
        'remote' => hbs_header($server, 'REMOTE_ADDR', 64),
        'xff' => hbs_header($server, 'HTTP_X_FORWARDED_FOR', 1024),
        // Extra fields are additive; old statistics continue to use src/ssaid/sig/iv.
        'hb_protocol' => 2,
        'network' => (string) ($meta['network'] ?? ''),
    );
}

/** Use the original shared access log after requestid has resolved a verified device session. */
function hbs_log_heartbeat(array $session, array $server, int $now, int $interval): void
{
    hbs_log(rtrim((string) DATA_DIR, '/\\') . '/access-' . date('Ymd', $now) . '.log',
        hbs_access_row($session['meta'], $server, $now, $interval, 'beat'));
}

function hbs_token(string $sessionId): string
{
    return 'v2.' . $sessionId . '.' . bin2hex(random_bytes(32));
}

function hbs_token_parts(string $token): ?array
{
    if (!preg_match('/^v2\.([a-f0-9]{32})\.([a-f0-9]{64})$/D', $token, $match)) {
        return null;
    }
    return array('id' => $match[1], 'key' => hash('sha256', $match[1]), 'hash' => hash('sha256', $token));
}

function hbs_register_response(array $config, string $token, int $now): array
{
    return array('code' => 0, 'time' => $now, 'endpoint' => $config['endpoint'], 'requestid' => $token,
        'interval' => $config['interval'], 'retry_count' => $config['retry_count'], 'retry_interval' => $config['retry_interval']);
}

/** Opt-in only; report bearer is independent of the rotating heartbeat requestid. */
function hbs_report_session(array $server, array $meta, int $now): array
{
    if (($server['HTTP_X_REQUEST_SESSION'] ?? '') !== 'true') {
        return array();
    }
    require_once __DIR__ . '/report_session_lib.php';
    // Heartbeat command negotiation is not part of the independent report snapshot.
    unset($meta['heartbeat_capabilities']);
    return rps_mint($meta, $now);
}

function hbs_token_ttl(array $config): float
{
    return $config['interval'] === 0 ? 10.0 : $config['interval'] * 1.5;
}

function hbs_register(array $server, array $config, float $clock): array
{
    $now = (int) floor($clock);
    $meta = hbs_metadata($server);
    $registrationIp = hbs_normalize_ip(hbs_ip($server));
    if ($registrationIp === '') {
        throw new InvalidArgumentException('missing client ip');
    }
    // Same exact installation registration replaces its session without scanning a directory.
    $identityKey = hash('sha256', $meta['ssaid'] . '|' . $meta['uid']);
    $lock = hbs_lock('identity', $identityKey);
    try {
        $identityPath = hbs_row_path('identities', $identityKey);
        $identity = hbs_read_json($identityPath) ?? array();
        // Optional report storage must be ready before superseding any existing heartbeat.
        $reportFields = hbs_report_session($server, $meta, $now);
        if (isset($identity['session_key']) && preg_match('/^[a-f0-9]{64}$/D', $identity['session_key'])) {
            $oldKey = $identity['session_key'];
            $oldLock = hbs_lock('session', $oldKey);
            try {
                $oldPath = hbs_row_path('sessions', $oldKey);
                $old = hbs_read_json($oldPath);
                if ($old !== null) {
                    // Recover delivery records if a prior request stopped between the two atomic writes.
                    $identity['delivered'] = array_replace($identity['delivered'] ?? array(), $old['delivered'] ?? array());
                    $old['state'] = 'superseded';
                    hbs_atomic_json($oldPath, $old);
                }
            } finally {
                hbs_unlock($oldLock);
            }
        }
        $sessionId = bin2hex(random_bytes(16));
        $newKey = hash('sha256', $sessionId);
        $token = hbs_token($sessionId);
        $session = array(
            'version' => 2,
            'identity_key' => $identityKey,
            'state' => 'active',
            'meta' => $meta,
            'registration_ip' => $registrationIp,
            'created_at' => $now,
            'last_seen' => $now,
            'expires_at' => hbs_expiry($now, hbs_retention($config)),
            'issued_at' => $clock,
            'current_hash' => hash('sha256', $token),
            'settings' => array_intersect_key($config, array_flip(array('interval', 'retry_count', 'retry_interval'))),
            'generation' => 0,
            'delivered' => $identity['delivered'] ?? array(),
            'stat_day' => '',
        );
        hbs_stat_touch($meta, hbs_ip($server));
        $session['stat_day'] = date('Ymd', $now);
        hbs_atomic_json(hbs_row_path('sessions', $newKey), $session);
        $identity['session_key'] = $newKey;
        $identity['last_seen'] = $now;
        $identity['expires_at'] = $session['expires_at'];
        $identity['delivered'] = is_array($identity['delivered'] ?? null) ? $identity['delivered'] : array();
        hbs_atomic_json($identityPath, $identity);
        // A separate file prevents the old aggregator from treating registration as update acceptance.
        hbs_log(hbs_private_dir() . '/register-' . date('Ymd', $now) . '.log',
            hbs_access_row($meta, $server, $now, $config['interval'], 'beat_register'));
        return array('status' => 200, 'body' => array_merge(hbs_register_response($config, $token, $now), $reportFields));
    } finally {
        hbs_unlock($lock);
    }
}

function hbs_conflict(string $token, int $now): array
{
    // Deterministic for the same rejected bearer, but never expose the bearer itself.
    $id = 'hbs-register-' . substr(hash_hmac('sha256', $token, (string) STATS_KEY), 0, 24);
    return array('status' => 409, 'body' => array('code' => 409, 'time' => $now,
        'commands' => array(array('id' => $id, 'type' => 'register'))));
}

function hbs_pick_commands(array $config, array $meta, array $delivered, int $now): array
{
    $commands = array();
    foreach ($config['commands'] as $command) {
        if (($command['enabled'] ?? true) === false || (isset($command['expires_at']) && $command['expires_at'] <= $now)
            || isset($delivered[$command['id']])) {
            continue;
        }
        if ($command['type'] === 'set_szlmid'
            && (!is_array($meta['heartbeat_capabilities'] ?? null)
                || !in_array('set_szlmid', $meta['heartbeat_capabilities'], true))) {
            continue;
        }
        $target = $command['target'];
        if (($target['all'] ?? false) !== true && !in_array($meta['ssaid'], $target['ssaids'] ?? array(), true)
            && !in_array($meta['uid'], $target['uids'] ?? array(), true)) {
            continue;
        }
        $commands[] = array_intersect_key($command, array_flip(array('id', 'type', 'title', 'message', 'szlmid')));
    }
    return $commands;
}

function hbs_beat(array $server, array $config, float $clock): array
{
    $now = (int) floor($clock);
    // Device headers/cookies are ignored; X-Request-Session is a separate exact opt-in.
    $token = isset($server['HTTP_REQUESTID']) && is_string($server['HTTP_REQUESTID']) ? $server['HTTP_REQUESTID'] : '';
    $parts = hbs_token_parts($token);
    if ($parts === null) {
        return hbs_conflict($token, $now);
    }
    $path = hbs_row_path('sessions', $parts['key']);
    // Read once to locate the installation lock, then re-read under both locks. No scans or token indexes.
    $probe = hbs_read_json($path);
    if ($probe === null || !preg_match('/^[a-f0-9]{64}$/D', (string) ($probe['identity_key'] ?? ''))) {
        return hbs_conflict($token, $now);
    }
    $identityKey = $probe['identity_key'];
    $identityLock = hbs_lock('identity', $identityKey);
    $sessionLock = null;
    try {
        $sessionLock = hbs_lock('session', $parts['key']);
        $session = hbs_read_json($path);
        $identityPath = hbs_row_path('identities', $identityKey);
        $identity = hbs_read_json($identityPath);
        if ($session === null || $identity === null || ($identity['session_key'] ?? '') !== $parts['key']
            || in_array($session['state'] ?? '', array('superseded', 'expired'), true)) {
            return hbs_conflict($token, $now);
        }
        // Enforce both the recorded expiry and a larger newly-configured interval/retry allowance.
        $expiry = max((int) ($session['expires_at'] ?? 0),
            hbs_expiry((int) $session['last_seen'], hbs_retention($config, (int) $session['settings']['interval'])));
        $age = $clock - (float) ($session['issued_at'] ?? 0);
        if ($expiry < $now || $age < 0 || $age >= hbs_token_ttl($config)) {
            return hbs_conflict($token, $now);
        }
        // Tokens are single-use. A consumed token always requests re-registration, even after a lost response.
        if (($session['state'] ?? '') !== 'active' || !hash_equals((string) $session['current_hash'], $parts['hash'])) {
            return hbs_conflict($token, $now);
        }
        // Check the trusted client address only after verifying the bearer. A mismatched
        // request must not consume/rotate the token, touch device statistics, or deliver commands.
        $currentIp = hbs_normalize_ip(hbs_ip($server));
        $registeredIp = isset($session['registration_ip']) && is_string($session['registration_ip'])
            ? hbs_normalize_ip($session['registration_ip']) : '';
        if ($registeredIp === '' || $currentIp === '' || $registeredIp !== $currentIp) {
            // Pre-rule sessions have no bound IP; require one real registration rather than
            // silently binding an arbitrary first heartbeat source.
            return hbs_conflict($token, $now);
        }
        $meta = $session['meta'];
        $identity['delivered'] = array_replace($identity['delivered'] ?? array(), $session['delivered'] ?? array());
        $commands = hbs_pick_commands($config, $meta, $identity['delivered'], $now);
        $nextToken = hbs_token($parts['id']);
        // Mint before consuming requestid: report storage failure leaves the bearer retryable.
        $body = array_merge(array('code' => 0, 'requestid' => $nextToken), hbs_report_session($server, $meta, $now));
        foreach (array('interval', 'retry_count', 'retry_interval') as $key) {
            if (($session['settings'][$key] ?? null) !== $config[$key]) {
                $body[$key] = $config[$key];
            }
        }
        if ($commands) {
            $body['commands'] = $commands;
        }
        $response = array('status' => 200, 'body' => $body);
        $session['generation']++;
        unset($session['previous_hash'], $session['previous_response']); // Safe when replacing an earlier staged row.
        $session['current_hash'] = hash('sha256', $nextToken);
        $session['issued_at'] = $clock;
        $session['last_seen'] = $now;
        $session['expires_at'] = hbs_expiry($now, hbs_retention($config, (int) $session['settings']['interval']));
        $session['settings'] = array_intersect_key($config, array_flip(array('interval', 'retry_count', 'retry_interval')));
        foreach ($commands as $command) {
            // Persist across registration too: an offline/register command ID does not form a reconnect loop.
            $identity['delivered'][$command['id']] = $now;
            if (in_array($command['type'], array('register', 'offline', 'exit'), true)) {
                $session['state'] = $command['type'];
            }
        }
        $session['delivered'] = $identity['delivered'];
        $identity['last_seen'] = $now;
        $identity['expires_at'] = $session['expires_at'];
        // Full attributes touch only at registration and once per calendar day thereafter.
        // Existing stat_touch preserves f/quota and SSAID rules; no hand-edited old rows.
        if (($session['stat_day'] ?? '') !== date('Ymd', $now)) {
            hbs_stat_touch($meta, hbs_ip($server));
            $session['stat_day'] = date('Ymd', $now);
        }
        // Consume the token before any output. A duplicate always returns409 and cannot double-log/control.
        hbs_atomic_json($path, $session);
        hbs_atomic_json($identityPath, $identity);
        hbs_log_heartbeat($session, $server, $now, $config['interval']);
        return $response;
    } finally {
        if ($sessionLock !== null) {
            hbs_unlock($sessionLock);
        }
        hbs_unlock($identityLock);
    }
}

/** Pure transport adapter for CLI fixtures. All errors deliberately avoid echoing bearer/config details. */
function hbs_dispatch(string $action, array $server, ?float $clock = null): array
{
    $clock = $clock ?? microtime(true);
    $now = (int) floor($clock);
    if (($server['REQUEST_METHOD'] ?? '') !== 'GET') {
        return array('status' => 405, 'body' => array('code' => 405, 'time' => $now));
    }
    try {
        hbs_storage_init();
        $config = hbs_config();
        if ($action === 'register') {
            return hbs_register($server, $config, $clock);
        }
        if ($action === 'beat') {
            return hbs_beat($server, $config, $clock);
        }
        return array('status' => 404, 'body' => array('code' => 404, 'time' => $now));
    } catch (InvalidArgumentException $error) {
        return array('status' => 400, 'body' => array('code' => 400, 'time' => $now));
    } catch (Throwable $error) {
        // No error text or stack trace: never expose private session/configuration details.
        return array('status' => 503, 'body' => array('code' => 503, 'time' => $now));
    }
}

function hbs_serve(string $action): void
{
    $response = hbs_dispatch($action, $_SERVER);
    header_remove('Set-Cookie');
    header('Content-Type: application/json; charset=utf-8');
    header('Cache-Control: no-store, no-cache, must-revalidate');
    header('Pragma: no-cache');
    if ($response['status'] === 405) {
        header('Allow: GET');
    }
    http_response_code($response['status']);
    echo json_encode($response['body'], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
}

/** Explicit maintenance only. Never invoked by either request endpoint. Stable lock files are retained. */
function hbs_cleanup(?int $now = null, bool $delete = false): array
{
    $now = $now ?? time();
    hbs_storage_init();
    $config = hbs_config();
    $result = array('sessions' => 0, 'identities' => 0, 'deleted' => $delete);
    foreach (array('sessions' => 'session', 'identities' => 'identity') as $kind => $lockKind) {
        foreach (glob(hbs_private_dir() . '/' . $kind . '/*/*.log') ?: array() as $path) {
            $key = basename($path, '.log');
            if (!preg_match('/^[a-f0-9]{64}$/D', $key)) {
                continue;
            }
            $lock = hbs_lock($lockKind, $key);
            try {
                $row = hbs_read_json($path);
                if ($row === null) {
                    continue;
                }
                $lastInterval = $kind === 'sessions' ? (int) ($row['settings']['interval'] ?? 0) : 0;
                $expiry = max((int) ($row['expires_at'] ?? 0),
                    hbs_expiry((int) ($row['last_seen'] ?? 0), hbs_retention($config, $lastInterval)));
                if ($expiry < $now) {
                    $result[$kind]++;
                    if ($delete && !@unlink($path)) {
                        throw new RuntimeException('cleanup delete failed');
                    }
                }
            } finally {
                hbs_unlock($lock);
            }
        }
    }
    return $result;
}
