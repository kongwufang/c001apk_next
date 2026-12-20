<?php
/** Install beside conf.php/ip_lib.php. Independent report bearer and private event storage. */
declare(strict_types=1);
if (isset($_SERVER['SCRIPT_FILENAME']) && realpath((string) $_SERVER['SCRIPT_FILENAME']) === __FILE__) {
    http_response_code(404); exit;
}
require_once __DIR__ . '/conf.php';
require_once __DIR__ . '/ip_lib.php';
header_remove('Set-Cookie');

function rps_dir(): string { return rtrim((string) DATA_DIR, '/\\') . '/report'; }
function rps_mkdir(string $dir): void {
    if (!is_dir($dir) && !@mkdir($dir, 0700, true) && !is_dir($dir)) { throw new RuntimeException('storage unavailable'); }
}
function rps_init(): void {
    rps_mkdir(rps_dir());
    foreach (array('.htaccess' => "Require all denied\nDeny from all\n", 'index.html' => '') as $name => $text) {
        $f = @fopen(rps_dir() . '/' . $name, 'x');
        if ($f !== false) { @chmod(rps_dir() . '/' . $name, 0600); fwrite($f, $text); fclose($f); }
    }
}
function rps_write(string $path, array $row): void {
    rps_mkdir(dirname($path));
    $raw = json_encode($row, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR) . "\n";
    $tmp = dirname($path) . '/.' . bin2hex(random_bytes(12)) . '.tmp.log';
    $f = @fopen($tmp, 'xb');
    if ($f === false) { throw new RuntimeException('write unavailable'); }
    try {
        @chmod($tmp, 0600);
        $offset = 0;
        while ($offset < strlen($raw)) {
            $n = fwrite($f, substr($raw, $offset));
            if ($n === false || $n === 0) { throw new RuntimeException('write failed'); }
            $offset += $n;
        }
        if (!fflush($f)) { throw new RuntimeException('flush failed'); }
        if (function_exists('fsync') && !fsync($f)) { throw new RuntimeException('sync failed'); }
    } catch (Throwable $e) {
        fclose($f); @unlink($tmp); throw $e;
    }
    fclose($f);
    if (!@rename($tmp, $path)) { @unlink($tmp); throw new RuntimeException('replace failed'); }
    @chmod($path, 0600);
}
function rps_read(string $path): ?array {
    if (!is_file($path)) { return null; }
    $raw = @file_get_contents($path);
    if ($raw === false) { throw new RuntimeException('read failed'); }
    $row = json_decode($raw, true, 512, JSON_THROW_ON_ERROR);
    if (!is_array($row)) { throw new RuntimeException('invalid storage'); }
    return $row;
}
/** Hash-only storage means explicit re-requests mint fresh bearers; previous ones keep their TTL. */
function rps_mint(array $meta, int $now): array {
    rps_init();
    $token = 'r1.' . bin2hex(random_bytes(32));
    $key = hash('sha256', $token);
    $expiry = $now + 86400;
    rps_write(rps_dir() . '/sessions/' . substr($key, 0, 2) . '/' . $key . '.log',
        array('version' => 1, 'created_at' => $now, 'expires_at' => $expiry, 'meta' => $meta));
    return array('session' => $token, 'session_expires_at' => $expiry, 'time' => $now);
}
function rps_ip(array $server): string {
    $before = $_SERVER; $_SERVER = $server;
    try { return substr((string) cdn_client_ip(), 0, 64); } finally { $_SERVER = $before; }
}
function rps_response(int $status, int $now): array {
    return array('status' => $status, 'body' => array('code' => $status === 200 ? 0 : $status, 'time' => $now));
}
/** Pure adapter: body is bounded before JSON parsing and never used for paths or identity. */
function rps_dispatch(array $server, string $raw = '', ?int $now = null): array {
    $now = $now ?? time();
    $method = $server['REQUEST_METHOD'] ?? '';
    if (!in_array($method, array('GET', 'POST'), true)) { return rps_response(405, $now); }
    $token = $server['HTTP_SESSION'] ?? '';
    $function = $server['HTTP_FUNCTION'] ?? '';
    if (!is_string($token) || $token === '' || !is_string($function)
        || !preg_match('/^[a-z][a-z0-9_]{0,63}$/D', $function)) { return rps_response(400, $now); }
    if (strlen($raw) > 65536 || (isset($server['CONTENT_LENGTH']) && (float) $server['CONTENT_LENGTH'] > 65536)) {
        return rps_response(413, $now);
    }
    $payload = null;
    if ($method === 'POST' && $raw !== '') {
        try { $payload = json_decode($raw, false, 64, JSON_THROW_ON_ERROR); }
        catch (JsonException $e) { return rps_response(400, $now); }
        if (!is_object($payload)) { return rps_response(400, $now); }
    }
    if (!preg_match('/^r1\.[a-f0-9]{64}$/D', $token)) { return rps_response(401, $now); }
    $key = hash('sha256', $token);
    try {
        $session = rps_read(rps_dir() . '/sessions/' . substr($key, 0, 2) . '/' . $key . '.log');
        if ($session === null || !is_array($session['meta'] ?? null)
            || $now < (int) ($session['created_at'] ?? PHP_INT_MAX)
            || $now >= (int) ($session['expires_at'] ?? 0)) { return rps_response(401, $now); }
        $eventId = is_object($payload) ? ($payload->event_id ?? null) : null;
        if ($eventId !== null && (!is_string($eventId) || !preg_match('/^[a-zA-Z0-9_.:-]{1,128}$/D', $eventId))) {
            return rps_response(400, $now);
        }
        if ($function === 'szlmid_rotation' && is_object($payload)) {
            $result = $payload->result ?? null;
            $szlmid = $payload->szlmid ?? null;
            if (!in_array($result, array('success', 'failure', 'discarded'), true)
                || ($result === 'success' && (!is_string($szlmid) || trim($szlmid) === '' || strlen($szlmid) > 4096))
                || ($result !== 'success' && $szlmid !== null)) { return rps_response(400, $now); }
        }
        // Installation-scoped dedup survives report bearer refresh and heartbeat re-registration.
        $identityKey = hash('sha256', (string) ($session['meta']['ssaid'] ?? '') . '|' . (string) ($session['meta']['uid'] ?? ''));
        $eventKey = $eventId === null ? bin2hex(random_bytes(32)) : hash('sha256', $identityKey . '|' . $function . '|' . $eventId);
        $path = rps_dir() . '/events/' . substr($eventKey, 0, 2) . '/' . $eventKey . '.log';
        $lockPath = rps_dir() . '/locks/' . substr($eventKey, 0, 2) . '.lock.log';
        rps_mkdir(dirname($lockPath));
        $lock = @fopen($lockPath, 'c+');
        if ($lock === false) { throw new RuntimeException('lock unavailable'); }
        @chmod($lockPath, 0600);
        try {
            if (!flock($lock, LOCK_EX)) { throw new RuntimeException('lock unavailable'); }
            if (!is_file($path)) {
                rps_write($path, array('time' => date('Y-m-d H:i:s', $now), 'ts' => $now,
                    'function' => $function, 'ip' => rps_ip($server), 'meta' => $session['meta'], 'payload' => $payload));
            }
        } finally { flock($lock, LOCK_UN); fclose($lock); }
        return rps_response(200, $now);
    } catch (Throwable $e) { return rps_response(503, $now); }
}
function rps_serve(): void {
    $raw = '';
    // Read at most one byte above the limit, even with chunked input or a forged Content-Length.
    if (($_SERVER['REQUEST_METHOD'] ?? '') === 'POST') {
        $input = fopen('php://input', 'rb');
        if ($input !== false) { $raw = (string) stream_get_contents($input, 65537); fclose($input); }
    }
    $response = rps_dispatch($_SERVER, $raw);
    header_remove('Set-Cookie');
    header('Content-Type: application/json; charset=utf-8');
    header('Cache-Control: no-store, no-cache, must-revalidate');
    header('Pragma: no-cache');
    if ($response['status'] === 405) { header('Allow: GET, POST'); }
    http_response_code($response['status']);
    echo json_encode($response['body'], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
}
