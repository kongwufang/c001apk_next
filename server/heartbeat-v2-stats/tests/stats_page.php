<?php
/**
 * Isolated stats.php integration checks, no live server or production state required.
 * Run: php tests/stats_page.php
 * Needs only PHP CLI + proc_open; uses PHP_BINARY for every child request.
 */
declare(strict_types=1);

if (PHP_SAPI !== 'cli') {
    http_response_code(400);
    exit("CLI only\n");
}
if (!function_exists('proc_open')) {
    fwrite(STDERR, "proc_open is required for isolated page requests\n");
    exit(1);
}

$source = dirname(__DIR__) . '/stats.php';
$root = sys_get_temp_dir() . '/hbr-stats-page-' . bin2hex(random_bytes(8));
if (!mkdir($root . '/data', 0700, true)) {
    throw new RuntimeException('Cannot create isolated fixture');
}
$checks = 0;
$requestNumber = 0;
$failed = false;

function check($condition, string $message): void
{
    global $checks;
    if (!$condition) {
        throw new RuntimeException($message);
    }
    $checks++;
}

function put_json(string $file, array $value): void
{
    $raw = json_encode($value, JSON_THROW_ON_ERROR | JSON_PRESERVE_ZERO_FRACTION);
    if (file_put_contents($file, $raw) === false) {
        throw new RuntimeException('Cannot write fixture JSON');
    }
}

/** Delete only the exact temporary fixture created above, never traverse symlinks. */
function remove_fixture(string $path, string $root): void
{
    if ($path !== $root && strpos($path, $root . DIRECTORY_SEPARATOR) !== 0) {
        throw new RuntimeException('Refusing cleanup outside fixture');
    }
    if (is_link($path) || !is_dir($path)) {
        if (file_exists($path) || is_link($path)) {
            unlink($path);
        }
        return;
    }
    foreach (new FilesystemIterator($path, FilesystemIterator::SKIP_DOTS) as $entry) {
        remove_fixture($entry->getPathname(), $root);
    }
    rmdir($path);
}

function request_page(string $query): array
{
    global $root, $requestNumber;
    $metaFile = $root . '/request-' . (++$requestNumber) . '.json';
    $pipes = array();
    $process = proc_open(array(
        PHP_BINARY, '-d', 'display_errors=stderr', '-d', 'error_reporting=-1',
        $root . '/request.php', $query, $metaFile,
    ), array(0 => array('pipe', 'r'), 1 => array('pipe', 'w'), 2 => array('pipe', 'w')),
        $pipes, $root, null, array('bypass_shell' => true));
    if (!is_resource($process)) {
        throw new RuntimeException('Cannot launch PHP child');
    }
    fclose($pipes[0]);
    $body = stream_get_contents($pipes[1]);
    $errors = stream_get_contents($pipes[2]);
    fclose($pipes[1]);
    fclose($pipes[2]);
    $status = proc_close($process);
    check($status === 0, 'PHP child failed: ' . $errors);
    check($errors === '', 'PHP child emitted warnings/errors: ' . $errors);
    check(is_file($metaFile), 'PHP child did not produce request metadata');
    $meta = json_decode((string) file_get_contents($metaFile), true, 512, JSON_THROW_ON_ERROR);
    return array('body' => $body, 'meta' => $meta);
}

function online_request(string $tab = 'all'): array
{
    $response = request_page(http_build_query(array('format' => 'online', 'tab' => $tab,
        'key' => 'PRIVATE_ADMIN_SENTINEL')));
    $response['json'] = json_decode($response['body'], true, 512, JSON_THROW_ON_ERROR);
    $keys = array_keys($response['json']);
    sort($keys);
    check($keys === array('available', 'code', 'observed_at', 'online_count', 'scope'),
        'Online JSON must contain only public aggregate fields (no interval or branches)');
    check($response['meta']['statlib_loaded'] === false, 'Online endpoint loaded stat_lib.php');
    check($response['meta']['snapshot_calls'] === 1, 'Online endpoint did not take exactly one snapshot');
    check($response['meta']['interval_calls'] === 0, 'Online endpoint should not separately load interval');
    check($response['meta']['snapshot_saw_aggregate'] === false, 'Online endpoint reached aggregate loading');
    return $response;
}

function check_online(array $response, ?int $count, string $scope, bool $available = true): void
{
    check($response['meta']['http_status'] === ($available ? 200 : 503), 'Incorrect online HTTP status');
    check($response['json']['code'] === ($available ? 0 : 503), 'Incorrect online JSON code');
    check($response['json']['available'] === $available, 'Incorrect online availability');
    check($response['json']['online_count'] === $count, 'Incorrect online count for ' . $scope);
    check($response['json']['scope'] === $scope, 'Incorrect online scope');
    check(is_float($response['json']['observed_at']), 'Observation time must be an epoch float');
}

function check_html_online(array $response, string $number, string $label): void
{
    check($response['meta']['http_status'] === 200, 'HTML request failed');
    check(strpos($response['body'], 'id="online-count">' . $number . '</div>') !== false,
        'HTML online card has incorrect value');
    check(strpos($response['body'], '当前在线（' . $label . '）') !== false,
        'HTML online card has incorrect scope label');
    check(strpos($response['body'], 'aria-live="polite"') !== false, 'Online card needs polite live region');
    check(strpos($response['body'], '仅新版心跳 · 实时 · 每5秒刷新') !== false,
        'Online card must explain source and refresh rate');
    check($response['meta']['snapshot_calls'] === 1, 'HTML should take one fresh snapshot');
    check($response['meta']['snapshot_saw_aggregate'] === true, 'HTML snapshot must follow cached aggregate load');
    check($response['meta']['scan_calls'] === 0, 'Seeded HTML must not traverse historical state');
}

try {
    check(copy($source, $root . '/stats.php'), 'Cannot copy page into fixture');
    file_put_contents($root . '/conf.php', "<?php\ndefine('DATA_DIR', __DIR__ . '/data');\ndefine('STATS_KEY', 'fixture-admin');\ndate_default_timezone_set('Asia/Shanghai');\n");
    file_put_contents($root . '/heartbeat_runtime_lib.php', <<<'PHP'
<?php
function hbr_online_snapshot(?float $clock = null): array
{
    $GLOBALS['fixture_snapshot_calls'] = ($GLOBALS['fixture_snapshot_calls'] ?? 0) + 1;
    $GLOBALS['fixture_snapshot_saw_aggregate'] = isset($GLOBALS['S']['stats_schema']);
    $fixture = json_decode(file_get_contents(__DIR__ . '/runtime.json'), true, 512, JSON_THROW_ON_ERROR);
    if (!empty($fixture['snapshot_throw'])) {
        throw new RuntimeException('private runtime failure');
    }
    return $fixture['snapshot'];
}
function hbr_new_interval(): ?int
{
    $GLOBALS['fixture_interval_calls'] = ($GLOBALS['fixture_interval_calls'] ?? 0) + 1;
    $fixture = json_decode(file_get_contents(__DIR__ . '/runtime.json'), true, 512, JSON_THROW_ON_ERROR);
    if (!empty($fixture['interval_throw'])) {
        throw new RuntimeException('private interval failure');
    }
    return $fixture['interval'] ?? null;
}
PHP
    );
    file_put_contents($root . '/request.php', <<<'PHP'
<?php
parse_str($argv[1], $_GET);
$_SERVER['REQUEST_METHOD'] = 'GET';
$_SERVER['REMOTE_ADDR'] = '198.51.100.77';
$_POST = array('body' => 'PRIVATE_BODY_SENTINEL');
$_COOKIE = array('session' => 'PRIVATE_COOKIE_SENTINEL');
http_response_code(200);
set_error_handler(static function ($severity, $message, $file, $line) {
    if (error_reporting() & $severity) {
        throw new ErrorException($message, 0, $severity, $file, $line);
    }
    return false;
});
$metaFile = $argv[2];
register_shutdown_function(static function () use ($metaFile) {
    file_put_contents($metaFile, json_encode(array(
        'http_status' => http_response_code(),
        'statlib_loaded' => $GLOBALS['fixture_statlib_loaded'] ?? false,
        'snapshot_calls' => $GLOBALS['fixture_snapshot_calls'] ?? 0,
        'interval_calls' => $GLOBALS['fixture_interval_calls'] ?? 0,
        'snapshot_saw_aggregate' => $GLOBALS['fixture_snapshot_saw_aggregate'] ?? false,
        'scan_calls' => $GLOBALS['fixture_scan_calls'] ?? 0,
        'write_calls' => $GLOBALS['fixture_write_calls'] ?? 0,
        'live_interval' => $GLOBALS['S']['beat_interval'] ?? null,
    ), JSON_THROW_ON_ERROR));
});
require __DIR__ . '/stats.php';
PHP
    );
    // Any attempt to include stat_lib or compute a cache on online requests must fail.
    file_put_contents($root . '/stat_lib.php', "<?php\nthrow new RuntimeException('Online path reached stat_lib.php');\n");
    $mainA = '9e7692d0d3f9' . str_repeat('a', 52);
    $mainB = '9e7692d0d3f9' . str_repeat('b', 52);
    $test = '19cba2019ddc' . str_repeat('c', 52);
    $downA = 'abcdef123456' . str_repeat('d', 52);
    $downB = 'abcdef123456' . str_repeat('e', 52);
    $newBranch = 'f00df00df00d' . str_repeat('f', 52);
    $snapshot = array(
        'available' => true, 'online_count' => 23, 'observed_at' => 1797147770.125,
        'interval' => 7, 'branches' => array($mainA => 3, $mainB => 2, $test => 4,
            $downA => 6, $downB => 1, $newBranch => 2, 'nosig' => 1),
        'uid' => 'PRIVATE_DEVICE_SENTINEL', 'ip' => '198.51.100.77',
        'token' => 'PRIVATE_TOKEN_SENTINEL', 'body' => 'PRIVATE_BODY_SENTINEL',
    );
    $runtime = array('snapshot' => $snapshot, 'interval' => 7);
    put_json($root . '/runtime.json', $runtime);

    // No cache: lightweight path must neither scan nor create historical cache/lock files.
    $response = online_request();
    check_online($response, 23, 'all');
    check($response['json']['observed_at'] === $snapshot['observed_at'], 'Online observation time is not fresh');
    check(!file_exists($root . '/data/stats_cache.json'), 'Online endpoint created historical cache');
    check(!file_exists($root . '/data/stats_cache.lock'), 'Online endpoint acquired historical stats lock');
    foreach (array($mainA, $mainB, $test, $downA, $downB, $newBranch,
        'PRIVATE_DEVICE_SENTINEL', 'PRIVATE_TOKEN_SENTINEL', 'PRIVATE_BODY_SENTINEL',
        'PRIVATE_COOKIE_SENTINEL', 'PRIVATE_ADMIN_SENTINEL', '198.51.100.77') as $secret) {
        check(strpos($response['body'], $secret) === false, 'Online endpoint leaked private fixture data');
    }

    // Obsolete stats schema must not stop online requests, including the official fallback.
    put_json($root . '/data/stats_cache.json', array('ts' => 1, 'data' => array('stats_schema' => 1)));
    check_online(online_request('main'), 9, 'main');
    check_online(online_request('abcdef123456'), 7, 'branch');
    check_online(online_request($downA), 6, 'branch');
    check_online(online_request(strtoupper($downA)), 6, 'branch');
    check_online(online_request('abc'), 0, 'branch');
    check_online(online_request('nosig'), 1, 'branch');
    check_online(online_request('f00df00df00d'), 2, 'branch');
    check_online(online_request(''), 23, 'all');

    // Read the current official file, not cached official_prefixes; overlapping entries count once.
    file_put_contents($root . '/data/official_sigs.txt', "# fixture\nABCDEF123456 main\nabcdef123456d test\n9e7692d0d3f9 invalid-kind\n");
    check_online(online_request('main'), 7, 'main');
    file_put_contents($root . '/data/official_sigs.txt', "f00df00df00d test\n");
    check_online(online_request('main'), 2, 'main');
    file_put_contents($root . '/data/official_sigs.txt', "# no accepted entries\nabc unsupported\n");
    check_online(online_request('main'), 9, 'main');
    unlink($root . '/data/official_sigs.txt');

    $runtime['snapshot']['available'] = false;
    $runtime['snapshot']['online_count'] = 0;
    put_json($root . '/runtime.json', $runtime);
    check_online(online_request(), null, 'all', false);
    check_online(online_request('main'), null, 'main', false);
    $runtime['snapshot'] = $snapshot;
    $runtime['snapshot']['branches'] = null;
    put_json($root . '/runtime.json', $runtime);
    check_online(online_request('main'), null, 'main', false);
    check_online(online_request('abcdef123456'), null, 'branch', false);
    $runtime['snapshot'] = $snapshot;
    $runtime['snapshot']['branches'][$downA] = -1;
    put_json($root . '/runtime.json', $runtime);
    check_online(online_request('main'), null, 'main', false);
    $runtime['snapshot'] = $snapshot;
    $runtime['snapshot_throw'] = true;
    put_json($root . '/runtime.json', $runtime);
    check_online(online_request(), null, 'all', false);
    unset($runtime['snapshot_throw']);
    put_json($root . '/runtime.json', $runtime);

    file_put_contents($root . '/stat_lib.php', <<<'PHP'
<?php
$GLOBALS['fixture_statlib_loaded'] = true;
function stat_scan(): array
{
    $GLOBALS['fixture_scan_calls'] = ($GLOBALS['fixture_scan_calls'] ?? 0) + 1;
    return json_decode(file_get_contents(__DIR__ . '/scan.json'), true, 512, JSON_THROW_ON_ERROR);
}
function stat_write_json_file(string $file, array $value): bool
{
    $GLOBALS['fixture_write_calls'] = ($GLOBALS['fixture_write_calls'] ?? 0) + 1;
    $temp = $file . '.fixture-' . getmypid();
    if (file_put_contents($temp, json_encode($value, JSON_THROW_ON_ERROR)) === false) {
        return false;
    }
    return rename($temp, $file);
}
PHP
    );
    $aggregate = array(
        'stats_schema' => 2, 'installs' => 37, 'ids_installs' => 99,
        'active_today' => 15, 'active_24h' => 17, 'active_7' => 24, 'active_30' => 31,
        'new_today' => 2, 'new_7' => 8, 'beat_count' => 999, 'beat_users' => 25,
        'beat_interval' => 999999, 'play_seconds' => 123, 'branch_count' => 3,
        'branch_users' => 37, 'models' => array('Fixture device' => 37),
        'systems' => array('Android 16' => 37), 'sources' => array('fixture' => 37),
        'app_vers_schema' => 1, 'app_vers' => array('1.0' => 37),
        'official_prefixes' => array('outdated-prefix'),
        'coverage' => array('from' => '20261113'),
        'curve' => array(array('day' => '20261213', 'installs' => 37,
            'active' => 17, 'new' => 2, 'status' => 'complete')),
        'beat_hourly' => array(array('t' => 1797145200, 'h' => '15:00', 'dev' => 17, 'beat' => 42)),
        'recent' => array(array('uid' => 'PRIVATE_DEVICE_SENTINEL', 'm' => 'Fixture device')),
        'branches' => array(
            array('short' => '9e7692d0d3f9', 'kind' => 'main', 'users' => 11, 'app_vers' => array('1.0' => 11)),
            array('short' => '19cba2019ddc', 'kind' => 'test', 'users' => 9, 'app_vers' => array('1.0' => 9)),
            array('short' => 'abcdef123456', 'kind' => 'downstream', 'users' => 17,
                'active24' => 12, 'app_vers' => array('1.0' => 17)),
        ),
    );
    put_json($root . '/scan.json', $aggregate);
    put_json($root . '/data/stats_cache.json', array('ts' => 1, 'data' => $aggregate));
    $cacheBefore = file_get_contents($root . '/data/stats_cache.json');
    $html = request_page('tab=all&key=fixture-admin');
    check_html_online($html, '23', '全部');
    check($html['meta']['live_interval'] === 7, 'Internal interval did not bypass cache');
    check(strpos($html['body'], 'PRIVATE_DEVICE_SENTINEL') === false, 'Existing HTML identifier masking regressed');
    check(strpos($html['body'], '总装机量') !== false && strpos($html['body'], '24 小时内活跃') !== false,
        'Historical card labels changed');
    check_html_online(request_page('tab=main'), '9', '主线');
    check_html_online(request_page('tab=abcdef123456'), '7', '支线 abcdef123456');
    // New branch is absent from the stale aggregate: online card must still be branch scoped.
    $newHtml = request_page('tab=f00df00df00d');
    check_html_online($newHtml, '2', '支线 f00df00df00d');
    check(strpos($newHtml['body'], 'data-online-tab="f00df00df00d"') !== false,
        'Polling lost the requested branch when aggregate cache fell back to all');

    $dataResponse = request_page('format=data&tab=main');
    $data = json_decode($dataResponse['body'], true, 512, JSON_THROW_ON_ERROR);
    check($data['ok'] === true && $data['ts'] === 1 && $data['data']['installs'] === 37,
        'Data format historical aggregates changed');
    check($data['data']['online_count'] === 23, 'Data format online count must remain global');
    check($data['data']['online_observed_at'] === $snapshot['observed_at'], 'Data format online time is cached');
    foreach (array('beat_count', 'beat_interval', 'beat_users', 'recent') as $privateField) {
        check(!array_key_exists($privateField, $data['data']), 'Data format privacy exclusion regressed');
    }
    check($dataResponse['meta']['snapshot_calls'] === 1 && $dataResponse['meta']['snapshot_saw_aggregate'] === true,
        'Data format should take one fresh snapshot after aggregate loading');
    check(file_get_contents($root . '/data/stats_cache.json') === $cacheBefore,
        'Live page requests must not alter historical cache');

    foreach (array(0, 1, 5000, null) as $interval) {
        $runtime['interval'] = $interval;
        put_json($root . '/runtime.json', $runtime);
        $response = request_page('format=data');
        check($response['meta']['live_interval'] === $interval, 'Current interval was clamped or replaced by legacy value');
    }
    $runtime['interval_throw'] = true;
    put_json($root . '/runtime.json', $runtime);
    check(request_page('format=data')['meta']['live_interval'] === null,
        'Unavailable interval must not fall back to cached/legacy interval');
    unset($runtime['interval_throw']);
    $runtime['interval'] = 7;
    $runtime['snapshot']['available'] = false;
    $runtime['snapshot']['online_count'] = 0;
    put_json($root . '/runtime.json', $runtime);
    check_html_online(request_page('tab=main'), '--', '主线');
    $unavailableData = json_decode(request_page('format=data')['body'], true, 512, JSON_THROW_ON_ERROR);
    check($unavailableData['data']['online_count'] === null, 'Data format must not fake zero on runtime failure');

    // Historical badges keep existing formats, values and independent cacheability; no live scan.
    $badge = request_page('format=json&metric=installs');
    $badgeJson = json_decode($badge['body'], true, 512, JSON_THROW_ON_ERROR);
    check($badgeJson === array('schemaVersion' => 1, 'label' => '装机量', 'message' => '37', 'color' => 'blue'),
        'Existing JSON badge changed');
    check($badge['meta']['snapshot_calls'] === 0, 'Historical badge unnecessarily scanned online state');
    $svg = request_page('format=svg&metric=active');
    check(strpos($svg['body'], '<svg') === 0 && strpos($svg['body'], '24小时活跃') !== false,
        'Existing SVG badge changed');
    check($svg['meta']['snapshot_calls'] === 0, 'SVG badge unnecessarily scanned online state');

    $runtime['snapshot'] = $snapshot;
    put_json($root . '/runtime.json', $runtime);
    unlink($root . '/data/stats_cache.json');
    $fallback = request_page('format=data');
    check($fallback['meta']['scan_calls'] === 1 && $fallback['meta']['write_calls'] === 1,
        'Missing cache fallback must use the shared atomic writer once');
    $written = json_decode((string) file_get_contents($root . '/data/stats_cache.json'), true, 512, JSON_THROW_ON_ERROR);
    check($written['data'] === $aggregate && $written['ts'] > 1, 'Fallback cache publication is invalid');

    // PHP CLI cannot inspect actual HTTP headers; assert the exact header policy and routing order.
    $pageSource = file_get_contents($source);
    check(strpos($pageSource, "Cache-Control: no-store, max-age=0, no-cache, must-revalidate") !== false,
        'Live responses need no-store headers');
    check(strpos($pageSource, "Pragma: no-cache") !== false && strpos($pageSource, "Expires: 0") !== false,
        'Live responses need legacy no-cache headers');
    // The three remaining public-cache formats are JSON badges, PNG and SVG;
    // data was the fourth baseline occurrence and intentionally became no-store.
    check(substr_count($pageSource, 'Cache-Control: public, max-age=600') === 3,
        'Historical badge/image cache headers changed');
    foreach (array("new URL(window.location.href)", "url.searchParams.set('format', 'online')",
        "url.searchParams.set('tab', tab)", "url.searchParams.set('_online'", "url.searchParams.delete('key')",
        "credentials: 'omit'", "cache: 'no-store'", 'new AbortController()', '}, 10000)',
        "document.addEventListener('visibilitychange'", 'active !== null', 'setTimeout(poll, 5000)',
        '数据暂未更新（保留上次结果）') as $requiredJs) {
        check(strpos($pageSource, $requiredJs) !== false, 'Missing polling safety behavior: ' . $requiredJs);
    }
    check(strpos($pageSource, '<script src=') === false, 'Live card must not add external JavaScript');
    echo 'OK: ' . $checks . ' checks across ' . $requestNumber . " isolated PHP page requests\n";
} catch (Throwable $error) {
    fwrite(STDERR, 'FAIL: ' . $error->getMessage() . "\n");
    $failed = true;
} finally {
    $resolvedRoot = realpath($root);
    $resolvedTemp = realpath(sys_get_temp_dir());
    if ($resolvedRoot !== false && $resolvedTemp !== false
        && dirname($resolvedRoot) === $resolvedTemp
        && strpos(basename($resolvedRoot), 'hbr-stats-page-') === 0) {
        remove_fixture($resolvedRoot, $resolvedRoot);
    }
}
exit($failed ? 1 : 0);
