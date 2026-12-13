<?php
/** Existing 30-minute aggregate job; live online count is never cached by this job. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') { http_response_code(403); echo "forbidden: cli only\n"; exit; }
require_once __DIR__ . '/conf.php';
require_once __DIR__ . '/stat_lib.php';
$dry = in_array('--dry', $argv, true);
$quiet = in_array('--quiet', $argv, true);
$lock = @fopen(DATA_DIR . '/stats_cache.lock', 'c');
if ($lock === false || !flock($lock, LOCK_EX | LOCK_NB)) {
    if (is_resource($lock)) { fclose($lock); }
    if (!$quiet) { echo "[stats] Another aggregate writer is running; preserving its cache.\n"; }
    exit(0);
}
$startedAt = microtime(true);
try {
    $data = stat_scan();
    if (!is_array($data) || !$data || ($data['stats_schema'] ?? 0) !== 2) {
        throw new RuntimeException('Invalid aggregate statistics result');
    }
    // The live endpoint calculates these on every request; never persist a stale online value.
    unset($data['online_count'], $data['online_observed_at']);
    $time = time();
    $payload = array('ts' => $time, 'time' => date('Y-m-d H:i:s', $time), 'data' => $data);
    if (!$dry && !stat_write_json_file(DATA_DIR . '/stats_cache.json', $payload)) {
        throw new RuntimeException('Atomic aggregate cache update failed');
    }
    if (!$quiet) {
        echo '[stats] ' . ($dry ? 'Dry result' : 'Updated aggregate cache') . '; installs=' . ($data['installs'] ?? '-')
            . '; elapsed_ms=' . (int) round((microtime(true) - $startedAt) * 1000) . "\n";
    }
} catch (Throwable $error) {
    fwrite(STDERR, '[stats] Failed; old aggregate cache preserved: ' . $error->getMessage() . "\n");
    exit(1);
} finally {
    flock($lock, LOCK_UN);
    fclose($lock);
}
