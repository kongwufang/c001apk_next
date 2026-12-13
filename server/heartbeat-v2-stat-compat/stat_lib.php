<?php
/* ★ 防直读（2026-10-24）：本文件只应该被 require ✓
 *   直接访问它 ⇒ 当 404 ✗（否则 conf.php 里的 STATS_KEY 会公网裸奔 ✗）
 *   实现零服务器配置：require 时 SCRIPT_FILENAME 是「发起请求的脚本」，不等于本文件 ✓
 */
if (isset($_SERVER['SCRIPT_FILENAME']) && realpath($_SERVER['SCRIPT_FILENAME']) === __FILE__) {
    http_response_code(404);
    header('Content-Type: text/plain; charset=utf-8');
    echo 'Not Found';
    exit;
}

/**
 * c001apk_next 统计库（2026-10-07 起口径全部改成「按匿名随机 ID 计」）。
 *
 * 引用方：update/index.php（每次请求上报一次）、stats.php（统计页 / 徽章 / 曲线图）、
 *         bot/webhook.php（云湖机器人查询）。三处共用本文件，保证口径一致。
 *
 * 为什么不再按请求数统计：请求数 ≈ App 启动次数，同一台机器反复启动会把数字刷得很大，
 * 看不出到底有多少人在用。现在只认「匿名随机 ID」（客户端自造、与账号/设备号无关，
 * 一次安装一个、重装会变新），一台设备算一个。
 *
 * 数据文件（都在 DATA_DIR 下，后缀一律用 vhost 拦掉的 .log / .txt，不能用 .json：
 * .json 是能被公网直接下载的）：
 *   ids/<xx>.log      ID 表，按 ID 前两位 16 进制分成 256 片，每片一个 JSON 对象。
 *                     分片是为了每次请求只读写一个小文件，而不是整张表。
 *                     {"<id>":{"f":首次ts,"l":最后ts,"m":机型,"s":系统,"v":版本,"src":来源}}
 *   ipquota.log       每 IP 当天已上报的新 ID 数：{"<ip指纹>":{"d":"YYYYMMDD","n":1}}
 *                     只保留当天的键，跨天自然归零。
 *   history.log       每日装机量快照（曲线图数据源）：{"YYYYMMDD":{"i":装机量,"n":新增,"a":活跃"}}
 *   stats_page_cache.log  统计页结果缓存（30 分钟）
 *
 * 三条业务规则（用户 2026-10-07 定）：
 *   1. 每个 IP 每天最多能「新上报」1 个 ID；超出部分照常返回升级信息、不报错，
 *      只是不把这个 ID 计入统计。等过了这天的 0 点再请求就能加上。
 *   2. 只有「以前没统计过」的 ID 才占当天的额度：同一 IP 下有 5 台老设备 + 1 台新设备，
 *      那 5 个老 ID 照常刷新活跃时间，新 ID 也照样能上报成功。
 *   3. ID 最多保留 60 天：超过 60 天没有任何请求就从装机量里扣掉并删除，当作卸载。
 */

require_once __DIR__ . '/conf.php';
// Optional, side-effect-free runtime helpers; never bootstrap the heartbeat endpoint here.
if (is_file(__DIR__ . '/heartbeat_runtime_lib.php')) {
    require_once __DIR__ . '/heartbeat_runtime_lib.php';
}

/** 保留天数：超过这么多天没请求的 ID 视为已卸载，扣出装机量并删除 */
define('STAT_RETENTION_DAYS', 60);
/** 每个 IP 每天最多新上报几个 ID（老 ID 刷新活跃不占额度） */
define('STAT_DAILY_NEW_PER_IP', 1);
/** 历史快照保留天数（曲线图最多看这么久） */
define('STAT_HISTORY_DAYS', 180);
/** ID 表目录与分片数 */
define('STAT_ID_DIR', DATA_DIR . '/ids');
define('STAT_SHARDS', 256);

/** 确保 data/ 与 data/ids/ 存在（写失败就当统计不可用，绝不影响接口返回） */
function stat_ensure_dirs()
{
    foreach (array(DATA_DIR, STAT_ID_DIR) as $dir) {
        if (!is_dir($dir) && !@mkdir($dir, 0755, true) && !is_dir($dir)) {
            return false;
        }
    }
    return true;
}

/** ID 落在哪一片（ID 已校验为 32 位 hex，取前两位） */
function stat_shard_file($uid)
{
    return STAT_ID_DIR . '/' . substr($uid, 0, 2) . '.log';
}

/** 读一个句柄里的 JSON 对象；坏文件/空文件都当作空表 */
function stat_read_json_fh($fh)
{
    if (fseek($fh, 0) !== 0) {
        return array();
    }
    $raw = stream_get_contents($fh);
    if ($raw === false || trim($raw) === '') {
        return array();
    }
    $data = json_decode($raw, true);
    return is_array($data) ? $data : array();
}

/** Write every byte; a short/zero write must never be reported as success. */
function stat_write_all($fh, $text)
{
    $length = strlen($text);
    $offset = 0;
    while ($offset < $length) {
        $written = fwrite($fh, substr($text, $offset));
        if ($written === false || $written === 0) {
            return false;
        }
        $offset += $written;
    }
    return true;
}

/** 原地覆盖写回（调用方需持锁；保留 quota/ID 锁定的原 inode） */
function stat_write_json_fh($fh, $data)
{
    $json = json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    if ($json === false || fseek($fh, 0) !== 0 || ftruncate($fh, 0) === false) {
        return false;
    }
    return stat_write_all($fh, $json) && fflush($fh);
}

/** 整文件读 JSON 对象；也与 quota/ID 的原地 LOCK_EX 写入互斥。 */
function stat_read_json_file($file)
{
    $fh = @fopen($file, 'rb');
    if ($fh === false) {
        return array();
    }
    try {
        if (!flock($fh, LOCK_SH)) {
            return array();
        }
        return stat_read_json_fh($fh);
    } finally {
        flock($fh, LOCK_UN);
        fclose($fh);
    }
}

/** Atomic replacement only: do not use this for a quota/ID read-modify-write under an inode lock. */
function stat_write_json_file($file, $data)
{
    $json = json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    if ($json === false) {
        return false;
    }
    try {
        // Every writer owns a unique same-directory temporary; .log stays blocked by the vhost.
        $tmp = $file . '.' . bin2hex(random_bytes(12)) . '.tmp.log';
    } catch (Exception $error) {
        return false;
    }
    $fh = @fopen($tmp, 'xb');
    if ($fh === false) {
        return false;
    }
    $renamed = false;
    try {
        if (!stat_write_all($fh, $json) || !fflush($fh)) {
            return false;
        }
        fclose($fh);
        $fh = null;
        $renamed = @rename($tmp, $file);
        return $renamed;
    } finally {
        if (is_resource($fh)) {
            fclose($fh);
        }
        if (!$renamed) {
            @unlink($tmp); // Only this writer's exclusive-create path can be removed.
        }
    }
}

/**
 * IP 指纹：对外只需要「同一个 IP 认出同一台来源」，不需要留明文 IP，
 * 所以存 sha256(密钥|ip) 前 24 位。换 STATS_KEY 等于把所有额度重置一次。
 */
function stat_ip_key($ip)
{
    return substr(hash('sha256', STATS_KEY . '|ip|' . trim((string) $ip)), 0, 24);
}

/**
 * 消耗一次「当天新 ID 额度」。允许返回 true，已用完返回 false。
 * 只有新 ID 会调到这里；老 ID 刷新活跃不占额度。
 * 打不开文件时返回 true（宁可多算一个用户，也别把真实用户挡在统计外）。
 */
function stat_quota_consume($ipKey, $now)
{
    $day = date('Ymd', $now);
    $file = DATA_DIR . '/ipquota.log';
    $fh = @fopen($file, 'c+');
    if ($fh === false) {
        return true;
    }
    if (!flock($fh, LOCK_EX)) {
        fclose($fh);
        return true;
    }
    $rows = stat_read_json_fh($fh);
    foreach ($rows as $key => $row) {                 // 只留今天的，跨天自动归零
        if (!is_array($row) || !isset($row['d']) || (string) $row['d'] !== $day) {
            unset($rows[$key]);
        }
    }
    $used = isset($rows[$ipKey]['n']) ? (int) $rows[$ipKey]['n'] : 0;
    $allow = $used < STAT_DAILY_NEW_PER_IP;
    if ($allow) {
        $rows[$ipKey] = array('d' => $day, 'n' => $used + 1);
    }
    stat_write_json_fh($fh, $rows);
    flock($fh, LOCK_UN);
    fclose($fh);
    return $allow;
}

/**
 * 清掉超过保留期没请求的 ID（视为卸载）。$removed 累加本次删掉的条数。
 * 载荷是引用，读出来的表先清理再写回，免得过期 ID 一直躺在表里充数。
 */
function stat_gc_rows(&$rows, $now, &$removed = null)
{
    $deadline = $now - STAT_RETENTION_DAYS * 86400;
    foreach ($rows as $uid => $row) {
        $last = is_array($row) && isset($row['l']) ? (int) $row['l'] : 0;
        if ($last <= 0 || $last < $deadline) {
            unset($rows[$uid]);
            if ($removed !== null) {
                $removed++;
            }
        }
    }
}

/**
 * 上报一次请求。返回状态字符串（只用于写日志排查，接口返回不受影响）：
 *   known   老 ID：刷新最后活跃时间与设备属性
 *   added   新 ID 且额度允许：计入统计
 *   blocked 新 ID 但该 IP 今天额度已用完：不统计（接口照常返回升级信息）
 *   skip    参数不合法（ID 不是 32 位 hex）
 */
function stat_touch($uid, $ipKey, $attr)
{
    $uid = strtolower(trim((string) $uid));
    if (!preg_match('/^[a-f0-9]{32}$/', $uid)) {
        return 'skip';
    }
    if (!stat_ensure_dirs()) {
        return 'io';
    }
    $now         = time();
    $file        = stat_shard_file($uid);
    $createdFile = !is_file($file);                   // 被额度挡掉时要把这个新建的空分片删掉
    $fh          = @fopen($file, 'c+');
    if ($fh === false) {
        return 'io';
    }
    if (!flock($fh, LOCK_EX)) {
        fclose($fh);
        return 'io';
    }

    $rows = stat_read_json_fh($fh);
    $dead = 0;
    stat_gc_rows($rows, $now, $dead);                 // 顺手清掉本片过期 ID

    if (isset($rows[$uid])) {
        $status = 'known';
    } else {
        // 新 ID 才占额度：老设备（已知 ID）再多也不会挡着这台新设备
        $status = stat_quota_consume($ipKey, $now) ? 'added' : 'blocked';
        if ($status === 'added') {
            $rows[$uid] = array('f' => $now, 'l' => $now);
        }
    }

    if ($status === 'blocked') {
        // 被额度挡掉的没变化，不必回写；顺手把为探测而新建出来的空分片删掉
        if ($dead > 0) {
            stat_write_json_fh($fh, $rows);            // 清理结果还是要落盘
        } else {
            $size = filesize($file);
            flock($fh, LOCK_UN);
            fclose($fh);
            if ($createdFile && $size === 0) {
                @unlink($file);
            }
            return $status;
        }
    } else {
        $row = isset($rows[$uid]) ? $rows[$uid] : array('f' => $now, 'l' => $now);
        $row['l']   = $now;
        $row['m']   = $attr['model'];
        $row['s']   = $attr['system'];
        $row['v']   = $attr['version'];
        $row['src'] = $attr['source'];
        // ★ 2026-10-19：记下 SSAID（清数据/重装也不变 ✓）供 stat_scan 去重
        //   只存**合法**值：16 位 hex 且不是全零（有些 ROM 返回 0000000000000000 ✗）
        $ss = isset($attr['ss']) ? strtolower(trim((string) $attr['ss'])) : '';
        if (preg_match('/^[a-f0-9]{16}$/', $ss) && trim($ss, '0') !== '') {
            $row['ss'] = $ss;
        }
        $rows[$uid] = $row;
        stat_write_json_fh($fh, $rows);
    }

    flock($fh, LOCK_UN);
    fclose($fh);
    return $status;
}

/** 读历史快照：Ymd => array('i'=>装机量,'n'=>新增,'a'=>活跃) */
function stat_history_read()
{
    return stat_read_json_file(DATA_DIR . '/history.log');
}

/**
 * 扫全量 ID 表出统计。只在统计页/机器人的缓存过期时跑（30 分钟一次），
 * 顺便把过期 ID 清掉、把当天快照写进 history.log。
 */
/**
 * 从 access 日志算「心跳侧」的新指标（2026-10-25 ✓）
 *
 * ## 为什么单独一个函数
 * 原来的 `stat_scan()` 读的是 `ids/<xx>.log`（ID 表，靠 `stat_touch` 写）
 * 而心跳接口**不写** ID 表 ✗（避免影响那套额度/去重逻辑 ✓）
 * ⇒ 心跳的原始数据只在 `data/access-YYYYMMDD.log` 里 ✓
 * ⇒ 那就从这里读 ✓
 *
 * ## 算出来的东西（用户 2026-10-25 定）
 * 1. **欢迎活跃总时长**
 *    = 心跳被请求到的次数 × 服务器要求的间隔时长
 *    （用户原话：「算法是心跳接口被请求到的次数*服务器要求的间隔时长」✓）
 *    优先使用日志当时记录的 iv；缺失时按协议使用各自配置兜底。
 *    当前展示间隔只读新心跳的私有配置，不改写旧日志的计算口径。
 *
 * 2. **接受更新的用户数量**
 *    = 同时出现过 `src=update` 和 `src=beat` 的用户数 ✓
 *    用户原话：「即同时有update上报和心跳上报的用户数量」✓
 *    用户身份用 `COALESCE(ssaid, uid)` ✓（和 stat_scan 同一口径 ✓）
 *
 * 3. **分支统计**
 *    = 不同的 `sig`（签名）算不同分支 ✓
 *    用户原话：「即发现一个不同的签名就算一个不同的分支」✓
 *    `sig` 为空的老客户端归到 `(未上报)` 一组 ✓ 不算分支 ✗
 *
 * ## 口径细节
 * - 只统计 `src` 存在的行 ✓；老数据没有 `src` ⇒ 当 `update` ✓（那时只有升级接口）
 * - `ssaid` 为空的旧数据回落用 `uid` ✓（和 stat_scan 的 COALESCE 一致 ✓）
 * - 读**全部** access 日志 ✓（活跃总时长是累计值 ✓）
 *   ⇒ 第一次算会慢一点 ✓ 之后走 30 分钟缓存 ✓
 */
/** Read only the new private interval, without loading endpoint/config validation side effects. */
function stat_new_heartbeat_interval(): int
{
    if (function_exists('hbr_new_interval')) {
        $value = hbr_new_interval();
    } else {
        // Isolated copies/older installations may not have the optional runtime library yet.
        $config = stat_read_json_file(rtrim((string) DATA_DIR, '/\\') . '/heartbeat_v2/config.log');
        $value = $config['interval'] ?? null;
    }
    return is_int($value) && $value >= 0 ? $value : 30;
}

/** V2 has no legacy 30s/day policy window. The two-argument legacy API remains unchanged. */
function stat_heartbeat_seconds(array $row, int $fallback, ?int $newFallback = null): int
{
    $value = $row['iv'] ?? null;
    $isV2 = ($row['hb_protocol'] ?? null) === 2;
    if ($isV2 && is_int($value) && $value >= 0) {
        return $value;
    }
    $iv = (int) ($value ?? 0);
    if ($iv >= 30 && $iv <= 86400) {
        return $iv;
    }
    return $isV2 && $newFallback !== null ? $newFallback : $fallback;
}

/**
 * Yield complete lines from a single append-only access file's committed prefix.
 * LOCK_SH waits for an in-flight LOCK_EX append, then freezes only its byte length.
 * The already-committed prefix never changes, so chunk reads and all parsing happen
 * outside the lock: a full history scan must not hold up legacy heartbeat writers.
 * Each file is a separate snapshot, not a global point-in-time view; caches converge
 * on the next scan. Appends past the captured size and unterminated tails wait too.
 */
function stat_access_lines($file): iterable
{
    $fh = @fopen($file, 'rb');
    if ($fh === false) {
        return;
    }
    try {
        if (!flock($fh, LOCK_SH)) {
            return;
        }
        $info = fstat($fh);
        flock($fh, LOCK_UN);
        if ($info === false || !isset($info['size'])) {
            return;
        }
        $remaining = $info['size'];
        $pending = '';
        while ($remaining > 0) {
            $chunk = fread($fh, min(65536, $remaining));
            if ($chunk === false || $chunk === '') {
                break;
            }
            $remaining -= strlen($chunk);
            $pending .= $chunk;
            $start = 0;
            while (($end = strpos($pending, "\n", $start)) !== false) {
                yield substr($pending, $start, $end - $start + 1);
                $start = $end + 1;
            }
            $pending = substr($pending, $start);
        }
        // A valid-looking JSON tail without its terminating newline is not committed.
    } finally {
        fclose($fh);
    }
}

function stat_access_scan($now = null)
{
    $now = $now ?? time();
    // Legacy missing/invalid iv rows must keep their old beat.json fallback forever.
    $legacyInterval = 60;
    $legacyConfig = stat_read_json_file(__DIR__ . '/heartbeat/beat.json');
    if (isset($legacyConfig['interval'])) {
        $n = (int) $legacyConfig['interval'];
        if ($n >= 30 && $n <= 86400) {
            $legacyInterval = $n;
        }
    }
    // Current display and only missing v2 iv use the isolated new configuration.
    $interval = stat_new_heartbeat_interval();

    // ★ 官方签名白名单（2026-10-25 加 ✓）
    //   用户原话：「我自己发行的 app 签名上报的就是 9e7692d0d3f9…为什么会被归为下游分支那一栏？」
    //   => 之前「不同签名各算一支」✗ 把自己的正式包也算成"分支"了 ✗
    //   => 现在：白名单里的算**主线** ✓ 不计入下游分支数 ✓
    //   配置来源：data/official_sigs.txt（一行一个前缀 ✓ 改它即可 ✓ 不用改代码 ✓）
    //   匹配用**前缀**（前 12 位就够区分 ✓ 也方便手填 ✓）
    // 格式：`<前缀> <类型>`，类型 main = 官方正版 / test = 官方测试
    // 不在表里的算「下游」✓
    $officialMap = array();
    $osf = DATA_DIR . '/official_sigs.txt';
    if (is_file($osf)) {
        foreach (@file($osf) ?: array() as $line) {
            $line = trim($line);
            if ($line === '' || $line[0] === '#') {
                continue;
            }
            $parts = preg_split('/\s+/', strtolower($line));
            $pfx = $parts[0] ?? '';
            $kind = $parts[1] ?? 'main';
            if ($pfx !== '' && in_array($kind, array('main', 'test'), true)) {
                $officialMap[$pfx] = $kind;
            }
        }
    }
    // 兜底：只放**用户确认过**的两个 ✗ 别把见到的都填进来 ✗
    if (!$officialMap) {
        $officialMap = array('9e7692d0d3f9' => 'main', '19cba2019ddc' => 'test');
    }

    $beats      = 0;              // 心跳总次数
    // ★ 真实活跃时长（秒）：Σ 每次心跳当时的间隔 ✓ 2026-10-25
    //   有 iv 字段就累加真值 ✓ 老行（没 iv）回落当前配置 ✓
    // 2026-10-25 用户要求：活跃总时长只算**最近 24 小时**
    //   （原来的口径是"全部历史累计" ✗ 用户要换成 24 小时窗口 ✓）
    $playSecondsReal = 0;
    $playWindowStart = $now - 86400;
    // ★ 2026-10-25 用户要求：统计页加折线图 —— 过去 24 小时每小时的活跃设备数
    //   桶键 = 整点时间戳（按服务器时区对齐 ✓）
    //   值   = array('dev' => 设备集合, 'beat' => 心跳次数)
    //   只收最近 24 小时 ✓ 更老的 access 日志照样扫，但只填这个窗口 ✓
    $beatHourly = array();
    // ★ 2026-10-26：只收**已走完的小时** ✓
    //   窗口 = [上一个完整小时 - 23h, 上一个完整小时] 共 24 格
    //   当前小时不计 ✗（还没走完 ⇒ 计数偏小 ⇒ 曲线尾部会突然掉下去 ✗）
    $_nowH = $now;
    $hourStart  = $_nowH - ($_nowH % 3600) - 3600 - 23 * 3600;
    $beatUsers  = array();        // user key => true
    $updateUsers = array();       // user key => true
    // ★ 2026-10-25：活跃也从这里算一份 ✓
    //   用户原话：「把活跃这些指标让心跳也可以算，避免用户关更新导致没记到活跃」
    //   `stat_touch()` 现在心跳也会调 ✓ 理论上 ids 表已经覆盖了 ✓
    //   但那条链依赖 stat_touch 成功（额度/IO/eligible ✗）⇒ 这里再从 access 日志
    //   独立算一份 ✓ 最后取两者**较大值** ✓ 双保险 ✓
    $userLast   = array();        // user key => 最后出现的 ts（不分 src ✓）
    $branches   = array();        // sig => array('users'=>array,'beats'=>int,'last'=>int,'ver'=>string)
    $noSig      = array('users' => array(), 'beats' => 0, 'last' => 0, 'ver' => '');
    // ★ 2026-11-02 用户口径：从 10005 起客户端才会上报签名 ✓
    //   ⇒ 需要知道**每台设备的版本号**才能区分「老版本不上报」和「新版本却不上报」✗
    $devCode    = array();   // ssaid => 它出现过的最高 app_code ✓
    // ★ 2026-11-02 A：顺手记「每台设备第一次出现在哪天」✓
    //   ⚠️ 必须在**同一次扫描**里记 ✗ 不要事后再 glob 一遍（那样设备集合会不一致 ✗）
    $__firstDay = array();   // ssaid => 'YYYY-MM-DD'

    $deviceDays = array();
    $logDays = array();
    $lastMeta = array();
    $versionMeta = array();
    $versionCutoff = $_nowH - STAT_RETENTION_DAYS * 86400;
    $logRanges = array();
    $deviceBeats = array();
    $files = glob(DATA_DIR . '/access-*.log');
    if ($files === false) {
        $files = array();
    }
    foreach ($files as $f) {
        $logDay = substr(basename($f), 7, 8);
        if (preg_match('/^[0-9]{8}$/', $logDay)) { $logDays[$logDay] = 0; }
        foreach (stat_access_lines($f) as $line) {
            $line = trim($line);
            if ($line === '') {
                continue;
            }
            $r = json_decode($line, true);
            if (!is_array($r)) {
                continue;
            }
            $ts = (int) ($r['ts'] ?? 0);
            if ($ts <= 0 || $ts > $_nowH) { continue; }
            $dayKey = date('Ymd', $ts);
            $logDays[$dayKey] = ($logDays[$dayKey] ?? 0) + 1;
            if (!isset($logRanges[$dayKey])) { $logRanges[$dayKey] = array($ts, $ts); }
            $logRanges[$dayKey][0] = min($logRanges[$dayKey][0], $ts);
            $logRanges[$dayKey][1] = max($logRanges[$dayKey][1], $ts);
            $ss = strtolower(trim((string) ($r['ssaid'] ?? '')));
            if (!preg_match('/^[a-f0-9]{16}$/', $ss) || trim($ss, '0') === '') { continue; }
            $key = $ss;
            $src = isset($r['src']) ? (string) $r['src'] : 'update';
            $deviceDays[$ss][$dayKey] = max($deviceDays[$ss][$dayKey] ?? 0, $ts);
            $ver = is_string($r['app_ver'] ?? null) ? trim($r['app_ver']) : '';
            if ($ts >= ($lastMeta[$ss]['ts'] ?? 0)) {
                $lastMeta[$ss] = array('ts' => $ts, 'version' => $ver);
            }
            if ($src === 'beat') {
                if (!isset($deviceBeats[$ss])) { $deviceBeats[$ss] = array('play' => 0, 'hourly' => array(), 'beats' => 0); }
                $deviceBeats[$ss]['beats']++;
                $iv = (int) ($r['iv'] ?? 0);
                if ($ts >= $playWindowStart) { $deviceBeats[$ss]['play'] += stat_heartbeat_seconds($r, $legacyInterval, $interval); }
                if ($ts >= $hourStart && $ts < $_nowH - ($_nowH % 3600)) {
                    $hs = $ts - ($ts % 3600);
                    $deviceBeats[$ss]['hourly'][$hs] = ($deviceBeats[$ss]['hourly'][$hs] ?? 0) + 1;
                }
            }
            // ⚠️ $sig 必须**先算** ✗ —— 下面按签名累计要用（之前放在后面 ✗ 用到的是上一轮的值 ✗）
            $sig = strtolower(trim((string) ($r['sig'] ?? '')));
            if (!preg_match('/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/', $sig)) { $sig = ''; }
            // ★ 2026-11-02：顺手记这台设备出现过的最高版本号 ✓（取 max ✓ 升级后按新版本算 ✓）
            $__code = (int) ($r['app_code'] ?? 0);
            if ($__code > 0 && $__code > (int) ($devCode[$key] ?? 0)) {
                $devCode[$key] = $__code;
            }
            // ★ 2026-11-02 A：记首见日（取最早 ✓ 格式 YYYY-MM-DD ✓）
            //   ⚠️ 必须**只按 ssaid** 记 ✗（$key 会退化成 uid ⇒ 同一人算两次 ✗
            //      之前就是这么多算了 515 台 ✗）
            if ($ss !== '') {
                $__day = date('Y-m-d', $ts);
                if ($__day !== '' && strlen($__day) === 10) {
                    if (!isset($__firstDay[$ss]) || $__day < $__firstDay[$ss]) {
                        $__firstDay[$ss] = $__day;
                    }
                }
            }
            // 活跃口径：这个用户最后一次出现（不管 update 还是 beat ✓）
            // ⚠️ 只收**带 ssaid** 的行 ✗
            //   老数据（ssaid 之前）没这个字段 ⇒ key 退化成 uid ✗
            //   同一个人重装几次就有几个 uid ⇒ 活跃人数会超过装机量 ✗
            //   （2026-10-25 实测：不限制的话「30天活跃 1542 > 装机量 1201」✗）
            //   老用户由 ids 表那套兜底 ✓ 两边取 max ✓ 不会漏 ✓
            if ($ss !== '' && $ts > ($userLast[$key] ?? 0)) {
                $userLast[$key] = $ts;
            }

            // ★ 2026-10-26 按签名记录「每个用户最后出现时间」

            //   和全局的 $userLast 完全同一套口径 ✓ 后面统一算 24h/7d/30d ✓

            //   ⚠️ 必须**不分 src** ✗ —— 下游可能只调 update 不调心跳 ✗

            if ($sig !== '' && $key !== '') {

                if (!isset($branches[$sig])) {

                    $branches[$sig] = array(

                        'users' => array(), 'beats' => 0, 'last' => 0, 'ver' => '',

                        'ulast' => array(), 'play' => 0, 'hourly' => array(),

                    );

                }

                $branches[$sig]['users'][$key] = true;

                if ($ts > ($branches[$sig]['ulast'][$key] ?? 0)) {

                    $branches[$sig]['ulast'][$key] = $ts;

                }

            }
            // Use the latest non-empty version reported within the same observation window.
            // A newer request with no version must not erase an older, known version.
            if ($ts >= $versionCutoff && $ver !== '' && $ver !== '-') {
                $prev = $versionMeta[$key] ?? null;
                if ($prev === null || $ts > $prev[0]
                    || ($ts === $prev[0] && ($__code > $prev[1]
                        || ($__code === $prev[1] && strcmp($ver, $prev[2]) > 0)))) {
                    $versionMeta[$key] = array($ts, $__code, $ver);
                }
            }

            if ($src === 'beat') {
                $beats++;
                $beatUsers[$key] = true;
                // 当时的间隔 ✓ 没有就用当前配置（老数据 ✓）
                // 只累加**最近 24 小时**的心跳 ✓（2026-10-25 改口径）
                // 折线图：按整点分桶 ✓（只收最近 24 小时 ✓）
                if ($ts >= $hourStart && $ts < $_nowH - ($_nowH % 3600)) {
                    $hs = $ts - ($ts % 3600);
                    if (!isset($beatHourly[$hs])) {
                        $beatHourly[$hs] = array('dev' => array(), 'beat' => 0);
                    }
                    $beatHourly[$hs]['beat']++;
                    if ($key !== '') {
                        $beatHourly[$hs]['dev'][$key] = true;
                    }
                }
                if ($ts >= $playWindowStart) {
                    $iv = (int) ($r['iv'] ?? 0);
                    $playSecondsReal += stat_heartbeat_seconds($r, $legacyInterval, $interval);
                }
            } else {
                $updateUsers[$key] = true;
            }

            if (preg_match('/^[a-f0-9]{40}$|^[a-f0-9]{64}$/', $sig)) {
                if (!isset($branches[$sig])) {
                    $branches[$sig] = array(
            'users' => array(), 'beats' => 0, 'last' => 0, 'ver' => '',
            // ★ 2026-10-26 用户要求：切 tab 时卡片/折线图也跟着变
            //   ⇒ 每个签名单独累计 活跃集合 / 活跃时长 / 每小时桶
            'ulast' => array(), 'play' => 0, 'hourly' => array(),
        );
                }
                $branches[$sig]['users'][$key] = true;
                if ($ts > $branches[$sig]['last']) {
                    $branches[$sig]['last'] = $ts;
                    $branches[$sig]['ver'] = $ver;
                }
                if ($src === 'beat') {
                    $branches[$sig]['beats']++;
                    // 按签名的活跃时长 + 每小时桶（只有 beat 才有 ✓）
                    if ($ts >= $playWindowStart) {
                        $__iv = (int) ($r['iv'] ?? 0);
                        $branches[$sig]['play'] += stat_heartbeat_seconds($r, $legacyInterval, $interval);
                    }
                    if ($ts >= $hourStart && $ts < $_nowH - ($_nowH % 3600)) {
                        $__hs = $ts - ($ts % 3600);
                        if (!isset($branches[$sig]['hourly'][$__hs])) {
                            $branches[$sig]['hourly'][$__hs] = array('dev' => array(), 'beat' => 0);
                        }
                        $branches[$sig]['hourly'][$__hs]['beat']++;
                        if ($key !== '') {
                            $branches[$sig]['hourly'][$__hs]['dev'][$key] = true;
                        }
                    }
                }
            } else {
                // ⚠️ 只算**带 ssaid** 的 ✗（2026-10-25 修）
                //   之前用 key（= ssaid 或 uid）去重 ✗
                //   老数据没 ssaid ⇒ key 退化成 uid ⇒ 同一人重装几次算几个 ✗
                //   实测「无签名 1541 > 装机量 1201」这种荒谬数字 ✗
                //   ⇒ 只统计有 ssaid 的 ⇒ 和装机量可比 ✓
                if ($ss !== '') {
                    $noSig['users'][$key] = true;
                    if ($ts > $noSig['last']) {
                        $noSig['last'] = $ts;
                        $noSig['ver'] = $ver;
                    }
                }
                if ($src === 'beat') {
                    $noSig['beats']++;
                }
            }
        }
    }

    // 接受更新：两个集合的交集 ✓
    $both = array();
    if ($beatUsers && $updateUsers) {
        foreach ($beatUsers as $k => $_) {
            if (isset($updateUsers[$k])) {
                $both[$k] = true;
            }
        }
    }

    $__nowTs = $now;
    $__w7ForBranch  = strtotime(date('Y-m-d', $now)) - 6 * 86400;
    $__w30ForBranch = strtotime(date('Y-m-d', $now)) - 29 * 86400;

    // 分支整理成列表（按用户数倒序 ✓ 好看出谁是主分支）
    $list = array();
    // ★★ 2026-11-02 修：无签名桶里要**剔掉也上报过签名**的设备 ✗
    //   原因：access 日志里同一台设备可能既有带 sig 的记录、也有不带的 ✗
    //         （不同端点带的头不一样 ✓ 比如 verify 带 ✓ beat 不带 ✗）
    //         ⇒ 两边都算 ⇒ 数字虚高 ✗
    //   实测：1470 台里 **543 台**其实报过签名 ✓ 真实值应该是 927 ✓
    if (!empty($noSig['users'])) {
        foreach ($branches as $__sigX => $__bX) {
            if (empty($__bX['users'])) {
                continue;
            }
            foreach (array_keys($__bX['users']) as $__uX) {
                unset($noSig['users'][$__uX]);
            }
        }
    }

    // ★★ 2026-11-02 最终口径（用户定）★★
    //   · code **>= 1000** 且 **2026-10-25 之后** 从没报过签名  ⇒ 「未上报签名」支线 ✓
    //   · 其余（报过签名的 / 版本太低的 / 10-25 之后就没活跃的）⇒ **全部归主线** ✓
    //   背景：签名是 10-25 那天服务端才开始记录的 ✗ 更早的老记录没有 sig 不能算没上报 ✗
    //   实证：10006 都有 140 台报过签名 ✓ ⇒ 不能按版本号一刀切 ✗
    //   改包（进了其它签名分支）的设备保持原样 ✗ 不重复进主线 ✓
    $__CUT     = strtotime('2026-10-25 00:00:00');
    $__nosig   = array();
    $__hasSig  = array();
    foreach ($branches as $__sgX => $__bbX) {
        if (empty($__bbX['users'])) { continue; }
        foreach (array_keys($__bbX['users']) as $__uX) { $__hasSig[$__uX] = true; }
    }
    foreach (array_keys($noSig['users']) as $__uX) {
        if (isset($__hasSig[$__uX])) { continue; }
        if ((int) ($userLast[$__uX] ?? 0) < $__CUT) { continue; }
        if ((int) ($devCode[$__uX] ?? 0) < 1000) { continue; }
        $__nosig[$__uX] = true;
    }
    $noSig['users'] = $__nosig;

    $__offSigs = array_keys($officialMap);
    $__mainSig = '';
    if ($__offSigs) {
        $__pfx = (string) $__offSigs[0];
        foreach (array_keys($branches) as $__bsX) {
            if (strpos((string) $__bsX, $__pfx) === 0) { $__mainSig = (string) $__bsX; break; }
        }
    }
    if ($__mainSig !== '') {
        foreach (array_keys($userLast) as $__uX) {
            if (isset($__nosig[$__uX])) { continue; }
            $__other = false;
            foreach ($branches as $__sgY => $__bbY) {
                if ($__sgY === $__mainSig) { continue; }
                if (isset($__bbY['users'][$__uX])) { $__other = true; break; }
            }
            if ($__other) { continue; }
            $branches[$__mainSig]['users'][$__uX] = true;
        }
    }
    // ★★ 2026-11-02 A：**分支互斥** ★★
    //   原来一台设备换过签名 ⇒ 官方分支和改包分支**各算一次** ✗
    //   实测分支加总 2,017 > 去重设备 1,919（多算 98 台 ✗）
    //   现在按优先级给每台设备**唯一归属** ✓：
    //     ① 带过官方签名        ⇒ 主线
    //     ② 带过别的签名        ⇒ 既有顺序中的首个改包分支
    //     ③ 都没带 + 10-25 后活跃 + code>=1000 ⇒ 未上报签名
    //     ④ 其余                ⇒ 主线
    $__CUT2  = strtotime('2026-10-25 00:00:00');
    $__devSigs = array();          // ssaid => [sig => 记录数]
    foreach ($branches as $__sg => $__bb) {
        if (empty($__bb['users'])) {
            continue;
        }
        foreach (array_keys($__bb['users']) as $__u) {
            $__devSigs[$__u][$__sg] = ($__devSigs[$__u][$__sg] ?? 0) + 1;
        }
    }
    // 官方前缀集合
    $__offPfx = array();
    foreach (array_keys($officialMap) as $__p) {
        $__offPfx[] = (string) $__p;
    }
    $__assign = array();           // ssaid => sig key / 'nosig'
    foreach (array_keys($userLast) as $__u) {
        $__mysigs = $__devSigs[$__u] ?? array();
        $__off = '';
        $__oth = '';
        foreach ($__mysigs as $__sg2 => $__n2) {
            $__isOff = false;
            foreach ($__offPfx as $__p2) {
                if (strpos((string) $__sg2, $__p2) === 0) {
                    $__isOff = true;
                    break;
                }
            }
            if ($__isOff) {
                $__off = (string) $__sg2;
                break;                                   // 官方优先 ✓
            }
            if ($__oth === '') {
                $__oth = (string) $__sg2;
            }
        }
        if ($__off !== '') {
            $__assign[$__u] = $__off;                    // ①
        } elseif ($__oth !== '') {
            $__assign[$__u] = $__oth;                    // ②
        } elseif ((int) ($userLast[$__u] ?? 0) >= $__CUT2
                  && (int) ($devCode[$__u] ?? 0) >= 1000) {
            $__assign[$__u] = 'nosig';                   // ③
        } else {
            // ④ 其余归主线：先记成 off 待下面补
            $__assign[$__u] = '@main';
        }
    }
    // 找出主线那条的键（官方第一条）
    $__mainKey = '';
    if ($__offPfx) {
        foreach (array_keys($branches) as $__bs) {
            if (strpos((string) $__bs, $__offPfx[0]) === 0) {
                $__mainKey = (string) $__bs;
                break;
            }
        }
    }
    if ($__mainKey === '' && $__offPfx) {
        // 主线桶不存在（一条官方记录都没有）⇒ 建一个空的 ✓
        $__mainKey = $__offPfx[0];
        $branches[$__mainKey] = array(
            'users' => array(), 'beats' => 0, 'last' => 0, 'ver' => '',
            'ulast' => array(), 'play' => 0, 'hourly' => array(),
        );
    }
    // 清空再按唯一归属重填 ✓
    foreach ($branches as $__sg3 => $__bb3) {
        $branches[$__sg3]['users'] = array();
    }
    $__nosigSet = array();
    foreach ($__assign as $__u => $__tgt) {
        if ($__tgt === 'nosig') {
            $__nosigSet[$__u] = true;
        } elseif ($__tgt === '@main') {
            if ($__mainKey !== '') {
                $branches[$__mainKey]['users'][$__u] = true;
            }
        } else {
            $branches[$__tgt]['users'][$__u] = true;
        }
    }
    $noSig['users'] = $__nosigSet;
    // Rebuild every branch metric from the same exclusive device assignment.
    $noSig['users'] = array(); $noSig['ulast'] = array(); $noSig['play'] = 0; $noSig['beats'] = 0; $noSig['hourly'] = array();
    $noSig['last'] = 0; $noSig['ver'] = '';
    foreach ($branches as &$bucket) {
        $bucket['users'] = array(); $bucket['ulast'] = array();
        $bucket['beats'] = 0; $bucket['play'] = 0; $bucket['hourly'] = array(); $bucket['last'] = 0; $bucket['ver'] = '';
    }
    unset($bucket);
    $retained = array();
    $appVersions = array();
    foreach ($userLast as $device => $last) {
        if ($last < $versionCutoff) { continue; }
        $target = $__assign[$device] ?? '@main';
        if ($target === '@main') { $target = $__mainKey; }
        if ($target === 'nosig') { $bucket =& $noSig; }
        else { $bucket =& $branches[$target]; }
        $retained[$device] = $last;
        $version = $versionMeta[$device][2] ?? '未知版本';
        $appVersions[$version] = ($appVersions[$version] ?? 0) + 1;
        $bucket['app_vers'][$version] = ($bucket['app_vers'][$version] ?? 0) + 1;
        $bucket['users'][$device] = true;
        $bucket['ulast'][$device] = $last;
        if ($last >= $bucket['last']) { $bucket['last'] = $last; $bucket['ver'] = $lastMeta[$device]['version'] ?? ''; }
        $bucket['play'] += $deviceBeats[$device]['play'] ?? 0;
        $bucket['beats'] += $deviceBeats[$device]['beats'] ?? 0;
        foreach (($deviceBeats[$device]['hourly'] ?? array()) as $hour => $deviceHourBeats) {
            if (!isset($bucket['hourly'][$hour])) { $bucket['hourly'][$hour] = array('dev' => array(), 'beat' => 0); }
            $bucket['hourly'][$hour]['dev'][$device] = true;
            $bucket['hourly'][$hour]['beat'] += $deviceHourBeats;
        }
        unset($bucket);
    }
    $userLast = $retained;
    $__accessDevTotal = count($userLast);
    $timeline = stat_device_timeline($deviceDays, $logDays, $_nowH, $logRanges);

    foreach ($branches as $sig => $b) {
        $short = substr($sig, 0, 12);
        // 白名单前缀匹配 ⇒ main（官方正版）/ test（官方测试）/ downstream（下游）
        $kind = 'downstream';
        $rank = 2;
        foreach ($officialMap as $pfx => $k) {
            if ($pfx !== '' && strpos($sig, $pfx) === 0) {
                $kind = $k;
                $rank = ($k === 'main') ? 0 : 1;
                break;
            }
        }
        $list[] = array(
            'sig'      => $sig,
            'short'    => $short,
            'users'    => count($b['users']),
        // ★ 分桶后的指标（切 tab 用 ✓ 装机量/新增拆不出来 ⇒ 页面显示 —）
        //   用 ulast 按窗口算 ✓ 与全局 access_active_* 同一套口径 ✓
        'active24' => stat_window_count($b['ulast'] ?? array(), $__nowTs - 86400),
        'active7'  => stat_window_count($b['ulast'] ?? array(), $__w7ForBranch),
        'active30' => stat_window_count($b['ulast'] ?? array(), $__w30ForBranch),
        'play'     => (int) ($b['play'] ?? 0),
        'hourly'   => stat_hourly_series($b['hourly'] ?? array(), $now),
            'beats'    => (int) $b['beats'],
            'last'     => (int) $b['last'],
            'version'  => (string) $b['ver'],
            'app_vers' => $b['app_vers'] ?? array(),
            // ★ 2026-10-25：main（官方正版）/ test（官方测试）/ downstream（下游）
            'official' => $kind !== 'downstream',
            'kind'     => $kind,
            'rank'     => $rank,
        );
    }
    // 官方主线排最前 ✓ 其余按下游按人数倒序 ✓

    usort($list, function ($a, $b) {
        if ($a['rank'] !== $b['rank']) {
            return $a['rank'] - $b['rank'];
        }
        return $b['users'] - $a['users'];
    });

    // 下游分支数 = 非官方的分支数 ✓（用户要的就是这个口径 ✓）
    $downstreamCount = 0;
    foreach ($list as $b) {
        if (!$b['official']) {
            $downstreamCount++;
        }
    }

    // 活跃三个窗口（从 access 日志独立算 ✓）
    $dayStart = strtotime(date('Y-m-d', $now));
    $w7       = $dayStart - 6 * 86400;
    $w30      = $dayStart - 29 * 86400;
    $aToday = 0;
    $a24    = 0;
    $a7     = 0;
    $a30    = 0;
    $nowTs  = $now;
    foreach ($userLast as $t) {
        if ($t >= $dayStart) {
            $aToday++;
        }
        if ($t >= $nowTs - 86400) {
            $a24++;
        }
        if ($t >= $w7) {
            $a7++;
        }
        if ($t >= $w30) {
            $a30++;
        }
    }

    // ★★ 2026-11-02 用户要求：**未上报签名**也当成一条分支 ★★
    //   以前这些人只在 nosig_users 里有个数 ✗ 不参与分支列表 ✗
    //   现在塞一条进 $list ✓ 标签由 stats.php 显示成「未上报签名」✓
    //   ⚠️ kind 用 downstream ⇒ 会出现在「分支」下拉里 ✓（不是主线 ✓）
    if (!empty($noSig['users'])) {
        $__nosigUsers = count($noSig['users']);
        $list[] = array(
            'sig'      => 'nosig',
            'short'    => 'nosig',
            'kind'     => 'downstream',
            'official' => false,
            'users'    => $__nosigUsers,
            'beats'    => (int) $noSig['beats'],
            'last'     => (int) $noSig['last'],
            'version' => (string) $noSig['ver'],
            'app_vers' => $noSig['app_vers'] ?? array(),
            'active24' => stat_window_count($noSig['ulast'], $__nowTs - 86400),
            'active7' => stat_window_count($noSig['ulast'], $__w7ForBranch),
            'active30' => stat_window_count($noSig['ulast'], $__w30ForBranch),
            'play' => (int) $noSig['play'],
            'hourly' => stat_hourly_series($noSig['hourly'], $now),
        );
        $downstreamCount++;
    }

    return array(
        'interval'            => $interval,
        // ★ 2026-11-02 把「每台设备首见日」带出去 ✓
        //   ⚠️ 上一版我在 stat_scan() 里用它 ✗ 但那是**另一个函数**的局部变量 ✗ 永远是空 ✗
        'first_day'           => $__firstDay,
        'timeline' => $timeline,
        'app_vers' => $appVersions,
        // ★ 从 access 日志算出来的活跃（心跳也会刷新 ✓）
        'access_active_today' => $aToday,
        'access_active_24'    => $a24,
        'access_active_7'     => $a7,
        'access_active_30'    => $a30,
        'beat_count'          => $beats,
        'beat_users'          => count($beatUsers),
        // ★ 折线图数据：过去 24 小时逐小时的活跃设备数 + 心跳次数 ✓
        //   在 stat_scan() 里再转成 [{hour, dev, beat}] 的紧凑数组 ✓
        'beat_hourly'         => $beatHourly,
        'update_users'        => count($updateUsers),
        // ★ 活跃总时长：Σ(每次心跳当时的间隔) ✓
        //   不是「次数 × 当前间隔」✗ 那样改配置会把历史也重算 ✗
        'play_seconds'        => $playSecondsReal,
        // ★ 同时有 update + beat 的用户数 ✓
        'accept_update_users' => count($both),
        // ★ 分支（2026-10-25 用户要求改口径）
        //   页面标题从「下游分支」改成「分支」✓ 因为它**包含官方主线** ✓
        //   => branch_count 改成**全部**（官方 + 下游）✓ 光看这个数不会误会 ✓
        //   同时保留 downstream_count ✓ 想知道"被改包多少人"仍能查 ✓
        'branch_count'        => count($list),
        'downstream_count'    => $downstreamCount,
        // 官方主线有几条（正常 1~3：正式 / 旧版正式 / debug ✓）
        'official_count'      => count($list) - $downstreamCount,
        // 官方签名白名单（供页面/排查用 ✓ 数据来自 official_sigs.txt）
        //   $officialMap 在函数前半段读好了 ✓ 键是前缀、值是 main/test ✓
        'official_prefixes'   => array_keys($officialMap),
        'branches'            => $list,
        'branch_users'        => count($branches) > 0
            ? array_sum(array_map(function ($x) { return $x['users']; }, $list))
            : 0,
        // 没上报签名的（老客户端）单独给一个数 ✓ 不算分支 ✗
        'nosig_users'         => count($noSig['users']),
        // ★ 2026-11-02 C：access 日志里的去重设备总数 ✓ 页面用来对账 ✓
        'access_dev_total'    => (int) ($__accessDevTotal ?? 0),
        'nosig_beats'         => (int) $noSig['beats'],
    );
}

/**
 * 把 `$beatHourly`（以整点 ts 为键）转成**定长 24 项**的序列 ✓ 方便前端画图。
 *
 * - 缺的小时补 0 ✓ 前端不用处理空洞
 * - 顺序：最早 → 最新（左到右）✓
 * - **最后一格 = 上一个已走完的小时** ✓ 不含当前小时 ✗
 *   （用户 2026-10-26：「活跃统计不统计本小时的，不然会偏小」）
 * - 每项：array('t'=>ts, 'h'=>'HH:00', 'dev'=>设备数, 'beat'=>心跳次数)
 */
/** 数一下「最后出现时间 >= $since」的数量（按签名算活跃用 ✓ 与全局同口径） */
function stat_window_count($ulast, $since)
{
    $n = 0;
    foreach ((array) $ulast as $t) {
        if ((int) $t >= $since) {
            $n++;
        }
    }
    return $n;
}

function stat_hourly_series($bucket, $now = null)
{
    $out = array();
    if (!is_array($bucket)) {
        $bucket = array();
    }
    // ★ 2026-10-26 用户要求：「活跃统计不统计本小时的，不然会偏小」
    //   ⇒ 最后一格取**上一个已走完的小时** ✓ 不含当前小时 ✗
    //   例如现在 10:39 ⇒ 最后一格是 09:00（10:00 那格还没走完 ✗ 会把尾巴拉低 ✗）
    $now = $now ?? time();
    $lastHour = $now - ($now % 3600) - 3600;      // 上一个完整小时 ✓
    for ($i = 23; $i >= 0; $i--) {
        $hs = $lastHour - $i * 3600;
        $b = isset($bucket[$hs]) ? $bucket[$hs] : null;
        $out[] = array(
            't'    => $hs,
            'h'    => date('H:00', $hs),
            'dev'  => is_array($b) && isset($b['dev']) && is_array($b['dev']) ? count($b['dev']) : 0,
            'beat' => is_array($b) && isset($b['beat']) ? (int) $b['beat'] : 0,
        );
    }
    return $out;
}


/** Observed device population. Missing log days are unknown, not zero activity. */
function stat_device_timeline(array $deviceDays, array $logDays, $now, array $logRanges = array())
{
    $today = date('Ymd', $now);
    $dayStart = strtotime(date('Y-m-d', $now));
    $win7 = date('Ymd', $dayStart - 6 * 86400);
    $first = array(); $daily = array(); $newByDay = array();
    foreach ($deviceDays as $device => $days) {
        ksort($days);
        $first[$device] = (string) array_key_first($days);
        $newByDay[$first[$device]] = ($newByDay[$first[$device]] ?? 0) + 1;
        foreach ($days as $day => $ts) { $daily[$day][$device] = $ts; }
    }
    ksort($logDays); ksort($newByDay); ksort($daily);
    $start = $logDays ? (string) array_key_first($logDays) : $today;
    $start = max($start, date('Ymd', $dayStart - (STAT_HISTORY_DAYS - 1) * 86400));
    $lastSeen = array(); $curve = array(); $missing = array(); $installs = 0;
    $suspect = array(); $previousEnd = null;
    ksort($logRanges);
    foreach ($logRanges as $rangeDay => $range) {
        if ($previousEnd !== null && $range[0] - $previousEnd > 12 * 3600) {
            for ($gap = strtotime(date('Y-m-d', $previousEnd)); $gap <= strtotime(date('Y-m-d', $range[0])); $gap = strtotime('+1 day', $gap)) {
                $suspect[date('Ymd', $gap)] = true;
            }
        }
        $previousEnd = $range[1];
    }
    foreach ($daily as $day => $rows) {
        if ((string) $day < $start) { foreach ($rows as $device => $ts) { $lastSeen[$device] = $ts; } }
    }
    for ($ts = strtotime($start); $ts <= $dayStart; $ts = strtotime('+1 day', $ts)) {
        $day = date('Ymd', $ts);
        $cutoff = $day === $today ? $now : strtotime('+1 day', $ts) - 1;
        foreach (($daily[$day] ?? array()) as $device => $last) { $lastSeen[$device] = $last; }
        foreach ($lastSeen as $device => $last) { if ($last < $cutoff - STAT_RETENTION_DAYS * 86400) { unset($lastSeen[$device]); } }
        $known = !empty($logDays[$day]);
        if (!$known) { $missing[] = $day; }
        $curve[] = array('day' => $day, 'installs' => $known ? count($lastSeen) : null,
            'active' => $known ? count($daily[$day] ?? array()) : null,
            'new' => $known ? (int) ($newByDay[$day] ?? 0) : null,
            'status' => !$known ? 'missing' : (($day === $today || isset($suspect[$day])) ? 'partial' : 'observed'));
        $installs = count($lastSeen);
    }
    $newToday = (int) ($newByDay[$today] ?? 0); $new7 = 0;
    foreach ($newByDay as $day => $n) { if ((string) $day >= $win7) { $new7 += $n; } }
    return array('installs' => $installs, 'new_today' => $newToday, 'new_7' => $new7,
        'curve' => $curve, 'new_by_day' => $newByDay,
        'coverage' => array('from' => $start, 'through' => $today, 'missing_days' => $missing, 'suspected_partial_days' => array_keys($suspect), 'retention_window_complete' => false,
            'note' => '按现存访问日志中合法 SSAID 去重；新增为日志首见，不等于实际安装日期；历史日志缺失时为可观测下限。'));
}

function stat_scan()
{
    $now      = time();
    // 心跳侧的新指标（2026-10-25 ✓）算一次，最后合并进返回值 ✓
    $access   = stat_access_scan($now);
    // 活跃取「ids 表」和「access 日志」的**较大值** ✓
    //   两条链各自的盲区：
    //     ids 表   —— 依赖 stat_touch 成功（额度/IO/eligible ✗）
    //     access   —— 只算发过请求的（老包没心跳 ✗ 但那时更新检查还开着 ✓）
    //   ⇒ 取较大值最稳 ✓ 宁可多算也不漏算 ✓（用户要的是「别没记到」✓）
    $accActToday = (int) ($access['access_active_today'] ?? 0);
    $accAct24    = (int) ($access['access_active_24'] ?? 0);
    $accAct7     = (int) ($access['access_active_7'] ?? 0);
    $accAct30    = (int) ($access['access_active_30'] ?? 0);
    $today    = date('Ymd', $now);
    $dayStart = strtotime(date('Y-m-d', $now));       // 今天 0 点
    $win7     = date('Ymd', strtotime('-6 days', $dayStart));
    $win30    = date('Ymd', strtotime('-29 days', $dayStart));

    $installs = 0;
    $actToday = 0;
    $act24    = 0;      // 24 小时内活跃（滚动窗口 ✓ 和「今日」不同 ✓）
    $act7     = 0;
    $act30    = 0;
    $newToday = 0;
    $new7     = 0;
    $models   = array();
    $systems  = array();
    $sources  = array();
    $newByDay = array();
    $recent   = array();
    $expired  = 0;

    $files = glob(STAT_ID_DIR . '/*.log');
    if ($files === false) {
        $files = array();
    }

    /* ★ 2026-10-19 去重：同一台设备的 SSAID 相同，但重装/清数据后随机 ID 会变 ✗
     *   以前按 uid 逐行 +1 ⇒ 一台设备可能算成 2~3 台 ✗
     *   现在先合并：ss → (f=最早, l=最近)，同 ss 只保留「最近活跃那一行」当代表 ✓
     *   老数据没有 ss（老版本不上报）⇒ 自动回落按 uid 算 ✓ 不受影响 ✓
     */
    $dedupeF = array();   // ss => 最早
    $dedupeL = array();   // ss => 最近
    $dedupeUid = array();
    $canon   = array();   // uid => true 代表行 / false 被合并掉
    $ssOf    = array();   // uid => ss
    foreach ($files as $pf) {
        $prows = stat_read_json_file($pf);
        foreach ($prows as $puid => $prow) {
            if (!is_array($prow)) {
                continue;
            }
            $ss = isset($prow['ss']) ? strtolower((string) $prow['ss']) : '';
            if (!preg_match('/^[a-f0-9]{16}$/', $ss) || trim($ss, '0') === '') {
                continue;
            }
            $ssOf[$puid] = $ss;
            $pf1 = (int) ($prow['f'] ?? 0);
            $pl1 = (int) ($prow['l'] ?? 0);
            if (!isset($dedupeF[$ss]) || $pf1 < $dedupeF[$ss]) {
                $dedupeF[$ss] = $pf1 > 0 ? $pf1 : ($dedupeF[$ss] ?? 0);
            }
            if (!isset($dedupeL[$ss]) || $pl1 > $dedupeL[$ss]) {
                if (isset($dedupeUid[$ss])) { $canon[$dedupeUid[$ss]] = false; }
                $dedupeUid[$ss] = $puid;
                $dedupeL[$ss] = $pl1;
                $canon[$puid] = true;             // 最近活跃的那行当代表
            } elseif (!isset($canon[$puid])) {
                $canon[$puid] = false;
            }
        }
    }
    // 同 ss 的其它行标为非代表
    foreach ($ssOf as $u => $ss) {
        if (!isset($canon[$u])) {
            $canon[$u] = false;
        }
    }

    foreach ($files as $file) {
        $fh = @fopen($file, 'r');
        if ($fh === false) {
            continue;
        }
        if (!flock($fh, LOCK_SH)) {
            fclose($fh);
            continue;
        }
        $rows = stat_read_json_fh($fh);
        flock($fh, LOCK_UN);
        fclose($fh);
        stat_gc_rows($rows, $now, $expired); // in-memory only; never mutate source during aggregation

        foreach ($rows as $uid => $row) {
            if (!is_array($row)) {
                continue;
            }
            $first = isset($row['f']) ? (int) $row['f'] : 0;
            $last  = isset($row['l']) ? (int) $row['l'] : 0;
            if ($last <= 0) {
                continue;
            }
            // ★ 去重：属于某个 SSAID 的行只认「代表行」，并且用合并后的 f/l
            if (isset($ssOf[$uid])) {
                if (empty($canon[$uid])) {
                    continue;                     // 被同一台设备的另一行合并掉了 ✗ 不重复计
                }
                $ss = $ssOf[$uid];
                if (!empty($dedupeF[$ss])) {
                    $first = $dedupeF[$ss];
                }
                if (!empty($dedupeL[$ss])) {
                    $last = $dedupeL[$ss];
                }
            }

            $firstDay = date('Ymd', $first);
            $lastDay  = date('Ymd', $last);

            $installs++;
            if ($last >= $dayStart) {
                $actToday++;
            }
            if ($last >= $now - 86400) {
                $act24++;
            }
            if ($lastDay >= $win7) {
                $act7++;
            }
            if ($lastDay >= $win30) {
                $act30++;
            }
            if ($firstDay === $today) {
                $newToday++;
            }
            if ($firstDay >= $win7) {
                $new7++;
            }
            if (!isset($newByDay[$firstDay])) {
                $newByDay[$firstDay] = 0;
            }
            $newByDay[$firstDay]++;

            $model = isset($row['m']) && $row['m'] !== '' ? (string) $row['m'] : '未知机型';
            $model = preg_replace('/\s+/', ' ', trim($model));
            if ($model === '') {
                $model = '未知机型';
            }
            $sys   = isset($row['s']) && $row['s'] !== '' ? (string) $row['s'] : '未知系统';
            $ver   = isset($row['v']) && $row['v'] !== '' ? (string) $row['v'] : '';
            $src   = isset($row['src']) && $row['src'] !== '' ? (string) $row['src'] : '未上报';

            $models[$model]  = isset($models[$model]) ? $models[$model] + 1 : 1;
            $systems[$sys]   = isset($systems[$sys]) ? $systems[$sys] + 1 : 1;
            $sources[$src]   = isset($sources[$src]) ? $sources[$src] + 1 : 1;

            $recent[] = array(
                'uid' => $uid,
                'l'   => $last,
                'm'   => $model,
                's'   => $sys,
                'v'   => $ver,
                'src' => $src,
            );
        }
    }

    arsort($models);
    arsort($systems);
    arsort($sources);
    ksort($newByDay);

    // 最近活跃：按最后请求时间倒序，页面/机器人能看到"最近有哪些设备在用"
    usort($recent, function ($a, $b) {
        return $b['l'] - $a['l'];
    });
    $recent = array_slice($recent, 0, 50);

    $idsInstalls = $installs;
    $timeline = $access['timeline'];
    $installs = (int) $timeline['installs'];
    $appVers = $access['app_vers'];
    arsort($appVers);
    if (array_sum($appVers) !== $installs) {
        throw new LogicException('Version distribution does not match installs');
    }
    foreach ($access['branches'] as $branch) {
        if (array_sum($branch['app_vers']) !== $branch['users']) {
            throw new LogicException('Branch version distribution does not match installs');
        }
    }
    $newToday = (int) $timeline['new_today'];
    $new7 = (int) $timeline['new_7'];
    $curve = $timeline['curve'];
    $newByDay = $timeline['new_by_day'];

    return array(
        'built_at'     => $now,
        'installs'     => $installs,
        'ids_installs' => $idsInstalls,
        'stats_schema' => 2,
        'population' => 'access_ssaid_60d',
        'coverage' => $timeline['coverage'],
        // Primary windows share the access device population, with no ID-table cap.
        'active_today' => $accActToday,
        // ★ 24 小时内活跃（滚动窗口 ✓ 用户 2026-10-25 点名要的 ✓）
        //   和「今日活跃」的区别：今日 = 从 0 点算 ✓ 24h = 滚动往前 24 小时 ✓
        'active_24h'   => $accAct24,
        'active_7'     => $accAct7,
        'active_30'    => $accAct30,
        // 两个来源分别留一份 ✓ 方便对账
        'active_today_ids'    => $actToday,
        'active_24h_ids'      => $act24,
        'active_24h_access'   => $accAct24,
        'active_today_access' => $accActToday,
        'new_today'    => $newToday,
        'new_7'        => $new7,
        'inactive_30'  => $installs - $accAct30,
        'expired_now'  => $expired,
        'new_by_day'   => $newByDay,
        'models'       => $models,
        'systems'      => $systems,
        'app_vers_schema' => 1,
        'app_vers'     => $appVers,
        'sources'      => $sources,
        'recent'       => $recent,
        'curve'        => $curve,
        'shards'       => count($files),
        // ── 心跳侧的新指标（2026-10-25 ✓ 用户定的口径）──
        //   活跃总时长 = 心跳次数 × 服务器间隔 ✓
        //   接受更新用户 = 同时有 update + beat ✓
        //   分支 = 不同签名各算一支 ✓
        'beat_count'          => (int) ($access['beat_count'] ?? 0),
        'beat_users'          => (int) ($access['beat_users'] ?? 0),
        // ★ 折线图：过去 24 小时逐小时活跃（数组下标 0..23，最早→最新）
        //   元素 = array('t' => 整点时间戳, 'h' => 'HH:00', 'dev' => 活跃设备数, 'beat' => 心跳次数)
        'beat_hourly'         => stat_hourly_series($access['beat_hourly'] ?? array(), $now),
        'beat_interval'       => (int) ($access['interval'] ?? 30),
        'play_seconds'        => (int) ($access['play_seconds'] ?? 0),
        'accept_update_users' => (int) ($access['accept_update_users'] ?? 0),
        'branch_count'        => (int) ($access['branch_count'] ?? 0),
        'official_count'      => (int) ($access['official_count'] ?? 0),
        'downstream_count'    => (int) ($access['downstream_count'] ?? 0),
        'branches'            => is_array($access['branches'] ?? null) ? $access['branches'] : array(),
        'branch_users'        => (int) ($access['branch_users'] ?? 0),
        'nosig_users'         => (int) ($access['nosig_users'] ?? 0),
        'nosig_beats'         => (int) ($access['nosig_beats'] ?? 0),
    );
}
