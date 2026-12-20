<?php
/** CLI-only isolated parallel report retry test; no network or production files. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') { http_response_code(404); exit; }
if (($argv[1] ?? '') === '--worker') {
    $job = json_decode((string) stream_get_contents(STDIN), true, 512, JSON_THROW_ON_ERROR);
    require $job['root'] . '/report_session_lib.php';
    $reply = rps_dispatch(array('REQUEST_METHOD' => 'POST', 'HTTP_SESSION' => $job['token'],
        'HTTP_FUNCTION' => 'szlmid_rotation', 'REMOTE_ADDR' => '203.0.113.4'),
        '{"event_id":"concurrent-same-event","result":"success","szlmid":"new-id"}', 2000000001);
    echo json_encode($reply);
    exit($reply['status'] === 200 ? 0 : 1);
}
$root = sys_get_temp_dir() . '/report-concurrency-' . bin2hex(random_bytes(12));
mkdir($root, 0700);
function rpst_remove(string $path): void {
    if (!is_dir($path) || is_link($path)) { unlink($path); return; }
    foreach (new DirectoryIterator($path) as $p) { if (!$p->isDot()) { rpst_remove($p->getPathname()); } }
    rmdir($path);
}
register_shutdown_function(function () use ($root) {
    $actual = realpath($root);
    if ($actual !== false && dirname($actual) === realpath(sys_get_temp_dir())
        && basename($actual) === basename($root) && strpos(basename($actual), 'report-concurrency-') === 0
        && !is_link($root)) { rpst_remove($actual); }
});
foreach (array('conf.php', 'ip_lib.php') as $file) {
    copy(dirname(__DIR__) . '/heartbeat-v2/tests/fixtures/' . $file, $root . '/' . $file);
}
copy(__DIR__ . '/report_session_lib.php', $root . '/report_session_lib.php');
require $root . '/report_session_lib.php';
$meta = array('uid' => str_repeat('1', 32), 'ssaid' => '1234567890abcdef', 'ua' => 'fixture');
$a = rps_mint($meta, 2000000000); $b = rps_mint($meta, 2000000000);
$children = array();
for ($i = 0; $i < 8; $i++) {
    $pipes = array();
    $process = proc_open(array(PHP_BINARY, __FILE__, '--worker'),
        array(0 => array('pipe', 'r'), 1 => array('pipe', 'w'), 2 => array('pipe', 'w')), $pipes);
    if (!is_resource($process)) { throw new RuntimeException('worker start failed'); }
    fwrite($pipes[0], json_encode(array('root' => $root, 'token' => ($i % 2 ? $a : $b)['session'])));
    fclose($pipes[0]);
    $children[] = array($process, $pipes);
}
$failures = array();
foreach ($children as [$process, $pipes]) {
    $out = stream_get_contents($pipes[1]); $err = stream_get_contents($pipes[2]);
    fclose($pipes[1]); fclose($pipes[2]);
    $exit = proc_close($process);
    if ($exit !== 0 || (json_decode($out, true)['status'] ?? 0) !== 200) { $failures[] = $err . $out; }
}
if ($failures) { throw new RuntimeException('worker failure: ' . implode('; ', $failures)); }
$events = glob(rps_dir() . '/events/*/*.log') ?: array();
if (count($events) !== 1) { throw new RuntimeException('expected one canonical event, got ' . count($events)); }
$event = rps_read($events[0]);
if (($event['payload']['szlmid'] ?? '') !== 'new-id' || ($event['meta']['ssaid'] ?? '') !== $meta['ssaid']) {
    throw new RuntimeException('event corrupted');
}
echo "PASS 8 simultaneous reports across two bearers produced one canonical event.\n";
