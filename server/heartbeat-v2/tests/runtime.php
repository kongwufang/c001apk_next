<?php
/** Isolated uncached online/configuration tests; no production reads or HTTP requests. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') { http_response_code(404); exit; }
error_reporting(E_ALL);
set_error_handler(function ($severity, $message, $file, $line) {
    if (error_reporting() & $severity) { throw new ErrorException($message, 0, $severity, $file, $line); }
    return false;
});
$source = dirname(__DIR__);
$temp = sys_get_temp_dir() . '/hbr-runtime-test-' . bin2hex(random_bytes(12));
mkdir($temp, 0700);
function hbrt_remove(string $path): void {
    if (!is_dir($path) || is_link($path)) { unlink($path); return; }
    foreach (new DirectoryIterator($path) as $p) { if (!$p->isDot()) { hbrt_remove($p->getPathname()); } }
    rmdir($path);
}
register_shutdown_function(function () use ($temp) {
    $actual = realpath($temp);
    if ($actual !== false && dirname($actual) === realpath(sys_get_temp_dir()) && basename($actual) === basename($temp)
        && strpos(basename($actual), 'hbr-runtime-test-') === 0 && !is_link($temp)) { hbrt_remove($actual); }
});
foreach (array('conf.php', 'stat_lib.php', 'ip_lib.php') as $file) { copy(__DIR__ . '/fixtures/' . $file, $temp . '/' . $file); }
foreach (array('heartbeat_session_lib.php', 'heartbeat_runtime_lib.php') as $file) { copy($source . '/' . $file, $temp . '/' . $file); }
require $temp . '/heartbeat_session_lib.php';
require $temp . '/heartbeat_runtime_lib.php';
$GLOBALS['hbs_test_touches'] = array();
$checks = 0;
function hbrt_check($ok, string $message): void { $GLOBALS['checks']++; if (!$ok) { throw new RuntimeException($message); } }
function hbrt_config(array $patch = array()): void { hbs_storage_init(); hbs_atomic_json(hbs_private_dir() . '/config.log', array_replace(hbs_default_config(), $patch)); }
function hbrt_headers(string $ssaid, string $uid, string $sig): array { return array(
    'REQUEST_METHOD' => 'GET', 'REMOTE_ADDR' => '198.51.100.1', 'HTTP_X_CLIENT_SSAID' => $ssaid,
    'HTTP_X_APP_USERRANDOMID' => $uid, 'HTTP_X_CLIENT_NETWORK' => 'non_cellular',
    'HTTP_USER_AGENT' => 'Dalvik/2.1.0 (Linux; U; Android 15; Pixel) (#Build; Google; Pixel; Build; 15) okhttp/4.12.0',
    'HTTP_X_APP_SIGNATURE' => $sig, 'HTTP_X_CLIENT_VERSION' => '1.0.14', 'HTTP_X_CLIENT_CODE' => '10014'); }
function hbrt_register(array $headers, float $clock): string {
    $reply = hbs_dispatch('register', $headers, $clock); hbrt_check($reply['status'] === 200, 'Registration failed'); return $reply['body']['requestid'];
}
function hbrt_beat(string $token, float $clock): string {
    $reply = hbs_dispatch('beat', array('REQUEST_METHOD' => 'GET', 'REMOTE_ADDR' => '198.51.100.1', 'HTTP_REQUESTID' => $token), $clock);
    hbrt_check($reply['status'] === 200, 'Heartbeat failed'); return $reply['body']['requestid'];
}
try {
    hbrt_check(hbr_new_interval() === 30, 'Independent new default');
    hbrt_check(!hbr_online_snapshot(1000.0)['available'], 'Missing storage root is not a healthy zero');
    hbs_storage_init();
    $empty = hbr_online_snapshot(1000.0); hbrt_check($empty['available'] && $empty['online_count'] === 0, 'Empty installation is zero');
    hbrt_config();
    mkdir($temp . '/heartbeat'); file_put_contents($temp . '/heartbeat/beat.json', '{"interval":777}');
    hbrt_check(hbr_new_interval() === 30, 'Legacy setting does not change new setting');
    $a = hbrt_headers('1234567890abcdef', str_repeat('1', 32), str_repeat('a', 64));
    $a2 = hbrt_headers('1234567890abcdef', str_repeat('2', 32), str_repeat('b', 64));
    $b = hbrt_headers('fedcba0987654321', str_repeat('3', 32), str_repeat('c', 64));
    $clock = 2000000000.0;
    $ta = hbrt_register($a, $clock);
    hbrt_check(hbr_online_snapshot($clock)['online_count'] === 0, 'Register alone is not online');
    $ta = hbrt_beat($ta, $clock + 1);
    $snap = hbr_online_snapshot($clock + 1); hbrt_check($snap['online_count'] === 1 && $snap['branches'][str_repeat('a', 64)] === 1, 'Accepted heartbeat online');
    hbrt_check(!array_key_exists('ssaid', $snap) && !array_key_exists('devices', $snap), 'No device IDs returned');
    hbrt_check(hbr_online_snapshot($clock + 45.999)['online_count'] === 1, 'Before1.5x boundary online');
    hbrt_check(hbr_online_snapshot($clock + 46)['online_count'] === 0, 'Exact1.5x boundary expired');
    hbrt_check(hbr_online_snapshot($clock)['online_count'] === 0, 'Future issued timestamp not online');
    // A fresh call sees a configuration change immediately without touching aggregate caches.
    hbrt_config(array('interval' => 1)); hbrt_check(hbr_new_interval() === 1, 'New interval not cached');
    hbrt_check(hbr_online_snapshot($clock + 2.49)['online_count'] === 1, 'New fractional TTL used');
    hbrt_check(hbr_online_snapshot($clock + 2.5)['online_count'] === 0, 'New fractional TTL boundary');
    hbrt_config(array('interval' => 0));
    hbrt_check(hbr_new_interval() === 0 && hbr_online_snapshot($clock + 10.999)['online_count'] === 1, 'Zero interval TTL10s');
    hbrt_check(hbr_online_snapshot($clock + 11)['online_count'] === 0, 'Zero interval exact10s expires');
    hbrt_config(array('interval' => 86400)); hbrt_check(hbr_new_interval() === 86400, 'Day interval exact');
    hbrt_check(hbr_online_snapshot($clock + 129600.999)['online_count'] === 1, 'Day before1.5x TTL');
    hbrt_check(hbr_online_snapshot($clock + 129601)['online_count'] === 0, 'Day exactTTL');
    hbrt_config();
    $ta2 = hbrt_register($a2, $clock + 2); $ta2 = hbrt_beat($ta2, $clock + 3);
    $snap = hbr_online_snapshot($clock + 4);
    hbrt_check($snap['online_count'] === 1 && $snap['branches'] === array(str_repeat('b', 64) => 1), 'SSAID dedup across reinstall, latest signature selected');
    $tb = hbrt_register($b, $clock + 4); $tb = hbrt_beat($tb, $clock + 5);
    hbrt_check(hbr_online_snapshot($clock + 6)['online_count'] === 2, 'Different physical devices counted');
    foreach (array('offline', 'exit', 'register', 'superseded', 'expired') as $state) {
        $parts = hbs_token_parts($tb); $path = hbs_row_path('sessions', $parts['key']); $row = hbs_read_json($path); $row['state'] = $state; hbs_atomic_json($path, $row);
        hbrt_check(hbr_online_snapshot($clock + 6)['online_count'] === 1, 'Exclude state ' . $state);
    }
    $row['state'] = 'active'; unset($row['registration_ip']); hbs_atomic_json($path, $row);
    hbrt_check(hbr_online_snapshot($clock + 6)['online_count'] === 1, 'Pre-IP-rule unbound session not valid online');
    $row['registration_ip'] = '198.51.100.1'; hbs_atomic_json($path, $row);
    $old = $tb; $tb = hbrt_register($b, $clock + 7);
    hbrt_check(hbr_online_snapshot($clock + 7)['online_count'] === 1, 'Superseded old session cannot inflate count; unconfirmed new session not online');
    $tb = hbrt_beat($tb, $clock + 8); hbrt_check(hbr_online_snapshot($clock + 8)['online_count'] === 2, 'New accepted session counted');
    $beforeStats = count($GLOBALS['hbs_test_touches']);
    hbr_online_snapshot($clock + 8); hbr_online_snapshot($clock + 8);
    hbrt_check(count($GLOBALS['hbs_test_touches']) === $beforeStats, 'Snapshot reads cause no statistics writes');
    $configPath = hbs_private_dir() . '/config.log'; file_put_contents($configPath, '{broken');
    hbrt_check(hbr_new_interval() === null, 'Bad new config never falls back to legacy');
    $bad = hbr_online_snapshot($clock + 8); hbrt_check(!$bad['available'] && $bad['online_count'] === null, 'Config failure not misleading0');
    hbrt_config();
    $parts = hbs_token_parts($tb); $path = hbs_row_path('sessions', $parts['key']); $saved = file_get_contents($path); file_put_contents($path, '{broken');
    $bad = hbr_online_snapshot($clock + 8); hbrt_check(!$bad['available'] && $bad['online_count'] === null, 'Corrupt row not misleading0');
    file_put_contents($path, $saved);
    hbrt_check(hbr_online_snapshot($clock + 8)['online_count'] === 2, 'Storage restored live snapshot immediately');
    if (function_exists('posix_geteuid') && posix_geteuid() !== 0) {
        $shard = dirname(hbs_row_path('identities', hash('sha256', $b['HTTP_X_CLIENT_SSAID'] . '|' . $b['HTTP_X_APP_USERRANDOMID'])));
        foreach (array($shard, hbs_private_dir() . '/identities', dirname($path)) as $dir) {
            chmod($dir, 0000); clearstatcache();
            try {
                $bad = hbr_online_snapshot($clock + 8);
                hbrt_check(!$bad['available'] && $bad['online_count'] === null, 'Inaccessible storage cannot undercount');
            } finally { chmod($dir, 0700); clearstatcache(); }
        }
        hbrt_check(hbr_online_snapshot($clock + 8)['online_count'] === 2, 'Restored permissions recover immediately');
    }
    echo 'PASS ' . $checks . " assertions; uncached online runtime/config; isolated fixture removed.\n";
} catch (Throwable $error) {
    fwrite(STDERR, $error->getMessage() . "\n" . $error->getTraceAsString() . "\n"); exit(1);
}
