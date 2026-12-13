<?php
/** Isolated regression test: php server/heartbeat-v2-stat-compat/concurrency_test.php. */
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

$tests = 0;
$workers = array();
function concurrency_check($condition, string $message): void
{
    $GLOBALS['tests']++;
    if (!$condition) { throw new RuntimeException('FAIL: ' . $message); }
}
function concurrency_wait(callable $condition, string $message, float $seconds = 15.0): void
{
    $deadline = microtime(true) + $seconds;
    do {
        clearstatcache(); // Gates/readiness are created by other PHP processes.
        if ($condition()) { return; }
        usleep(1000);
    } while (microtime(true) < $deadline);
    throw new RuntimeException('Timed out: ' . $message);
}
function concurrency_remove_temp(string $path): void
{
    if (is_link($path) || !is_dir($path)) { unlink($path); return; }
    foreach (new DirectoryIterator($path) as $entry) {
        if (!$entry->isDot()) { concurrency_remove_temp($entry->getPathname()); }
    }
    rmdir($path);
}
function concurrency_worker_root(string $root): string
{
    $real = realpath($root);
    $temp = realpath(sys_get_temp_dir());
    $parent = $real === false ? '' : dirname($real);
    if ($real === false || $temp === false || is_link($root) || basename($real) !== 'c001apk'
        || dirname($parent) !== $temp || strpos(basename($parent), 'hbs-stat-concurrency-') !== 0) {
        throw new RuntimeException('worker requires a freshly created isolated fixture');
    }
    return $real;
}
function concurrency_spawn(string $mode, array $options = array()): int
{
    $id = count($GLOBALS['workers']);
    $base = $GLOBALS['fixtureRoot'] . '/control/worker-' . $id;
    $descriptors = array(
        0 => array('file', PHP_OS_FAMILY === 'Windows' ? 'NUL' : '/dev/null', 'r'),
        1 => array('file', $base . '.out', 'w'),
        2 => array('file', $base . '.err', 'w'),
    );
    // Use the actual CLI interpreter, no shell and no production configuration/network.
    $process = proc_open(array(PHP_BINARY, '-d', 'display_errors=stderr', __FILE__, '--worker',
        $GLOBALS['fixtureRoot'], $mode, (string) $id,
        json_encode($options, JSON_THROW_ON_ERROR)), $descriptors, $pipes);
    if (!is_resource($process)) { throw new RuntimeException('could not start PHP worker'); }
    $GLOBALS['workers'][$id] = array('process' => $process, 'base' => $base, 'exit' => null, 'closed' => false);
    return $id;
}
function concurrency_running(int $id): bool
{
    $worker =& $GLOBALS['workers'][$id];
    if ($worker['closed']) { return false; }
    $status = proc_get_status($worker['process']);
    if (!$status['running'] && $status['exitcode'] >= 0) { $worker['exit'] = $status['exitcode']; }
    return $status['running'];
}
function concurrency_join(int $id): array
{
    concurrency_wait(function () use ($id) { return !concurrency_running($id); }, 'PHP worker ' . $id);
    $worker =& $GLOBALS['workers'][$id];
    $exit = proc_close($worker['process']);
    $worker['closed'] = true;
    if ($exit < 0 && $worker['exit'] !== null) { $exit = $worker['exit']; }
    $out = file_get_contents($worker['base'] . '.out');
    $err = file_get_contents($worker['base'] . '.err');
    concurrency_check($exit === 0, 'PHP worker ' . $id . ' exited ' . $exit . ': ' . substr($err . $out, 0, 4096));
    return $out === '' ? array() : json_decode($out, true, 512, JSON_THROW_ON_ERROR);
}
function concurrency_ready(int $id): bool
{
    return is_file($GLOBALS['workers'][$id]['base'] . '.ready');
}
function concurrency_group_ready(array $ids): void
{
    concurrency_wait(function () use ($ids) {
        foreach ($ids as $id) { if (!concurrency_ready($id)) { return false; } }
        return true;
    }, 'all PHP workers ready');
}
function concurrency_group_running(array $ids): bool
{
    $running = false;
    foreach ($ids as $id) { $running = concurrency_running($id) || $running; }
    return $running;
}
function concurrency_json_payload(int $writer, int $sequence): array
{
    $payload = str_repeat(chr(65 + $writer), 131072 + ($sequence % 11));
    return array('writer' => $writer, 'seq' => $sequence, 'payload' => $payload, 'sha256' => hash('sha256', $payload));
}
function concurrency_valid_json(array $row): bool
{
    return isset($row['writer'], $row['seq'], $row['payload'], $row['sha256'])
        && is_int($row['writer']) && is_int($row['seq']) && is_string($row['payload'])
        && hash('sha256', $row['payload']) === $row['sha256'];
}
function concurrency_row(int $writer, int $sequence, int $now): array
{
    $row = array('ts' => $now - 60, 'src' => $sequence % 5 === 0 ? 'update' : 'beat',
        'ssaid' => sprintf('%016x', $writer + 1), 'app_ver' => 'fixture-' . $writer, 'app_code' => 10015,
        'sig' => '9e7692d0d3f9' . str_repeat('a', 52), 'tag' => $writer . ':' . $sequence,
        'iv' => $writer % 2 === 0 ? 60 : 3, 'padding' => str_repeat('x', 1500 + ($sequence % 7) * 137));
    if ($writer % 2 !== 0) { $row['hb_protocol'] = 2; }
    return $row;
}

if (($argv[1] ?? '') === '--worker') {
    try {
        $root = concurrency_worker_root((string) ($argv[2] ?? ''));
        $mode = (string) ($argv[3] ?? '');
        $id = (int) ($argv[4] ?? -1);
        $options = json_decode((string) ($argv[5] ?? '{}'), true, 512, JSON_THROW_ON_ERROR);
        require $root . '/stat_lib.php';
        $base = $root . '/control/worker-' . $id;
        if ($mode === 'append' || $mode === 'atomic-json') {
            file_put_contents($base . '.ready', '1');
            concurrency_wait(function () use ($options) { return is_file($options['gate']); }, 'start gate');
            for ($sequence = 0; $sequence < $options['count']; $sequence++) {
                if ($mode === 'atomic-json') {
                    if (!stat_write_json_file($options['path'], concurrency_json_payload($options['writer'], $sequence))) {
                        throw new RuntimeException('atomic JSON writer failed');
                    }
                } else {
                    $row = concurrency_row($options['writer'], $sequence, $options['now']);
                    $line = json_encode($row, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR) . "\n";
                    if ($options['writer'] % 2 === 0) {
                        // Existing legacy PHP append protocol.
                        if (file_put_contents($options['path'], $line, FILE_APPEND | LOCK_EX) !== strlen($line)) {
                            throw new RuntimeException('legacy append failed');
                        }
                    } else {
                        // Dependency-free equivalent of the new heartbeat writer: one LOCK_EX per whole row.
                        $fh = fopen($options['path'], 'ab');
                        if (!flock($fh, LOCK_EX) || !stat_write_all($fh, $line) || !fflush($fh)) {
                            throw new RuntimeException('new heartbeat append failed');
                        }
                        flock($fh, LOCK_UN);
                        fclose($fh);
                    }
                }
                usleep(1000);
            }
        } elseif ($mode === 'held-json' || $mode === 'held-append') {
            $text = $mode === 'held-json'
                ? json_encode(concurrency_json_payload(7, 1), JSON_THROW_ON_ERROR)
                : json_encode(array('held' => true), JSON_THROW_ON_ERROR) . "\n";
            $fh = fopen($options['path'], $mode === 'held-json' ? 'c+b' : 'ab');
            if (!flock($fh, LOCK_EX)) { throw new RuntimeException('writer lock failed'); }
            if ($mode === 'held-json' && !ftruncate($fh, 0)) { throw new RuntimeException('truncate failed'); }
            $half = intdiv(strlen($text), 2);
            if (!stat_write_all($fh, substr($text, 0, $half)) || !fflush($fh)) { throw new RuntimeException('half write failed'); }
            file_put_contents($base . '.ready', '1');
            concurrency_wait(function () use ($options) { return is_file($options['release']); }, 'release writer lock');
            if (!stat_write_all($fh, substr($text, $half)) || !fflush($fh)) { throw new RuntimeException('finish write failed'); }
            flock($fh, LOCK_UN);
            fclose($fh);
        } elseif ($mode === 'read-json' || $mode === 'read-lines') {
            file_put_contents($base . '.ready', '1');
            $result = $mode === 'read-json' ? stat_read_json_file($options['path']) : iterator_to_array(stat_access_lines($options['path']), false);
            file_put_contents($base . '.done', '1');
            echo json_encode($result, JSON_THROW_ON_ERROR);
        } elseif ($mode === 'append-one') {
            if (file_put_contents($options['path'], "{\"later\":true}\n", FILE_APPEND | LOCK_EX) === false) {
                throw new RuntimeException('append while reader paused failed');
            }
        } elseif ($mode === 'runtime-probe') {
            $GLOBALS['fixture_new_interval'] = $options['interval'];
            echo json_encode(array('loaded' => function_exists('hbr_new_interval'),
                'interval' => stat_new_heartbeat_interval(), 'endpoint_loaded' => function_exists('hbs_dispatch')), JSON_THROW_ON_ERROR);
        } else {
            throw new RuntimeException('unknown worker mode');
        }
        exit(0);
    } catch (Throwable $error) {
        fwrite(STDERR, $error->getMessage() . "\n" . $error->getTraceAsString() . "\n");
        exit(1);
    }
}

$tempRoot = rtrim(sys_get_temp_dir(), '/\\') . '/hbs-stat-concurrency-' . bin2hex(random_bytes(12));
mkdir($tempRoot, 0700);
register_shutdown_function(function () use ($tempRoot) {
    // Stop children before removing only this test's verified temporary directory.
    foreach ($GLOBALS['workers'] as $worker) {
        if (!$worker['closed'] && is_resource($worker['process'])) {
            proc_terminate($worker['process']);
            proc_close($worker['process']);
        }
    }
    $real = realpath($tempRoot);
    $temp = realpath(sys_get_temp_dir());
    if (!is_link($tempRoot) && $real !== false && $temp !== false && dirname($real) === $temp
        && basename($real) === basename($tempRoot) && strpos(basename($real), 'hbs-stat-concurrency-') === 0) {
        concurrency_remove_temp($real);
    }
});

try {
    $fixtureRoot = $tempRoot . '/c001apk';
    mkdir($fixtureRoot, 0700);
    mkdir($fixtureRoot . '/private-data', 0700);
    mkdir($fixtureRoot . '/private-data/heartbeat_v2', 0700);
    mkdir($fixtureRoot . '/heartbeat', 0700);
    mkdir($fixtureRoot . '/control', 0700);
    copy(__DIR__ . '/stat_lib.php', $fixtureRoot . '/stat_lib.php');
    // Deliberately do not copy/include real conf.php, heartbeat libraries or any existing data.
    file_put_contents($fixtureRoot . '/conf.php', '<?php define("DATA_DIR", __DIR__ . "/private-data"); define("STATS_KEY", "fixture-only-no-production-secret");');
    require $fixtureRoot . '/stat_lib.php';
    concurrency_check(realpath(DATA_DIR) === realpath($fixtureRoot . '/private-data'), 'fixture config only');
    concurrency_check(hash_file('sha256', __DIR__ . '/stat_lib.php') === hash_file('sha256', $fixtureRoot . '/stat_lib.php'), 'test uses complete unmodified real stat library');
    concurrency_check(!function_exists('hbr_new_interval') && !function_exists('hbs_dispatch'), 'absence of runtime/endpoint libraries remains supported');
    concurrency_check(stat_ensure_dirs(), 'fixture directories');
    $config = DATA_DIR . '/heartbeat_v2/config.log';
    $legacyConfig = $fixtureRoot . '/heartbeat/beat.json';
    $now = time();
    concurrency_check(stat_write_json_file($legacyConfig, array('interval' => 120)), 'seed independent legacy interval');
    concurrency_check(stat_new_heartbeat_interval() === 30 && stat_access_scan($now)['interval'] === 30, 'missing new config defaults to30, never old120');
    foreach (array(0, 1, 17, 86400, 172800, PHP_INT_MAX) as $value) {
        concurrency_check(stat_write_json_file($config, array('interval' => $value)), 'write exact new interval');
        concurrency_check(stat_new_heartbeat_interval() === $value && stat_access_scan($now)['interval'] === $value, 'nonnegative new interval is not clamped');
    }
    foreach (array(-1, '17', 17.5, true, null) as $value) {
        stat_write_json_file($config, array('interval' => $value));
        concurrency_check(stat_new_heartbeat_interval() === 30, 'invalid new interval cannot borrow legacy config');
    }
    file_put_contents($config, '{invalid');
    concurrency_check(stat_new_heartbeat_interval() === 30, 'malformed new config defaults independently');
    concurrency_check(stat_heartbeat_seconds(array('hb_protocol' => 2, 'iv' => 0), 120, 17) === 0, 'recorded v2 zero remains zero');
    concurrency_check(stat_heartbeat_seconds(array('hb_protocol' => 2, 'iv' => 172800), 120, 17) === 172800, 'recorded v2 interval above one day remains exact');
    concurrency_check(stat_heartbeat_seconds(array('hb_protocol' => 2), 120, 17) === 17, 'missing v2 iv uses only new fallback');
    concurrency_check(stat_heartbeat_seconds(array('hb_protocol' => 2), 120) === 120, 'two-argument helper compatibility');
    concurrency_check(stat_heartbeat_seconds(array(), 120, 17) === 120, 'missing legacy iv uses only old fallback');
    concurrency_check(stat_heartbeat_seconds(array('iv' => 1), 120, 17) === 120, 'invalid legacy iv keeps old fallback');
    concurrency_check(stat_heartbeat_seconds(array('iv' => 60), 120, 17) === 60, 'recorded legacy iv unchanged');

    // Freeze an initial prefix containing a valid-looking, but unterminated, JSON tail.
    $prefix = DATA_DIR . '/prefix.log';
    file_put_contents($prefix, "{\"first\":1}\n{\"second\":2}\n{\"tail\":3}");
    $lines = stat_access_lines($prefix);
    $lines->rewind();
    concurrency_check($lines->current() === "{\"first\":1}\n", 'prefix first complete line');
    file_put_contents($prefix, "\n{\"after\":4}\n", FILE_APPEND | LOCK_EX);
    $captured = array();
    while ($lines->valid()) { $captured[] = $lines->current(); $lines->next(); }
    concurrency_check(count($captured) === 2, 'no unterminated tail or post-capture append crosses the frozen prefix');
    concurrency_check(count(iterator_to_array(stat_access_lines($prefix), false)) === 4, 'next snapshot observes completed tail and later append');

    $long = DATA_DIR . '/long-lines.log';
    $longLine = json_encode(array('payload' => str_repeat('z', 150000)), JSON_THROW_ON_ERROR) . "\n";
    file_put_contents($long, $longLine . "{\"next\":true}\n");
    $lines = stat_access_lines($long);
    $lines->rewind();
    concurrency_check($lines->current() === $longLine, '64KiB chunks preserve long JSON rows without truncation');
    $append = concurrency_spawn('append-one', array('path' => $long));
    concurrency_join($append); // Must finish even while the reader is paused in parsing a yielded row.
    $captured = array();
    while ($lines->valid()) { $captured[] = $lines->current(); $lines->next(); }
    concurrency_check(count($captured) === 2, 'paused reader releases writer lock and still excludes later append');
    concurrency_check(count(iterator_to_array(stat_access_lines($long), false)) === 3, 'new snapshot includes append after paused scan');

    // A reader must wait for an entire in-flight writer, not consume its partial JSON/tail.
    foreach (array('json', 'append') as $kind) {
        $path = DATA_DIR . '/held-' . $kind . '.log';
        $release = $fixtureRoot . '/control/release-' . $kind;
        if ($kind === 'json') { stat_write_json_file($path, concurrency_json_payload(0, 0)); }
        else { file_put_contents($path, "{\"before\":true}\n"); }
        $writer = concurrency_spawn('held-' . $kind, array('path' => $path, 'release' => $release));
        concurrency_group_ready(array($writer));
        $reader = concurrency_spawn($kind === 'json' ? 'read-json' : 'read-lines', array('path' => $path));
        concurrency_group_ready(array($reader));
        usleep(50000);
        concurrency_check(!is_file($workers[$reader]['base'] . '.done'), $kind . ' reader waits on live writer LOCK_EX');
        file_put_contents($release, '1');
        concurrency_join($writer);
        $result = concurrency_join($reader);
        concurrency_check($kind === 'json' ? concurrency_valid_json($result) && $result['writer'] === 7
            : count($result) === 2 && json_decode($result[1], true)['held'] === true, $kind . ' reader sees completed write');
    }

    // Legacy rows missing iv retain their old policy after the current/new interval changes.
    $access = DATA_DIR . '/access-' . date('Ymd', $now - 60) . '.log';
    $historyRows = array();
    foreach (array(array(), array('iv' => 60), array('hb_protocol' => 2, 'iv' => 0),
        array('hb_protocol' => 2, 'iv' => 172800), array('hb_protocol' => 2)) as $fields) {
        $historyRows[] = array_replace(concurrency_row(0, 1, $now), $fields);
    }
    unset($historyRows[0]['iv'], $historyRows[4]['iv']);
    file_put_contents($access, implode("\n", array_map(function ($row) { return json_encode($row, JSON_THROW_ON_ERROR); }, $historyRows)) . "\n");
    stat_write_json_file($config, array('interval' => 17));
    $stats = stat_access_scan($now);
    concurrency_check($stats['interval'] === 17 && $stats['play_seconds'] === 120 + 60 + 0 + 172800 + 17, 'current and legacy interval paths are separate in real scan');
    stat_write_json_file($config, array('interval' => 0));
    $changed = stat_access_scan($now);
    concurrency_check($changed['interval'] === 0 && $changed['play_seconds'] === 120 + 60 + 0 + 172800, 'new config change cannot rewrite recorded or missing legacy intervals');
    concurrency_check(array_sum(array_column($changed['branches'], 'play')) === $changed['play_seconds'], 'branch/device play calculations use the same separated fallbacks');
    stat_write_json_file($legacyConfig, array('interval' => 1));
    concurrency_check(stat_access_scan($now)['play_seconds'] === 60 + 60 + 172800, 'invalid legacy config keeps old60 default');

    // Six real PHP writers, three legacy and three v2, share the same day file and real reader.
    file_put_contents($access, '');
    stat_write_json_file($config, array('interval' => 17));
    stat_write_json_file($legacyConfig, array('interval' => 120));
    $gate = $fixtureRoot . '/control/append-start';
    $appenders = array();
    for ($writer = 0; $writer < 6; $writer++) {
        $appenders[] = concurrency_spawn('append', array('writer' => $writer, 'count' => 50, 'path' => $access, 'now' => $now, 'gate' => $gate));
    }
    concurrency_group_ready($appenders);
    file_put_contents($gate, '1');
    $samples = 0;
    $previous = 0;
    $deadline = microtime(true) + 20;
    do {
        $seen = 0;
        foreach (stat_access_lines($access) as $line) {
            $row = json_decode($line, true, 512, JSON_THROW_ON_ERROR);
            concurrency_check(isset($row['tag']), 'concurrent prefix contains only complete original rows');
            $seen++;
        }
        concurrency_check($seen >= $previous && $seen <= 300, 'append-only snapshots are monotonic and bounded');
        $previous = $seen;
        $live = stat_access_scan($now);
        concurrency_check($live['beat_count'] <= 240, 'real concurrent aggregation never duplicates beats');
        $samples++;
        if (microtime(true) > $deadline) { throw new RuntimeException('mixed appenders did not finish'); }
    } while (concurrency_group_running($appenders));
    foreach ($appenders as $id) { concurrency_join($id); }
    $tags = array();
    foreach (stat_access_lines($access) as $line) {
        $row = json_decode($line, true, 512, JSON_THROW_ON_ERROR);
        concurrency_check(!isset($tags[$row['tag']]), 'each mixed-writer row appears once');
        $tags[$row['tag']] = true;
    }
    concurrency_check(count($tags) === 300 && $samples > 0, 'all six writers retained all50 records');
    $stats = stat_access_scan($now);
    concurrency_check($stats['beat_count'] === 240 && $stats['beat_users'] === 6 && $stats['update_users'] === 6
        && $stats['accept_update_users'] === 6 && $stats['access_dev_total'] === 6, 'exact real mixed append aggregation');
    concurrency_check($stats['play_seconds'] === 3 * 40 * 60 + 3 * 40 * 3
        && array_sum(array_column($stats['branches'], 'play')) === $stats['play_seconds'], 'no mixed-writer duration corruption');
    $pageStats = stat_scan();
    concurrency_check($pageStats['beat_interval'] === 17 && $pageStats['beat_count'] === 240,
        'fresh stat_scan exposes current new interval with unchanged access totals');

    // Concurrent atomic replacements must never share/truncate/rename one another's temporary.
    $jsonPath = DATA_DIR . '/atomic-shared.log';
    concurrency_check(stat_write_json_file($jsonPath, concurrency_json_payload(0, 0)), 'seed atomic JSON');
    $gate = $fixtureRoot . '/control/json-start';
    $jsonWriters = array();
    for ($writer = 0; $writer < 6; $writer++) {
        $jsonWriters[] = concurrency_spawn('atomic-json', array('writer' => $writer, 'count' => 40, 'path' => $jsonPath, 'gate' => $gate));
    }
    concurrency_group_ready($jsonWriters);
    file_put_contents($gate, '1');
    $reads = 0;
    $deadline = microtime(true) + 20;
    do {
        concurrency_check(concurrency_valid_json(stat_read_json_file($jsonPath)), 'concurrent atomic reader always sees complete checksum-valid JSON');
        $reads++;
        if (microtime(true) > $deadline) { throw new RuntimeException('atomic writers did not finish'); }
    } while (concurrency_group_running($jsonWriters));
    foreach ($jsonWriters as $id) { concurrency_join($id); }
    concurrency_check($reads > 0 && concurrency_valid_json(stat_read_json_file($jsonPath)), 'atomic final result is one complete writer value, not a last-max assertion');
    concurrency_check((glob($jsonPath . '.*.tmp.log') ?: array()) === array(), 'successful atomic writers leave no temporary files');
    $failureTarget = DATA_DIR . '/rename-target-directory';
    mkdir($failureTarget, 0700);
    concurrency_check(!stat_write_json_file($failureTarget, array('test' => true)), 'failed atomic rename reports failure');
    concurrency_check((glob($failureTarget . '.*.tmp.log') ?: array()) === array(), 'failed atomic rename cleans only its own temporary');
    $fh = fopen(DATA_DIR . '/inplace-helper.log', 'c+b');
    flock($fh, LOCK_EX);
    concurrency_check(stat_write_json_fh($fh, concurrency_json_payload(2, 1)), 'full in-place helper write');
    concurrency_check(stat_write_json_fh($fh, array('short' => true)), 'in-place helper rewinds and truncates old bytes');
    concurrency_check(stat_read_json_fh($fh) === array('short' => true), 'in-place helper leaves exactly the replacement object');
    flock($fh, LOCK_UN);
    fclose($fh);

    // A copied optional helper proves the delegation API without bootstrapping any endpoint.
    file_put_contents($fixtureRoot . '/heartbeat_runtime_lib.php', '<?php function hbr_new_interval(): ?int { return $GLOBALS["fixture_new_interval"] ?? null; }');
    foreach (array(0, 172800, null) as $value) {
        $probe = concurrency_spawn('runtime-probe', array('interval' => $value));
        $result = concurrency_join($probe);
        concurrency_check($result === array('loaded' => true, 'interval' => $value ?? 30, 'endpoint_loaded' => false), 'optional runtime helper loaded, exact/new-default interval, no endpoint side effects');
    }
    echo 'PASS ' . $tests . ' assertions; six mixed appenders (300 rows), six atomic JSON writers (240 replacements), '
        . $samples . ' live access scans, ' . $reads . " atomic reads; isolated fixture removed at exit.\n";
} catch (Throwable $error) {
    fwrite(STDERR, $error->getMessage() . "\n" . $error->getTraceAsString() . "\n");
    exit(1);
}
