<?php
/** Isolated CLI contract suite: php tests/run.php. Creates only a unique system-temp fixture root. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') {
    http_response_code(404);
    exit;
}
error_reporting(E_ALL);
set_error_handler(function ($severity, $message, $file, $line) {
    if (!(error_reporting() & $severity)) {
        return false;
    }
    throw new ErrorException($message, 0, $severity, $file, $line);
});
$source = dirname(__DIR__);
$tempRoot = rtrim(sys_get_temp_dir(), '/\\') . '/hbs-v2-test-' . bin2hex(random_bytes(12));
mkdir($tempRoot, 0700, true);
$fixtureRoot = $tempRoot . '/c001apk';
mkdir($fixtureRoot, 0700);
foreach (array('conf.php', 'stat_lib.php', 'ip_lib.php') as $file) {
    copy(__DIR__ . '/fixtures/' . $file, $fixtureRoot . '/' . $file);
}
copy($source . '/heartbeat_session_lib.php', $fixtureRoot . '/heartbeat_session_lib.php');
copy(dirname($source) . '/report/report_session_lib.php', $fixtureRoot . '/report_session_lib.php');
foreach (array('heartbeat_registration_endpoint', 'heartbeat_endpoint') as $name) {
    mkdir($fixtureRoot . '/' . $name, 0700);
    copy($source . '/' . $name . '/index.php', $fixtureRoot . '/' . $name . '/index.php');
}

function hbst_remove_temp(string $path): void
{
    // Only this suite's verified generated root is ever deleted; do not follow symlinks.
    if (!file_exists($path)) {
        return;
    }
    if (!is_dir($path) || is_link($path)) {
        unlink($path);
        return;
    }
    foreach (new DirectoryIterator($path) as $file) {
        if (!$file->isDot()) {
            hbst_remove_temp($file->getPathname());
        }
    }
    rmdir($path);
}
register_shutdown_function(function () use ($tempRoot) {
    $real = realpath($tempRoot);
    $parent = realpath(sys_get_temp_dir());
    if ($real !== false && $parent !== false && dirname($real) === $parent && strpos(basename($real), 'hbs-v2-test-') === 0) {
        hbst_remove_temp($real);
    }
});
require $fixtureRoot . '/heartbeat_session_lib.php';
$GLOBALS['hbs_test_touches'] = array();
$tests = 0;
function check($condition, string $message): void
{
    $GLOBALS['tests']++;
    if (!$condition) {
        throw new RuntimeException('FAIL: ' . $message);
    }
}
function expect_status(array $response, int $status, string $message): void
{
    check($response['status'] === $status, $message . ' status=' . $response['status']);
}
function fixture_headers(string $ssaid = '1234567890abcdef', string $uid = '11111111111111111111111111111111', string $network = 'cellular'): array
{
    return array(
        'REQUEST_METHOD' => 'GET',
        'REMOTE_ADDR' => '203.0.113.42',
        'HTTP_USER_AGENT' => 'Dalvik/2.1.0 (Linux; U; Android 15; Pixel) #Build; Google; Pixel 9; okhttp/4.12.0',
        'HTTP_X_APP_USERRANDOMID' => $uid,
        'HTTP_X_CLIENT_SSAID' => $ssaid,
        'HTTP_X_CLIENT_NETWORK' => $network,
        'HTTP_X_CLIENT_API' => '2',
        'HTTP_X_CLIENT_IMPROVE' => '0',
        'HTTP_X_CLIENT_VERSION' => '2.0.0',
        'HTTP_X_CLIENT_CODE' => '10015',
        'HTTP_X_INSTALL_SOURCE' => 'official',
        'HTTP_X_INSTALL_ORIGIN' => 'play',
        'HTTP_X_INSTALL_TIME' => '1700000000',
        'HTTP_X_UPDATE_TIME' => '1700000123',
        'HTTP_X_APP_SIGNATURE' => 'signature-is-log-only',
        'HTTP_X_CLIENT_PLATFORM' => 'android',
    );
}
function register_fixture(array $headers, float $now): array
{
    $response = hbs_dispatch('register', $headers, $now);
    expect_status($response, 200, 'valid registration');
    return $response;
}
function beat_fixture(string $token, float $now, array $extra = array()): array
{
    return hbs_dispatch('beat', array_merge(array('REQUEST_METHOD' => 'GET', 'HTTP_REQUESTID' => $token, 'REMOTE_ADDR' => '203.0.113.42'), $extra), $now);
}
function config_fixture(array $patch = array()): void
{
    hbs_storage_init();
    hbs_atomic_json(hbs_private_dir() . '/config.log', array_replace(hbs_default_config(), $patch));
}
function shared_rows(): array
{
    $rows = array();
    foreach (glob(DATA_DIR . '/access-*.log') ?: array() as $path) {
        foreach (file($path, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES) as $line) {
            $rows[] = json_decode($line, true, 512, JSON_THROW_ON_ERROR);
        }
    }
    return $rows;
}
function session_fixture(string $token): array
{
    $parts = hbs_token_parts($token);
    return hbs_read_json(hbs_row_path('sessions', $parts['key']));
}
function only_command(array $response, string $type, string $id): void
{
    $commands = $response['body']['commands'] ?? array();
    check(count($commands) === 1 && $commands[0]['type'] === $type && $commands[0]['id'] === $id, 'exactly one ' . $type . ' command');
}

try {
    $now = 1800000000;
    $headers = fixture_headers();
    $reg = register_fixture($headers, $now);
    $token0 = $reg['body']['requestid'];
    check($reg['body']['code'] === 0 && $reg['body']['time'] === $now, 'register code/time');
    check($reg['body']['endpoint'] === 'https://service.houlangs.cn/c001apk/heartbeat_endpoint/', 'default full endpoint');
    check($reg['body']['interval'] === 30 && $reg['body']['retry_count'] === 3 && $reg['body']['retry_interval'] === 5, 'default timings');
    check(hbs_token_parts($token0) !== null && strlen($token0) === 100, 'opaque random session+nonce token');
    check(count(shared_rows()) === 0, 'registration not counted as beat or update');
    $registerRows = glob(hbs_private_dir() . '/register-*.log');
    $registerLog = json_decode(trim((string) file_get_contents($registerRows[0])), true);
    check($registerLog['src'] === 'beat_register' && $registerLog['network'] === 'cellular', 'private register src/network');
    check(count($GLOBALS['hbs_test_touches']) === 1, 'stat touch at registration only');
    $statBefore = hbs_read_json(DATA_DIR . '/fixture-stat.log');

    $beat1 = beat_fixture($token0, $now + 1, array('HTTP_USER_AGENT' => 'curl/invalid', 'HTTP_X_CLIENT_NETWORK' => 'bad', 'HTTP_X_APP_USERRANDOMID' => 'bad'));
    expect_status($beat1, 200, 'skinny ignores metadata headers');
    $token1 = $beat1['body']['requestid'];
    check($token1 !== $token0 && hbs_token_parts($token1)['id'] === hbs_token_parts($token0)['id'], 'rotation keeps random session and rotates nonce');
    check(array_keys($beat1['body']) === array('code', 'requestid'), 'normal heartbeat exactly two fields');
    $rows = shared_rows();
    check(count($rows) === 1 && $rows[0]['src'] === 'beat' && $rows[0]['iv'] === 30 && $rows[0]['hb_protocol'] === 2, 'first heartbeat is online with interval marker');
    foreach (array('uid', 'ssaid', 'ua', 'app_ver', 'app_code', 'install_source', 'install_origin', 'install_time', 'update_time', 'sig', 'network', 'api', 'improve') as $field) {
        check($rows[0][$field] === session_fixture($token1)['meta'][$field], 'saved metadata restored ' . $field);
    }
    $legacyFields = array('api', 'improve', 'time', 'ts', 'ip', 'uid', 'ua', 'app_ver', 'app_code',
        'install_source', 'install_origin', 'platform', 'ssaid', 'install_time', 'update_time', 'sig',
        'src', 'iv', 'remote', 'xff');
    foreach ($legacyFields as $field) {
        check(array_key_exists($field, $rows[0]), 'legacy heartbeat log field exists ' . $field);
        check(in_array($field, array('ts', 'iv'), true) ? is_int($rows[0][$field]) : is_string($rows[0][$field]),
            'legacy heartbeat log field type ' . $field);
    }
    check($rows[0]['ip'] === '203.0.113.42', 'heartbeat uses current request IP');
    check(count($GLOBALS['hbs_test_touches']) === 1, 'no full stat metadata touch each heartbeat');
    $replay = beat_fixture($token0, $now + 2);
    expect_status($replay, 409, 'consumed token requests registration even after lost response');
    check($replay['body']['commands'][0]['type'] === 'register', 'consumed token register command');
    check(count(shared_rows()) === 1 && count($GLOBALS['hbs_test_touches']) === 1, 'retry no double log or stat touch');
    $beat2 = beat_fixture($token1, $now + 2);
    expect_status($beat2, 200, 'immediate valid rotation no server floor');
    $token2 = $beat2['body']['requestid'];
    check(count(shared_rows()) === 2, 'immediate second heartbeat counted no throttle');
    $stale = beat_fixture($token0, $now + 3);
    expect_status($stale, 409, 'older consumed token');
    check($stale['body']['code'] === 409 && $stale['body']['time'] === $now + 3 && $stale['body']['commands'][0]['type'] === 'register', 'stale register instruction');
    foreach (array('', 'not-a-token', 'v2.' . str_repeat('f', 32) . '.' . str_repeat('f', 64)) as $badToken) {
        expect_status(beat_fixture($badToken, $now + 3), 409, 'unknown/missing token');
    }
    expect_status(hbs_dispatch('beat', array('REQUEST_METHOD' => 'POST', 'HTTP_REQUESTID' => $token2), $now), 405, 'GET only heartbeat');
    expect_status(hbs_dispatch('register', array_merge($headers, array('REQUEST_METHOD' => 'POST')), $now), 405, 'GET only registration');

    foreach (array('', 'wifi', 'unknown', 'none', 'ethernet', 'vpn', 'CELLULAR', ' cellular') as $network) {
        expect_status(hbs_dispatch('register', array_merge($headers, array('HTTP_X_CLIENT_NETWORK' => $network)), $now), 400, 'reject network ' . $network);
    }
    $missing = $headers;
    unset($missing['HTTP_X_CLIENT_NETWORK']);
    expect_status(hbs_dispatch('register', $missing, $now), 400, 'network mandatory');
    foreach (array('HTTP_X_APP_USERRANDOMID' => 'bad', 'HTTP_X_CLIENT_SSAID' => '', 'HTTP_USER_AGENT' => 'Mozilla/5.0', 'HTTP_X_CLIENT_PLATFORM' => 'windows') as $key => $bad) {
        expect_status(hbs_dispatch('register', array_replace($headers, array($key => $bad)), $now), 400, 'old registration validation ' . $key);
    }
    $win = fixture_headers('1234567890abcdea', str_repeat('a', 32), 'non_cellular');
    $win['HTTP_X_CLIENT_PLATFORM'] = 'windows';
    $win['HTTP_USER_AGENT'] = 'c001apk-flutter/1.2 Windows';
    register_fixture($win, $now);

    // Re-registration updates network/metadata, invalidates the old bearer, and retains stat first seen.
    $headers['HTTP_X_CLIENT_NETWORK'] = 'non_cellular';
    $headers['HTTP_X_CLIENT_VERSION'] = '2.0.1';
    $reg2 = register_fixture($headers, $now + 4);
    $token3 = $reg2['body']['requestid'];
    check(hbs_token_parts($token3)['id'] !== hbs_token_parts($token2)['id'], 'registration creates new random session');
    expect_status(beat_fixture($token2, $now + 4), 409, 'registration supersedes old current token');
    check(session_fixture($token3)['meta']['network'] === 'non_cellular' && session_fixture($token3)['meta']['app_ver'] === '2.0.1', 'registration persists new two-state network metadata');
    $statAfter = hbs_read_json(DATA_DIR . '/fixture-stat.log');
    check($statBefore[$headers['HTTP_X_APP_USERRANDOMID']]['f'] === $statAfter[$headers['HTTP_X_APP_USERRANDOMID']]['f'], 'stat first seen never reset');

    config_fixture(array('interval' => 0, 'retry_count' => 0, 'retry_interval' => 0, 'endpoint' => 'https://arbitrary.example.net:8443/custom/path?channel=app'));
    $zero = beat_fixture($token3, $now + 5);
    expect_status($zero, 200, 'zero timing heartbeat');
    check($zero['body']['interval'] === 0 && $zero['body']['retry_count'] === 0 && $zero['body']['retry_interval'] === 0, 'zero overrides not truthy-filtered/clamped');
    $zeroRows = shared_rows();
    check(end($zeroRows)['iv'] === 0, 'zero interval logged exactly');
    $zero2 = beat_fixture($zero['body']['requestid'], $now + 5);
    expect_status($zero2, 200, 'same-second heartbeat accepted no floor');
    check(!isset($zero2['body']['interval']), 'unchanged timing overrides omitted');
    $dayHeaders = fixture_headers('abcabcabcabcabcd', str_repeat('b', 32), 'non_cellular');
    config_fixture(array('interval' => 86400, 'session_ttl' => 1));
    $day = register_fixture($dayHeaders, $now + 6);
    check($day['body']['interval'] === 86400 && session_fixture($day['body']['requestid'])['expires_at'] >= $now + 6 + 7 * 86400, 'day interval exact with safe minimum retention');
    $dayBeat = beat_fixture($day['body']['requestid'], $now + 6 + 86400);
    expect_status($dayBeat, 200, 'day interval survives day sleep');
    $dayRows = shared_rows();
    check(end($dayRows)['iv'] === 86400, 'day interval logged exactly');
    $touchesBeforeReplay = count($GLOBALS['hbs_test_touches']);
    expect_status(beat_fixture($day['body']['requestid'], $now + 7 + 86400), 409, 'day consumed token requests registration');
    check(count($GLOBALS['hbs_test_touches']) === $touchesBeforeReplay, 'day retry no stat duplicate');
    $dailyTouch = end($GLOBALS['hbs_test_touches']);
    check($dailyTouch['attr']['model'] === 'Google Pixel 9' && $dailyTouch['attr']['system'] === 'Android 15', 'daily stat touch rehydrates model/system');
    check($dailyTouch['attr']['ss'] === $dayHeaders['HTTP_X_CLIENT_SSAID'], 'daily stat touch SSAID retained');

    // Freshness is separate from long storage retention and uses microsecond-capable 1.5x timing.
    $freshHeaders = fixture_headers('ee1234567890abcd', str_repeat('e', 32));
    $clock = $now + 1000.25;
    foreach (array(0 => 10.0, 1 => 1.5, 3 => 4.5, 30 => 45.0, 86400 => 129600.0, 172800 => 259200.0) as $interval => $ttl) {
        config_fixture(array('interval' => $interval));
        $freshReg = register_fixture($freshHeaders, $clock);
        check(session_fixture($freshReg['body']['requestid'])['issued_at'] === $clock, 'fractional issued_at preserved ' . $interval);
        $freshBefore = beat_fixture($freshReg['body']['requestid'], $clock + $ttl - 0.001);
        expect_status($freshBefore, 200, 'token valid just before freshness boundary ' . $interval);
        $freshReg = register_fixture($freshHeaders, $clock);
        $rowCount = count(shared_rows());
        expect_status(beat_fixture($freshReg['body']['requestid'], $clock + $ttl), 409, 'token expired exactly at freshness boundary ' . $interval);
        check(count(shared_rows()) === $rowCount, 'expired token creates no heartbeat row ' . $interval);
        $freshReg = register_fixture($freshHeaders, $clock);
        expect_status(beat_fixture($freshReg['body']['requestid'], $clock), 200, 'first heartbeat immediate ' . $interval);
        $clock += $ttl + 100.0;
    }
    config_fixture(array('interval' => 30));
    $freshReg = register_fixture($freshHeaders, $clock);
    config_fixture(array('interval' => 1));
    expect_status(beat_fixture($freshReg['body']['requestid'], $clock + 1.5), 409, 'freshness uses current server config after decrease');
    config_fixture(array('interval' => 1));
    $freshReg = register_fixture($freshHeaders, $clock);
    config_fixture(array('interval' => 30));
    expect_status(beat_fixture($freshReg['body']['requestid'], $clock + 2.0), 200, 'freshness uses current server config after increase');
    $unbounded = hbs_validate_config(array('interval' => PHP_INT_MAX, 'retry_count' => PHP_INT_MAX, 'retry_interval' => PHP_INT_MAX));
    check($unbounded['interval'] === PHP_INT_MAX && $unbounded['retry_count'] === PHP_INT_MAX, 'no artificial timing/retry policy caps');
    check(hbs_retention($unbounded) === PHP_INT_MAX && hbs_expiry($now, hbs_retention($unbounded)) === PHP_INT_MAX, 'retention saturates native integer overflow without altering public timings');
    $explicitAll = hbs_validate_config(array('commands' => array(array('id' => 'all-config-schema-only', 'type' => 'broadcast', 'target' => array('all' => true)))));
    check($explicitAll['commands'][0]['target']['all'] === true, 'explicit all audience supported; never a default or delivery test');

    // All delivery tests are exact-targeted. Offline appears once; consumed-token retry only registers.
    $commandHeaders = fixture_headers('fedcba0987654321', str_repeat('c', 32));
    config_fixture();
    $commandReg = register_fixture($commandHeaders, $now + 10);
    $commandToken = $commandReg['body']['requestid'];
    config_fixture(array('commands' => array(
        array('id' => 'offline-unique-1', 'type' => 'offline', 'target' => array('ssaids' => array($commandHeaders['HTTP_X_CLIENT_SSAID']))),
        array('id' => 'wrong-target', 'type' => 'exit', 'message' => 'must not appear', 'target' => array('uids' => array(str_repeat('d', 32)))),
    )));
    $offline = beat_fixture($commandToken, $now + 11);
    only_command($offline, 'offline', 'offline-unique-1');
    $offlineLogCount = count(shared_rows());
    expect_status(beat_fixture($commandToken, $now + 12), 409, 'offline consumed token requests registration');
    check(count(shared_rows()) === $offlineLogCount, 'offline retry no double log/control');
    expect_status(beat_fixture($offline['body']['requestid'], $now + 13), 409, 'offline next bearer requires registration');
    $commandReg2 = register_fixture($commandHeaders, $now + 14);
    $afterOffline = beat_fixture($commandReg2['body']['requestid'], $now + 15);
    check(!isset($afterOffline['body']['commands']), 'offline ID suppressed across registration');
    foreach (array('refresh_notice', 'check_update', 'broadcast', 'exit', 'register') as $i => $type) {
        $command = array('id' => 'case-' . $type, 'type' => $type,
            'target' => array('uids' => array($commandHeaders['HTTP_X_APP_USERRANDOMID'])), 'title' => 'Title', 'message' => 'Message');
        config_fixture(array('commands' => array($command)));
        $r = register_fixture($commandHeaders, $now + 20 + $i * 10);
        $reply = beat_fixture($r['body']['requestid'], $now + 21 + $i * 10);
        only_command($reply, $type, $command['id']);
        check($reply['body']['commands'][0]['message'] === 'Message' && $reply['body']['commands'][0]['title'] === 'Title', 'command text passed ' . $type);
        check(!isset($reply['body']['commands'][0]['target']), 'no targets exposed to client');
        expect_status(beat_fixture($r['body']['requestid'], $now + 22 + $i * 10), 409, 'command consumed token ' . $type);
        if (in_array($type, array('exit', 'register'), true)) {
            expect_status(beat_fixture($reply['body']['requestid'], $now + 23 + $i * 10), 409, 'terminal command session ' . $type);
        } else {
            $next = beat_fixture($reply['body']['requestid'], $now + 23 + $i * 10);
            check(!isset($next['body']['commands']), 'command once on next rotation ' . $type);
        }
    }
    config_fixture(array('commands' => array(
        array('id' => 'offline-unique-2', 'type' => 'offline', 'target' => array('ssaids' => array($commandHeaders['HTTP_X_CLIENT_SSAID']))),
    )));
    $r = register_fixture($commandHeaders, $now + 100);
    only_command(beat_fixture($r['body']['requestid'], $now + 101), 'offline', 'offline-unique-2');

    // Invalid config fails closed instead of silently clamping or enabling an implicit audience.
    // New command is delivered only after registration explicitly advertises support.
    // All execution fixtures use exact test audiences, never an all-device command.
    $setHeaders = fixture_headers('abcd1234abcd1234', str_repeat('4', 32));
    $setCommand = array('id' => 'set-szlmid-test-1', 'type' => 'set_szlmid', 'szlmid' => 'test-device-id_123',
        'target' => array('ssaids' => array($setHeaders['HTTP_X_CLIENT_SSAID'])));
    config_fixture(array('commands' => array($setCommand)));
    $legacySet = register_fixture($setHeaders, $now + 150);
    check(!array_key_exists('heartbeat_capabilities', session_fixture($legacySet['body']['requestid'])['meta']), 'legacy metadata unchanged without capability header');
    check(array_keys($legacySet['body']) === array('code', 'time', 'endpoint', 'requestid', 'interval', 'retry_count', 'retry_interval'), 'legacy registration response unchanged');
    $legacySetBeat = beat_fixture($legacySet['body']['requestid'], $now + 151,
        array('HTTP_X_HEARTBEAT_CAPABILITIES' => 'set_szlmid'));
    expect_status($legacySetBeat, 200, 'legacy registration accepts ordinary heartbeat');
    check(!isset($legacySetBeat['body']['commands']), 'skinny capability cannot upgrade legacy session');
    check(!isset(session_fixture($legacySetBeat['body']['requestid'])['delivered'][$setCommand['id']]), 'skipped command not marked delivered');
    foreach (array('SET_SZLMID', 'set_szlmid_extra', "set_szl\x01mid", str_repeat('x', 4097)) as $invalidCapability) {
        $unsupported = register_fixture(array_replace($setHeaders, array('HTTP_X_HEARTBEAT_CAPABILITIES' => $invalidCapability)), $now + 152);
        $unsupportedBeat = beat_fixture($unsupported['body']['requestid'], $now + 153);
        check(!isset($unsupportedBeat['body']['commands']), 'unsupported capability cannot receive new command');
    }
    $setHeaders['HTTP_X_HEARTBEAT_CAPABILITIES'] = 'future_feature, set_szlmid, set_szlmid';
    $setReg = register_fixture($setHeaders, $now + 154);
    check(session_fixture($setReg['body']['requestid'])['meta']['heartbeat_capabilities'] === array('set_szlmid'), 'registration stores exact supported capability list');
    check(array_keys($setReg['body']) === array_keys($legacySet['body']), 'capability adds no response fields');
    $setBeat = beat_fixture($setReg['body']['requestid'], $now + 155);
    expect_status($setBeat, 200, 'capable targeted heartbeat');
    only_command($setBeat, 'set_szlmid', $setCommand['id']);
    check($setBeat['body']['commands'][0] === array('id' => $setCommand['id'], 'type' => 'set_szlmid', 'szlmid' => $setCommand['szlmid']), 'szlmid payload passes outbound whitelist without audience');
    check(session_fixture($setBeat['body']['requestid'])['state'] === 'active', 'set_szlmid does not terminate heartbeat');
    $setAgain = beat_fixture($setBeat['body']['requestid'], $now + 156);
    check(!isset($setAgain['body']['commands']), 'set command delivered once per identity');
    $setRereg = register_fixture($setHeaders, $now + 157);
    $setAfterRereg = beat_fixture($setRereg['body']['requestid'], $now + 158);
    check(!isset($setAfterRereg['body']['commands']), 'set command dedup survives re-registration');
    $otherSetHeaders = fixture_headers('abcd1234abcd5678', str_repeat('5', 32));
    $otherSetHeaders['HTTP_X_HEARTBEAT_CAPABILITIES'] = 'set_szlmid';
    $otherSet = register_fixture($otherSetHeaders, $now + 159);
    check(!isset(beat_fixture($otherSet['body']['requestid'], $now + 160)['body']['commands']), 'other capable clients do not receive targeted set command');
    $lastSetRows = shared_rows();
    check(!array_key_exists('heartbeat_capabilities', end($lastSetRows)), 'capabilities never add access-log fields');
    $maxSet = $setCommand; $maxSet['szlmid'] = str_repeat('x', 4096);
    check(hbs_validate_config(array('commands' => array($maxSet)))['commands'][0]['szlmid'] === $maxSet['szlmid'], '4096 byte szlmid accepted exactly');
    $allSet = $setCommand; $allSet['target'] = array('all' => true);
    check(hbs_validate_config(array('commands' => array($allSet)))['commands'][0]['target'] === array('all' => true), 'explicit all target schema allowed without delivery');
    foreach (array(null, '', 123, array(), str_repeat('x', 4097), ';', 'a;b', ' a', 'a ', 'a b', "a\tb", "a\nb", "a\x00b", "a\x7fb", "a\xc3\xa9b") as $invalidSzlmid) {
        $invalidSet = $setCommand; $invalidSet['szlmid'] = $invalidSzlmid;
        config_fixture(array('commands' => array($invalidSet)));
        expect_status(hbs_dispatch('register', $setHeaders, $now + 161), 503, 'invalid szlmid config fails closed');
    }
    $missingSet = $setCommand; unset($missingSet['szlmid']);
    $noTargetSet = $setCommand; unset($noTargetSet['target']);
    $emptyTargetSet = $setCommand; $emptyTargetSet['target'] = array();
    foreach (array($missingSet, $noTargetSet, $emptyTargetSet) as $invalidSet) {
        config_fixture(array('commands' => array($invalidSet)));
        expect_status(hbs_dispatch('register', $setHeaders, $now + 162), 503, 'set command needs value and explicit nonempty audience');
    }
    foreach (array('register', 'offline', 'refresh_notice', 'check_update', 'broadcast', 'exit') as $otherType) {
        $unexpectedSet = $setCommand; $unexpectedSet['type'] = $otherType;
        config_fixture(array('commands' => array($unexpectedSet)));
        expect_status(hbs_dispatch('register', $setHeaders, $now + 163), 503, 'szlmid field rejected on ' . $otherType);
    }

    foreach (array(
        array('endpoint' => 'http://example.com/'),
        array('endpoint' => '/relative/path'),
        array('endpoint' => 'https://user:pass@example.com/path'),
        array('interval' => -1), array('interval' => '0'),
        array('commands' => array(array('id' => 'bad-all', 'type' => 'exit', 'target' => array('all' => 'true')))),
        array('commands' => array(array('id' => 'empty', 'type' => 'offline', 'target' => array()))),
        array('commands' => array(array('id' => 'a', 'type' => 'offline', 'target' => array('ssaids' => array('1234567890abcdef'))), array('id' => 'a', 'type' => 'exit', 'target' => array('uids' => array(str_repeat('1', 32)))))),
    ) as $bad) {
        config_fixture($bad);
        expect_status(hbs_dispatch('register', $headers, $now + 200), 503, 'invalid config fails closed');
    }
    config_fixture(array('endpoint' => 'https://arbitrary.example.net:8443/custom/path?channel=app', 'interval' => 0));
    $arbitrary = register_fixture($headers, $now + 201);
    check($arbitrary['body']['endpoint'] === 'https://arbitrary.example.net:8443/custom/path?channel=app' && $arbitrary['body']['interval'] === 0, 'arbitrary HTTPS endpoint exact register response');
    $future = $now + 201 + 31 * 86400;
    expect_status(beat_fixture($arbitrary['body']['requestid'], $future), 409, 'expired session re-registers');
    $expiredBefore = hbs_cleanup($future, false);
    check($expiredBefore['sessions'] > 0 && $expiredBefore['identities'] > 0 && !$expiredBefore['deleted'], 'cleanup dry run reports expired rows');
    $deleted = hbs_cleanup($future, true);
    check($deleted['sessions'] === $expiredBefore['sessions'] && $deleted['deleted'], 'cleanup deletes only expired rows');
    $live = register_fixture($headers, $future);
    $cleanupAgain = hbs_cleanup($future, true);
    check($cleanupAgain['sessions'] === 0 && $cleanupAgain['identities'] === 0, 'cleanup retains active day/zero-safe sessions');
    expect_status(beat_fixture($live['body']['requestid'], $future + 1), 200, 'live session remains after cleanup');

    // IP binding: source identity comes from the trusted helper, not the ESA origin peer or
    // caller-controlled device headers. All writes below remain inside this isolated fixture.
    $ipClock = $future + 100;
    $ipHeaders = fixture_headers('ab12cd34ef56ab78', str_repeat('9', 32));
    $ipHeaders['REMOTE_ADDR'] = '192.0.2.1';
    $ipHeaders['HTTP_ALI_REAL_CLIENT_IP'] = '198.51.100.10';
    $ipHeaders['HTTP_X_FORWARDED_FOR'] = '203.0.113.1, 198.51.100.10';
    config_fixture();
    $ipReg = register_fixture($ipHeaders, $ipClock);
    $ipToken = $ipReg['body']['requestid'];
    check(session_fixture($ipToken)['registration_ip'] === '198.51.100.10', 'registration binds trusted actual IP');
    $same = beat_fixture($ipToken, $ipClock + 1, array('REMOTE_ADDR' => '192.0.2.200',
        'HTTP_ALI_REAL_CLIENT_IP' => '198.51.100.10', 'HTTP_X_FORWARDED_FOR' => '203.0.113.99, 198.51.100.10',
        'HTTP_X_REAL_IP' => '198.51.100.77'));
    expect_status($same, 200, 'changing origin peer and spoofed proxy prefix does not change actual IP');
    $ipToken = $same['body']['requestid'];
    $rowCount = count(shared_rows()); $touchCount = count($GLOBALS['hbs_test_touches']);
    $beforeChangedIp = session_fixture($ipToken);
    $changed = beat_fixture($ipToken, $ipClock + 2, array('HTTP_ALI_REAL_CLIENT_IP' => '198.51.100.11',
        'HTTP_X_FORWARDED_FOR' => '198.51.100.10'));
    expect_status($changed, 409, 'changed actual IP requires registration');
    check($changed['body']['commands'][0]['type'] === 'register' && !isset($changed['body']['requestid']), 'IP mismatch returns existing register protocol without new token');
    check(session_fixture($ipToken) === $beforeChangedIp, 'IP rejection never consumes token or changes registered device');
    check(count(shared_rows()) === $rowCount && count($GLOBALS['hbs_test_touches']) === $touchCount, 'IP rejection does not count heartbeat or touch installation stats');
    $ipHeaders['HTTP_ALI_REAL_CLIENT_IP'] = '198.51.100.11';
    $ipReg2 = register_fixture($ipHeaders, $ipClock + 3);
    check(session_fixture($ipReg2['body']['requestid'])['registration_ip'] === '198.51.100.11', 'new registration rebinds actual IP');
    expect_status(beat_fixture($ipReg2['body']['requestid'], $ipClock + 4,
        array('HTTP_ALI_REAL_CLIENT_IP' => '198.51.100.11')), 200, 'new IP registration immediately online');
    expect_status(beat_fixture($ipToken, $ipClock + 4,
        array('HTTP_ALI_REAL_CLIENT_IP' => '198.51.100.10')), 409, 'old session remains superseded after IP re-registration');
    $ipRows = shared_rows();
    check(end($ipRows)['ip'] === '198.51.100.11' && end($ipRows)['ssaid'] === $ipHeaders['HTTP_X_CLIENT_SSAID'], 'accepted new IP writes original device to legacy log');

    // Existing pre-rule sessions cannot silently accept an arbitrary source as their binding.
    $legacyReg = register_fixture($ipHeaders, $ipClock + 5);
    $legacyToken = $legacyReg['body']['requestid']; $legacySession = session_fixture($legacyToken);
    unset($legacySession['registration_ip']);
    hbs_atomic_json(hbs_row_path('sessions', hbs_token_parts($legacyToken)['key']), $legacySession);
    $rowCount = count(shared_rows());
    $legacyReply = beat_fixture($legacyToken, $ipClock + 6, array('HTTP_ALI_REAL_CLIENT_IP' => '198.51.100.11'));
    expect_status($legacyReply, 409, 'pre-rule unbound session migrates by registration');
    check($legacyReply['body']['commands'][0]['type'] === 'register' && count(shared_rows()) === $rowCount, 'migration command creates no beat row');

    $v6Headers = fixture_headers('1234abcd5678ef90', str_repeat('8', 32));
    $v6Headers['REMOTE_ADDR'] = '2001:0db8:0000:0000:0000:0000:0000:0001';
    $v6Reg = register_fixture($v6Headers, $ipClock + 7);
    check(session_fixture($v6Reg['body']['requestid'])['registration_ip'] === '2001:db8::1', 'IPv6 binding canonicalized');
    $v6Beat = beat_fixture($v6Reg['body']['requestid'], $ipClock + 8, array('REMOTE_ADDR' => '2001:DB8::1'));
    expect_status($v6Beat, 200, 'IPv6 case and compressed spelling stay same address');
    expect_status(beat_fixture($v6Beat['body']['requestid'], $ipClock + 9,
        array('REMOTE_ADDR' => '2001:db8::2')), 409, 'different IPv6 address requires registration');
    $mappedHeaders = fixture_headers('ffeeddccbbaa9876', str_repeat('7', 32));
    $mappedHeaders['REMOTE_ADDR'] = '::ffff:203.0.113.42';
    $mappedReg = register_fixture($mappedHeaders, $ipClock + 10);
    check(session_fixture($mappedReg['body']['requestid'])['registration_ip'] === '203.0.113.42', 'mapped IPv4 normalized to IPv4');
    $mappedBeat = beat_fixture($mappedReg['body']['requestid'], $ipClock + 11);
    expect_status($mappedBeat, 200, 'mapped IPv4 and IPv4 are equivalent peers');
    expect_status(beat_fixture($mappedBeat['body']['requestid'], $ipClock + 12, array('REMOTE_ADDR' => '')), 409, 'unknown heartbeat IP requires registration');
    $missingIp = fixture_headers(); $missingIp['REMOTE_ADDR'] = '';
    expect_status(hbs_dispatch('register', $missingIp, $ipClock + 13), 400, 'registration cannot create an unbound session');
    $xffHeaders = fixture_headers('9876abcd1234ef56', str_repeat('6', 32));
    $xffHeaders['HTTP_X_FORWARDED_FOR'] = '192.0.2.44, 203.0.113.8';
    $xffReg = register_fixture($xffHeaders, $ipClock + 14);
    expect_status(beat_fixture($xffReg['body']['requestid'], $ipClock + 15,
        array('REMOTE_ADDR' => '192.0.2.222', 'HTTP_X_FORWARDED_FOR' => '198.51.100.77, 203.0.113.8')), 200,
        'XFF last-address fallback tolerates origin peer and prefix changes');
    check(hbs_normalize_ip('garbage') === '' && hbs_normalize_ip('') === '', 'invalid addresses cannot form a binding');

    // Independent optional report capability: no default response changes, no heartbeat/IP dependency.
    $reportClock = 2100000000;
    config_fixture();
    $reportHeaders = fixture_headers('0123456789abcdef', str_repeat('7', 32));
    $noReport = register_fixture($reportHeaders, $reportClock);
    check(!isset($noReport['body']['session']), 'report session opt-in only');
    $reportHeaders['HTTP_X_REQUEST_SESSION'] = 'true';
    $reportReg = register_fixture($reportHeaders, $reportClock + 1);
    $reportToken = $reportReg['body']['session'];
    check((bool) preg_match('/^r1\.[a-f0-9]{64}$/D', $reportToken), 'independent random report bearer');
    check($reportReg['body']['session_expires_at'] === $reportClock + 1 + 86400, 'fixed 24h report expiry');
    $capReportHeaders = fixture_headers('0123456789abcdee', str_repeat('3', 32));
    $capReportHeaders['HTTP_X_REQUEST_SESSION'] = 'true';
    $capReportHeaders['HTTP_X_HEARTBEAT_CAPABILITIES'] = 'set_szlmid';
    $capReportReg = register_fixture($capReportHeaders, $reportClock + 1);
    $capReportRows = glob(rps_dir() . '/sessions/*/*.log') ?: array();
    foreach ($capReportRows as $capReportPath) {
        check(!array_key_exists('heartbeat_capabilities', rps_read($capReportPath)['meta']), 'heartbeat capability does not alter report snapshot');
    }
    $reportBeat = beat_fixture($reportReg['body']['requestid'], $reportClock + 2, array('HTTP_X_REQUEST_SESSION' => 'true'));
    expect_status($reportBeat, 200, 'opt-in beat');
    check($reportBeat['body']['session'] !== $reportToken, 'explicit re-request mints new hash-only bearer');
    $rejected = beat_fixture($reportReg['body']['requestid'], $reportClock + 3, array('HTTP_X_REQUEST_SESSION' => 'true'));
    expect_status($rejected, 409, 'consumed heartbeat rejected');
    check(!isset($rejected['body']['session']), 'rejected beat cannot mint session');
    $reportRequest = array('REQUEST_METHOD' => 'POST', 'HTTP_SESSION' => $reportToken,
        'HTTP_FUNCTION' => 'szlmid_rotation', 'REMOTE_ADDR' => '198.51.100.99',
        'HTTP_X_CLIENT_SSAID' => 'spoofed');
    $payload = '{"event_id":"test-event-1","result":"success","szlmid":"new-id","reason":"startup","nested":{"a":1}}';
    $touchesBefore = count($GLOBALS['hbs_test_touches']);
    $accessBefore = array();
    foreach (glob(DATA_DIR . '/access-*.log') ?: array() as $file) { $accessBefore[$file] = file_get_contents($file); }
    expect_status(rps_dispatch($reportRequest, $payload, $reportClock + 1000), 200, 'expired heartbeat and changed IP do not expire report');
    expect_status(rps_dispatch($reportRequest, $payload, $reportClock + 1001), 200, 'idempotent retry');
    $events = glob(rps_dir() . '/events/*/*.log') ?: array();
    check(count($events) === 1, 'event ID records only once');
    $event = rps_read($events[0]);
    check($event['meta']['ssaid'] === '0123456789abcdef' && $event['meta']['uid'] === str_repeat('7', 32), 'immutable registered device identity');
    check($event['ip'] === '198.51.100.99' && $event['function'] === 'szlmid_rotation' && $event['payload']['nested']['a'] === 1, 'payload IP and function recorded');
    check(count($GLOBALS['hbs_test_touches']) === $touchesBefore, 'report does not touch statistics');
    foreach ($accessBefore as $file => $text) { check(file_get_contents($file) === $text, 'report does not append shared access'); }
    $newReportReg = register_fixture($reportHeaders, $reportClock + 1002);
    expect_status(rps_dispatch($reportRequest, $payload, $reportClock + 1003), 200, 're-registration does not revoke old report bearer');
    expect_status(rps_dispatch(array_replace($reportRequest, array('HTTP_SESSION' => $newReportReg['body']['session'])), $payload, $reportClock + 1004), 200, 'retry with refreshed bearer');
    check(count(glob(rps_dir() . '/events/*/*.log') ?: array()) === 1, 'dedup survives bearer refresh');
    expect_status(rps_dispatch($reportRequest, $payload, $reportClock + 86401), 401, 'exact expiry boundary');
    expect_status(rps_dispatch(array_replace($reportRequest, array('HTTP_SESSION' => 'bad')), '', $reportClock + 10), 401, 'invalid report bearer');
    expect_status(rps_dispatch(array_replace($reportRequest, array('HTTP_SESSION' => '')), '', $reportClock + 10), 400, 'missing session header');
    expect_status(rps_dispatch(array_replace($reportRequest, array('HTTP_FUNCTION' => '../x')), '', $reportClock + 10), 400, 'invalid function');
    foreach (array('[]', 'null', '1', '{broken') as $raw) {
        expect_status(rps_dispatch($reportRequest, $raw, $reportClock + 10), 400, 'non-object or malformed JSON rejected');
    }
    expect_status(rps_dispatch($reportRequest, str_repeat('x', 65537), $reportClock + 10), 413, 'bounded body');
    $boundary = '{"x":"' . str_repeat('x', 65528) . '"}';
    check(strlen($boundary) === 65536, 'boundary fixture');
    expect_status(rps_dispatch(array_replace($reportRequest, array('HTTP_FUNCTION' => 'future_function')), $boundary, $reportClock + 10), 200, '64KiB exact allowed');
    foreach (array('{"result":"success","szlmid":""}', '{"result":"failure","szlmid":"old-id"}', '{"result":"discarded","szlmid":"old-id"}', '{"result":"other"}') as $raw) {
        expect_status(rps_dispatch($reportRequest, $raw, $reportClock + 10), 400, 'invalid rotation outcome rejected');
    }
    expect_status(rps_dispatch($reportRequest, '{"result":"failure","szlmid":null}', $reportClock + 10), 200, 'failure without retained ID accepted');
    expect_status(rps_dispatch(array_replace($reportRequest, array('REQUEST_METHOD' => 'GET')), '', $reportClock + 10), 200, 'GET report allowed');
    expect_status(rps_dispatch($reportRequest, '', $reportClock + 10), 200, 'POST body optional');
    expect_status(rps_dispatch(array_replace($reportRequest, array('REQUEST_METHOD' => 'PUT')), '', $reportClock + 10), 405, 'report method restricted');
    foreach (array_merge(glob(rps_dir() . '/sessions/*/*.log') ?: array(), glob(rps_dir() . '/events/*/*.log') ?: array()) as $file) {
        $text = file_get_contents($file);
        check(strpos($text, $reportToken) === false && strpos($text, 'v2.') === false, 'no raw bearer persisted');
    }

    // The actual wrappers use only the fixture root. CLI cannot inspect HTTP headers, but cookie stripping is executed.
    $_SERVER = array('REQUEST_METHOD' => 'GET', 'HTTP_REQUESTID' => 'bad-token');
    ob_start();
    include $fixtureRoot . '/heartbeat_endpoint/index.php';
    $wrapperJson = ob_get_clean();
    check(http_response_code() === 409 && json_decode($wrapperJson, true)['code'] === 409, 'real skinny entrypoint delegates correctly');
    $_SERVER = $headers;
    ob_start();
    include $fixtureRoot . '/heartbeat_registration_endpoint/index.php';
    $wrapperJson = ob_get_clean();
    check(http_response_code() === 200 && json_decode($wrapperJson, true)['endpoint'] === hbs_config()['endpoint'], 'real fixed register entrypoint delegates correctly');
    foreach (headers_list() as $header) {
        check(stripos($header, 'Set-Cookie:') !== 0, 'response strips bootstrap cookie');
    }
    foreach (array_merge(glob(DATA_DIR . '/access-*.log') ?: array(), glob(hbs_private_dir() . '/register-*.log') ?: array()) as $log) {
        $text = (string) file_get_contents($log);
        check(strpos($text, '"requestid"') === false && strpos($text, 'v2.') === false && strpos($text, 'current_hash') === false, 'no bearer tokens or hashes in logs');
    }
    echo 'PASS ' . $tests . " assertions; isolated fixture root removed at exit.\n";
} catch (Throwable $error) {
    fwrite(STDERR, $error->getMessage() . "\n" . $error->getTraceAsString() . "\n");
    exit(1);
}
