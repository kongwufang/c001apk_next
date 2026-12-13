<?php
/** Isolated integration test: php server/heartbeat-v2/tests/legacy_stats.php. No network or production config. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') {
    http_response_code(404);
    exit;
}
error_reporting(E_ALL);
set_error_handler(function ($severity, $message, $file, $line) {
    if (!(error_reporting() & $severity)) { return false; }
    throw new ErrorException($message, 0, $severity, $file, $line);
});
$source = dirname(__DIR__);
$tempRoot = rtrim(sys_get_temp_dir(), '/\\') . '/hbs-v2-legacy-' . bin2hex(random_bytes(12));
mkdir($tempRoot, 0700);
function legacy_remove_temp(string $path): void
{
    if (is_link($path) || !is_dir($path)) { unlink($path); return; }
    foreach (new DirectoryIterator($path) as $entry) {
        if (!$entry->isDot()) { legacy_remove_temp($entry->getPathname()); }
    }
    rmdir($path);
}
register_shutdown_function(function () use ($tempRoot) {
    $real = realpath($tempRoot);
    $parent = realpath(sys_get_temp_dir());
    if (!is_link($tempRoot) && $real !== false && $parent !== false && dirname($real) === $parent
        && basename($real) === basename($tempRoot) && strpos(basename($real), 'hbs-v2-legacy-') === 0) {
        legacy_remove_temp($real);
    }
});
$tests = 0;
function legacy_check($condition, string $message): void
{
    $GLOBALS['tests']++;
    if (!$condition) { throw new RuntimeException('FAIL: ' . $message); }
}
function legacy_rows(): array
{
    $rows = array();
    foreach (glob(DATA_DIR . '/access-*.log') ?: array() as $path) {
        foreach (file($path, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES) as $line) {
            $rows[] = json_decode($line, true, 512, JSON_THROW_ON_ERROR);
        }
    }
    return $rows;
}
function legacy_call(string $action, array $headers, float $clock, int $status): array
{
    $response = hbs_dispatch($action, $headers, $clock);
    legacy_check($response['status'] === $status, $action . ' expected ' . $status . ', got ' . $response['status']);
    return $response['body'];
}
try {
    $fixtureRoot = $tempRoot . '/c001apk';
    mkdir($fixtureRoot, 0700);
    mkdir($fixtureRoot . '/private-data', 0700);
    copy(__DIR__ . '/fixtures/conf.php', $fixtureRoot . '/conf.php');
    $reader = dirname($source) . '/heartbeat-v2-stat-compat/stat_lib.php';
    copy($reader, $fixtureRoot . '/stat_lib.php');
    copy($source . '/heartbeat_session_lib.php', $fixtureRoot . '/heartbeat_session_lib.php');
    file_put_contents($fixtureRoot . '/ip_lib.php', '<?php function cdn_client_ip() { return (string) ($_SERVER["REMOTE_ADDR"] ?? ""); }');
    require $fixtureRoot . '/heartbeat_session_lib.php';
    legacy_check(realpath(DATA_DIR) === realpath($fixtureRoot . '/private-data')
        && STATS_KEY === 'fixture-only-not-a-production-secret', 'private fixture config only');
    legacy_check(hash_file('sha256', $reader) === hash_file('sha256', $fixtureRoot . '/stat_lib.php'), 'unmodified complete real reader');
    hbs_storage_init();
    hbs_atomic_json(hbs_private_dir() . '/config.log', array_replace(hbs_default_config(), array(
        'endpoint' => 'https://fixture.invalid/heartbeat_endpoint/', 'interval' => 3,
    )));
    $headers = array();
    foreach (array('1234567890abcdef', 'fedcba0987654321') as $i => $ssaid) {
        $headers[$i] = array(
            'REQUEST_METHOD' => 'GET', 'REMOTE_ADDR' => '198.51.100.' . (10 + $i),
            'HTTP_USER_AGENT' => $i === 0
                ? 'Dalvik/2.1.0 (Linux; U; Android 15; Pixel 9) #Build; Google; Pixel 9; okhttp/4.12.0'
                : 'Dalvik/2.1.0 (Linux; U; Android 16; SM-S938B) #Build; Samsung; SM-S938B; okhttp/4.12.0',
            'HTTP_X_APP_USERRANDOMID' => str_repeat((string) ($i + 1), 32), 'HTTP_X_CLIENT_SSAID' => $ssaid,
            'HTTP_X_CLIENT_NETWORK' => $i === 0 ? 'cellular' : 'non_cellular',
            'HTTP_X_CLIENT_API' => (string) (35 + $i), 'HTTP_X_CLIENT_IMPROVE' => (string) $i,
            'HTTP_X_CLIENT_VERSION' => '2.0.' . $i, 'HTTP_X_CLIENT_CODE' => (string) (10015 + $i),
            'HTTP_X_INSTALL_SOURCE' => $i === 0 ? 'official' : 'github',
            'HTTP_X_INSTALL_ORIGIN' => $i === 0 ? 'play' : 'release', 'HTTP_X_CLIENT_PLATFORM' => 'android',
            'HTTP_X_INSTALL_TIME' => (string) (1700000000 + $i), 'HTTP_X_UPDATE_TIME' => (string) (1700000123 + $i),
            'HTTP_X_APP_SIGNATURE' => $i === 0 ? '9e7692d0d3f9' . str_repeat('a', 52) : str_repeat('b', 64),
        );
    }
    // stat_touch uses real time(), not the dispatch clock. Keep this old fixture row inside its 60-day GC window.
    $oldFirst = time() - 7 * 86400;
    legacy_check(stat_ensure_dirs(), 'real statistics directories');
    $oldUid = $headers[0]['HTTP_X_APP_USERRANDOMID'];
    legacy_check(stat_write_json_file(stat_shard_file($oldUid), array($oldUid => array(
        'f' => $oldFirst, 'l' => time() - 60, 'm' => 'old model', 's' => 'Android 14',
        'v' => '1.0.0', 'src' => 'old source', 'ss' => $headers[0]['HTTP_X_CLIENT_SSAID'],
    ))), 'seed existing legacy installation');
    // Noon plus one hour keeps every beat in the reader's last completed hourly bucket and 24-hour window.
    $clock = strtotime('2030-01-02 12:00:00');
    $tokens = array();
    foreach ($headers as $i => $device) {
        $body = legacy_call('register', $device, $clock, 200);
        $tokens[$i] = $body['requestid'];
        $uid = $device['HTTP_X_APP_USERRANDOMID'];
        $row = stat_read_json_file(stat_shard_file($uid))[$uid] ?? array();
        legacy_check(($row['ss'] ?? '') === $device['HTTP_X_CLIENT_SSAID'], 'real stat_touch admitted device ' . $i);
        legacy_check(($row['v'] ?? '') === $device['HTTP_X_CLIENT_VERSION'] . '(' . $device['HTTP_X_CLIENT_CODE'] . ')', 'real stat_touch version ' . $i);
    }
    legacy_check(legacy_rows() === array(), 'registration has no shared access row');
    legacy_check(stat_read_json_file(stat_shard_file($oldUid))[$oldUid]['f'] === $oldFirst, 'registration preserves old first seen');
    $fields = array(
        'api' => 'HTTP_X_CLIENT_API', 'improve' => 'HTTP_X_CLIENT_IMPROVE', 'uid' => 'HTTP_X_APP_USERRANDOMID',
        'ua' => 'HTTP_USER_AGENT', 'app_ver' => 'HTTP_X_CLIENT_VERSION', 'app_code' => 'HTTP_X_CLIENT_CODE',
        'install_source' => 'HTTP_X_INSTALL_SOURCE', 'install_origin' => 'HTTP_X_INSTALL_ORIGIN',
        'platform' => 'HTTP_X_CLIENT_PLATFORM', 'ssaid' => 'HTTP_X_CLIENT_SSAID', 'install_time' => 'HTTP_X_INSTALL_TIME',
        'update_time' => 'HTTP_X_UPDATE_TIME', 'sig' => 'HTTP_X_APP_SIGNATURE', 'network' => 'HTTP_X_CLIENT_NETWORK',
    );
    $consumed = $tokens[0];
    $expected = array();
    for ($round = 1; $round <= 2; $round++) {
        foreach ($headers as $i => $device) {
            // First beats carry only requestid; second beats spoof every app field as the other installation.
            $request = $round === 1 ? array() : $headers[1 - $i];
            $request = array_replace($request, array('REQUEST_METHOD' => 'GET', 'HTTP_REQUESTID' => $tokens[$i],
                'REMOTE_ADDR' => $device['REMOTE_ADDR']));
            if ($round === 2) { $request['HTTP_X_FORWARDED_FOR'] = '192.0.2.250'; }
            $body = legacy_call('beat', $request, $clock + $round, 200);
            legacy_check(array_keys($body) === array('code', 'requestid'), 'skinny response contract');
            $tokens[$i] = $body['requestid'];
            $row = array();
            foreach ($fields as $field => $header) { $row[$field] = $device[$header]; }
            $row = array_merge($row, array('time' => date('Y-m-d H:i:s', $clock + $round), 'ts' => $clock + $round,
                'ip' => $request['REMOTE_ADDR'], 'src' => 'beat', 'iv' => 3, 'hb_protocol' => 2,
                'remote' => $request['REMOTE_ADDR'], 'xff' => $request['HTTP_X_FORWARDED_FOR'] ?? ''));
            ksort($row);
            $expected[] = $row;
        }
    }
    $rows = legacy_rows();
    legacy_check(count($rows) === 4, 'two beats for each of two installations');
    foreach ($rows as $i => $row) {
        ksort($row);
        legacy_check($row === $expected[$i], 'exact legacy field names, types and saved identity metadata on row ' . $i);
    }
    foreach (array(array('invalid-requestid', $clock + 3), array('', $clock + 3),
        array('v2.' . str_repeat('f', 32) . '.' . str_repeat('f', 64), $clock + 3),
        array($consumed, $clock + 3), array($tokens[1], $clock + 6.5)) as $case) {
        $body = legacy_call('beat', array('REQUEST_METHOD' => 'GET', 'HTTP_REQUESTID' => $case[0]), $case[1], 409);
        legacy_check(($body['commands'][0]['type'] ?? '') === 'register', 'rejected bearer requests registration');
        legacy_check(count(legacy_rows()) === 4, 'invalid, unknown, consumed or expired bearer cannot append');
    }
    legacy_call('register', $headers[0], $clock + 7, 200);
    legacy_check(stat_read_json_file(stat_shard_file($oldUid))[$oldUid]['f'] === $oldFirst, 're-registration preserves real legacy first seen');
    legacy_check(count(legacy_rows()) === 4, 're-registration does not inflate access stats');
    $stats = stat_access_scan($clock + 3600);
    foreach (array('beat_count' => 4, 'beat_users' => 2, 'play_seconds' => 12, 'access_dev_total' => 2,
        'access_active_today' => 2, 'access_active_24' => 2, 'access_active_7' => 2, 'access_active_30' => 2,
        'update_users' => 0, 'accept_update_users' => 0, 'branch_users' => 2, 'nosig_users' => 0) as $key => $value) {
        legacy_check($stats[$key] === $value, 'real stat_access_scan ' . $key);
    }
    legacy_check($stats['interval'] === 3 && $stats['play_seconds'] === 4 * 3, 'new configured interval displayed while recorded row intervals preserve history');
    legacy_check($stats['app_vers'] === array('2.0.0' => 1, '2.0.1' => 1), 'real reader version population');
    legacy_check($stats['timeline']['installs'] === 2, 'real timeline device population');
    $branches = array_column($stats['branches'], null, 'sig');
    foreach ($headers as $i => $device) {
        $branch = $branches[$device['HTTP_X_APP_SIGNATURE']] ?? array();
        legacy_check(($branch['users'] ?? 0) === 1 && ($branch['beats'] ?? 0) === 2
            && ($branch['play'] ?? 0) === 6 && ($branch['active24'] ?? 0) === 1, 'real branch metrics device ' . $i);
        legacy_check(($branch['app_vers'] ?? array()) === array($device['HTTP_X_CLIENT_VERSION'] => 1), 'real branch version ' . $i);
        legacy_check($stats['first_day'][$device['HTTP_X_CLIENT_SSAID']] === '2030-01-02', 'access first day remains log-derived');
    }
    $hourly = stat_hourly_series($stats['beat_hourly'], $clock + 3600);
    legacy_check(count($hourly) === 24 && $hourly[23]['t'] === $clock
        && $hourly[23]['dev'] === 2 && $hourly[23]['beat'] === 4, 'completed-hour real reader metrics');
    echo 'PASS ' . $tests . " assertions; real stats reader; isolated fixture removed at exit.\n";
} catch (Throwable $error) {
    fwrite(STDERR, $error->getMessage() . "\n" . $error->getTraceAsString() . "\n");
    exit(1);
}
