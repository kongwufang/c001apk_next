<?php
/** Isolated aggregate-writer serialization; no production cron or cache touched. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') { http_response_code(404); exit; }
$root = sys_get_temp_dir() . '/hbr-cache-job-' . bin2hex(random_bytes(10));
mkdir($root . '/data', 0700, true);
function hc_remove(string $path): void {
    if (!is_dir($path) || is_link($path)) { unlink($path); return; }
    foreach (new DirectoryIterator($path) as $p) { if (!$p->isDot()) { hc_remove($p->getPathname()); } }
    rmdir($path);
}
$processes = array();
register_shutdown_function(function () use ($root, &$processes) {
    foreach ($processes as $p) { if (is_resource($p)) { proc_terminate($p); proc_close($p); } }
    $real = realpath($root);
    if ($real !== false && dirname($real) === realpath(sys_get_temp_dir()) && basename($real) === basename($root)
        && strpos(basename($real), 'hbr-cache-job-') === 0 && !is_link($root)) { hc_remove($real); }
});
$checks = 0;
function hc_check($ok, string $why): void { $GLOBALS['checks']++; if (!$ok) { throw new RuntimeException($why); } }
copy(dirname(__DIR__) . '/stats_compute.php', $root . '/stats_compute.php');
file_put_contents($root . '/conf.php', '<?php define("DATA_DIR",__DIR__."/data");');
file_put_contents($root . '/stat_lib.php', <<<'PHP'
<?php
function stat_scan() {
    if (is_file(DATA_DIR . '/must-not-scan')) { throw new RuntimeException('Lock failed to exclude overlapping writer'); }
    if (is_file(DATA_DIR . '/fail')) { throw new RuntimeException('Fixture scan failed'); }
    file_put_contents(DATA_DIR . '/scans.log', "scan\n", FILE_APPEND | LOCK_EX);
    return array('stats_schema'=>2,'installs'=>7,'beat_interval'=>1,'online_count'=>999,'online_observed_at'=>1);
}
function stat_write_json_file($file,$value) {
    $tmp=$file.'.'.bin2hex(random_bytes(8)).'.tmp.log';
    if (file_put_contents($tmp,json_encode($value),LOCK_EX)===false) return false;
    return rename($tmp,$file);
}
PHP
);
function hc_run(string $root, array $args = array()): array {
    $n = bin2hex(random_bytes(4));
    $stdout = $root . '/' . $n . '.out'; $stderr = $root . '/' . $n . '.err';
    $pipes = array();
    $process = proc_open(array_merge(array(PHP_BINARY, $root . '/stats_compute.php'), $args),
        array(0 => array('file', '/dev/null', 'r'), 1 => array('file', $stdout, 'w'), 2 => array('file', $stderr, 'w')), $pipes);
    if (!is_resource($process)) { throw new RuntimeException('Cannot start cache test child'); }
    $GLOBALS['processes'][] = $process;
    $rc = proc_close($process);
    return array('exit' => $rc, 'out' => file_get_contents($stdout), 'err' => file_get_contents($stderr));
}
try {
    $cache = $root . '/data/stats_cache.json';
    file_put_contents($cache, '{"ts":1,"data":{"stats_schema":2,"installs":1}}');
    $original = file_get_contents($cache);
    $lock = fopen($root . '/data/stats_cache.lock', 'c');
    hc_check(flock($lock, LOCK_EX), 'Parent lock failed');
    file_put_contents($root . '/data/must-not-scan', '1');
    $result = hc_run($root);
    hc_check($result['exit'] === 0 && strpos($result['out'], 'Another aggregate writer') !== false, 'Overlapping writer did not skip safely');
    hc_check(file_get_contents($cache) === $original && !is_file($root . '/data/scans.log'), 'Overlap mutated cache or scanned');
    unlink($root . '/data/must-not-scan'); flock($lock, LOCK_UN); fclose($lock);
    $result = hc_run($root, array('--dry'));
    hc_check($result['exit'] === 0 && file_get_contents($cache) === $original, 'Dry run changed aggregate cache');
    $result = hc_run($root, array('--quiet'));
    hc_check($result['exit'] === 0 && $result['out'] === '', 'Quiet job failed');
    $payload = json_decode(file_get_contents($cache), true, 512, JSON_THROW_ON_ERROR);
    hc_check($payload['data']['installs'] === 7 && $payload['ts'] > 1, 'Aggregate publication invalid');
    hc_check(!isset($payload['data']['online_count']) && !isset($payload['data']['online_observed_at']), 'Live count must not enter half-hour cache');
    $beforeFailure = file_get_contents($cache);
    file_put_contents($root . '/data/fail', '1');
    $result = hc_run($root, array('--quiet'));
    hc_check($result['exit'] === 1 && file_get_contents($cache) === $beforeFailure, 'Failed scan replaced last good cache');
    hc_check(strpos($result['err'], 'old aggregate cache preserved') !== false, 'Failure did not preserve contract');
    hc_check(glob($cache . '.*.tmp.log') === array(), 'Temporary cache writer file leaked');
    echo 'PASS ' . $checks . " assertions; aggregate cache writer serialization/dry/failure; isolated fixture removed.\n";
} catch (Throwable $error) {
    fwrite(STDERR, $error->getMessage() . "\n" . $error->getTraceAsString() . "\n"); exit(1);
}
