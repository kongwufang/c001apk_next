<?php
/**
 * c001apk_next 统计页（**公开可访问**，2026-10-18 起）：
 *   https://service.houlangs.cn/c001apk/stats.php
 *
 * 原来要 `?key=<STATS_KEY>`，用户要求改成公开 ✓
 * 页面数据全是聚合值 + 设备标识打码 ✓ 不含 IP / 明文 ID ✓
 * `?key=` 仍然兼容（老链接照常能开 ✓）
 *
 * ## 数据源（2026-10-18 整页重写）
 * `stat_lib.php` 的 `stat_scan()` —— 扫 `data/ids/` 分片表 ✓
 * 与 `badge.php`（README 用的那张 SVG 卡片）**同一个数据源、同一份缓存** ✓
 * ⇒ 两处数字**必然一致** ✓
 *
 * ⚠️ 旧版读的是 `data/access-*.log`（只算发过更新请求的 ✗）
 *    ⇒ 只有 55 个请求 / 35 个用户 ✗ 而真实装机 **601** ✓ 差 17 倍 ✗
 *    ⇒ 这次整页重写，换到 `ids/` 数据 ✓
 *
 * ## 页面结构
 * ```
 * ① 卡片：总装机量 / 今日活跃 / 今日新增 / 7 天内活跃 / 30 天内活跃 / 7 天内新增
 * ② 折线图（纯 SVG，无 JS）：总装机量 · 活跃 · 新增
 * ③ 按天统计表
 * ④ 机型 / 系统 / 客户端版本 / 安装来源 四张分布表
 * ⑤ 最近 50 条
 * ```
 *
 * ## 文案约定
 * 页面上**不出现「ID」字样** ✓（用户要求：避免歧义）
 * 一律叫「设备」✓ 装机量就叫「装机量」✓
 */

require __DIR__ . '/conf.php';
require_once __DIR__ . '/heartbeat_runtime_lib.php';

// 统计页公开（2026-10-18）✓ 不再校验 key
// 历史聚合仍读 30 分钟缓存；当前在线单独读取新版心跳实时状态。
header('X-Robots-Tag: noindex, nofollow');
header('Referrer-Policy: no-referrer');

/** 含实时在线数的响应不得被浏览器或中间缓存复用。 */
function stats_online_no_store()
{
    header('Cache-Control: no-store, max-age=0, no-cache, must-revalidate');
    header('Pragma: no-cache');
    header('Expires: 0');
}

/** 与聚合统计使用同一官方签名前缀文件，但不依赖可能已过期的统计缓存。 */
function stats_online_official_prefixes(): array
{
    $officialMap = array();
    $file = DATA_DIR . '/official_sigs.txt';
    if (is_file($file)) {
        foreach (@file($file) ?: array() as $line) {
            $line = trim($line);
            if ($line === '' || $line[0] === '#') {
                continue;
            }
            $parts = preg_split('/\s+/', strtolower($line));
            $prefix = $parts[0] ?? '';
            $kind = $parts[1] ?? 'main';
            if ($prefix !== '' && in_array($kind, array('main', 'test'), true)) {
                $officialMap[$prefix] = $kind;
            }
        }
    }
    if (!$officialMap) {
        $officialMap = array('9e7692d0d3f9' => 'main', '19cba2019ddc' => 'test');
    }
    return array_keys($officialMap);
}

/** 出错只表示不可用，不能把读取失败伪装成零在线。 */
function stats_live_online_snapshot(): array
{
    try {
        return hbr_online_snapshot();
    } catch (Throwable $error) {
        return array('available' => false, 'online_count' => null, 'observed_at' => microtime(true));
    }
}

/** 只导出聚合结果；完整签名分布和运行时间隔留在服务端。 */
function stats_online_payload(array $snapshot, string $tab): array
{
    $scope = $tab === 'all' ? 'all' : ($tab === 'main' ? 'main' : 'branch');
    $observedAt = (float) ($snapshot['observed_at'] ?? microtime(true));
    if (!is_finite($observedAt)) {
        $observedAt = microtime(true);
    }
    $available = ($snapshot['available'] ?? false) === true
        && isset($snapshot['online_count']) && is_int($snapshot['online_count'])
        && $snapshot['online_count'] >= 0;
    $count = $available ? $snapshot['online_count'] : null;
    if ($available && $scope !== 'all') {
        $available = isset($snapshot['branches']) && is_array($snapshot['branches']);
        $count = $available ? 0 : null;
        $prefixes = $scope === 'main' ? stats_online_official_prefixes() : array();
        $branch = strtolower($tab);
        foreach ($available ? $snapshot['branches'] : array() as $signature => $n) {
            if (!is_int($n) || $n < 0) {
                $available = false;
                $count = null;
                break;
            }
            $signature = strtolower((string) $signature);
            if ($scope === 'main') {
                foreach ($prefixes as $prefix) {
                    if (strncmp($signature, $prefix, strlen($prefix)) === 0) {
                        $count += $n;
                        break; // 重叠的官方前缀不能把同一个签名加两次。
                    }
                }
            } elseif ($signature === $branch || substr($signature, 0, 12) === $branch) {
                $count += $n;
            }
        }
    }
    return array(
        'code' => $available ? 0 : 503,
        'online_count' => $count,
        'observed_at' => $observedAt,
        'scope' => $scope,
        'available' => $available,
    );
}

$fmtEarly = isset($_GET['format']) ? strtolower((string) $_GET['format']) : '';
// 保留原始在线筛选：旧聚合缓存可能还没有刚上线的新支线。
$__onlineTab = isset($_GET['tab']) && (string) $_GET['tab'] !== '' ? (string) $_GET['tab'] : 'all';

// 必须在 stat_lib.php、load_stats() 和 stats_schema 检查之前结束这个轻量请求。
if ($fmtEarly === 'online') {
    stats_online_no_store();
    header('Content-Type: application/json; charset=utf-8');
    $online = stats_online_payload(stats_live_online_snapshot(), $__onlineTab);
    http_response_code($online['available'] ? 200 : 503);
    echo json_encode($online, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_PRESERVE_ZERO_FRACTION);
    exit;
}

require __DIR__ . '/stat_lib.php';
// 历史徽章不含在线数，仍保留原来的公开缓存；HTML / data 不能缓存实时值。
if (!in_array($fmtEarly, array('json', 'svg', 'png'), true)) {
    stats_online_no_store();
}

// 给页面自己用：是否带了合法 key（带了就在页脚显示「管理员」标记，方便区分）
$__admin = isset($_GET['key']) && hash_equals(STATS_KEY, (string) $_GET['key']);

function h($s)
{
    return htmlspecialchars((string) $s, ENT_QUOTES, 'UTF-8');
}

/**
 * 设备标识打码：只留前缀 6 位 + `…` + 后缀 4 位
 *
 * ⚠️ 完整标识**不要**出现在页面上 ✗（用户要求保护隐私）
 * 但完全隐藏又没法区分两条记录 ✗ ⇒ 保留「可辨识、不可还原」的形态 ✓
 *   `3f9a2b1c4d5e6f70…`  →  `3f9a2b…6f70`
 * 短标识（< 12 位）直接全打码 ✓
 */
function mask_id($v)
{
    $v = (string) $v;
    $len = strlen($v);
    if ($len === 0) {
        return '';
    }
    if ($len <= 12) {
        return str_repeat('*', $len);
    }
    return substr($v, 0, 6) . '…' . substr($v, -4);
}

/**
 * 把 `beat_hourly`（24 项数组）画成折线图。
 *
 * ## 视觉对齐「装机量曲线」（2026-10-25 用户要求：「把这个折线统计图向上面的安装量的
 *    统计图对齐」）
 *
 * 与 `render_curve_svg()` 保持完全一致：
 *   viewBox 860×260 / width:100% max-width:860px / 5 条网格线 / font-size:10 /
 *   padL 48 padR 16 padT 18 padB 34 / 线宽 2
 * 只有颜色不同（这里是活跃，用绿色 #16a34a；装机量用蓝色 #2563eb）✓
 *
 * ## 数据
 * 只统计**已走完的小时** ✓ 不含当前小时（用户 2026-10-26：「活跃统计不统计本小时的，
 * 不然会偏小」）
 *
 * @param array $series [{t,h,dev,beat}, ...] 24 项，最早→最新
 */
function render_hourly_chart(array $series)
{
    $W = 860;
    $H = 260;
    $padL = 48;
    $padR = 16;
    $padT = 18;
    $padB = 34;
    $iw = $W - $padL - $padR;
    $ih = $H - $padT - $padB;

    if (!$series) {
        return '<div style="color:#888;padding:20px">暂无心跳数据</div>';
    }

    $maxDev = 0;
    $sumBeat = 0;
    $peakDev = 0;
    $peakAt = '';
    foreach ($series as $it) {
        $d = (int) $it['dev'];
        $maxDev = max($maxDev, $d);
        $sumBeat += (int) $it['beat'];
        if ($d > $peakDev) {
            $peakDev = $d;
            $peakAt = (string) $it['h'];
        }
    }
    // 上限取整：跟装机图一样按 10 的幂对齐，且 >= 5
    $max = max(5, $maxDev);
    $step = pow(10, max(0, (int) floor(log10($max)) - 1));
    $max = (int) (ceil($max / ($step * 5)) * ($step * 5));
    if ($max <= 0) {
        $max = 5;
    }

    $n = count($series);
    $dx = $n > 1 ? $iw / ($n - 1) : 0;

    $svg = '<svg viewBox="0 0 ' . $W . ' ' . $H . '" width="100%" style="max-width:' . $W . 'px"'
        . ' xmlns="http://www.w3.org/2000/svg" role="img" aria-label="过去 24 小时每小时活跃设备数">';
    $svg .= '<defs><linearGradient id="hg24" x1="0" y1="0" x2="0" y2="1">'
        . '<stop offset="0%" stop-color="#16a34a" stop-opacity="0.28"/>'
        . '<stop offset="100%" stop-color="#16a34a" stop-opacity="0.01"/>'
        . '</linearGradient></defs>';

    // 网格 + Y 轴（5 条 ✓ 和装机图一致）
    for ($i = 0; $i <= 5; $i++) {
        $y = $padT + $ih - ($ih * $i / 5);
        $val = (int) round($max * $i / 5);
        $svg .= sprintf(
            '<line x1="%d" y1="%.1f" x2="%d" y2="%.1f" stroke="#e5e7eb" stroke-width="1"/>',
            $padL, $y, $padL + $iw, $y
        );
        $svg .= sprintf(
            '<text x="%d" y="%.1f" font-size="10" fill="#9ca3af" text-anchor="end">%s</text>',
            $padL - 6, $y + 3, number_format($val)
        );
    }

    // 折线 + 面积
    $pts = array();
    $area = array();
    foreach ($series as $i => $it) {
        $x = $padL + $dx * $i;
        $y = $padT + $ih - ($ih * ((int) $it['dev'] / $max));
        $pts[] = array($x, $y, $it);
        $area[] = round($x, 1) . ',' . round($y, 1);
    }
    $svg .= sprintf(
        '<polygon points="%d,%.1f %s %d,%.1f" fill="url(#hg24)"/>',
        $padL, $padT + $ih, implode(' ', $area), $padL + $iw, $padT + $ih
    );
    $line = array();
    foreach ($pts as $p) {
        $line[] = round($p[0], 1) . ',' . round($p[1], 1);
    }
    $svg .= sprintf(
        '<polyline fill="none" stroke="#16a34a" stroke-width="2" stroke-linejoin="round" stroke-linecap="round" points="%s"/>',
        implode(' ', $line)
    );

    // 圆点 + 悬停明细 + X 轴刻度（每 3 小时 ✓ 和装机图一样 font-size:10）
    foreach ($pts as $i => $p) {
        list($x, $y, $it) = $p;
        $tip = sprintf('%s  活跃 %d 台 / 心跳 %d 次', $it['h'], (int) $it['dev'], (int) $it['beat']);
        $svg .= sprintf(
            '<circle cx="%.1f" cy="%.1f" r="2.6" fill="#fff" stroke="#16a34a" stroke-width="1.5"><title>%s</title></circle>',
            $x, $y, htmlspecialchars($tip, ENT_QUOTES, 'UTF-8')
        );
        if ($i % 3 === 0) {
            $svg .= sprintf(
                '<text x="%.1f" y="%d" font-size="10" fill="#9ca3af" text-anchor="middle">%s</text>',
                $x, $H - 12, htmlspecialchars(substr((string) $it['h'], 0, 2) . ':00', ENT_QUOTES, 'UTF-8')
            );
        }
    }

    $svg .= '</svg>';

    return $svg
        . '<div style="display:flex;flex-wrap:wrap;gap:16px;font-size:12px;color:#888;margin-top:6px">'
        . '<span><i style="display:inline-block;width:10px;height:10px;border-radius:50%;background:#16a34a;margin-right:6px;vertical-align:-1px"></i>活跃设备（台）</span>'
        . '<span>峰值 <b style="color:#111827">' . $peakDev . '</b> 台（' . htmlspecialchars($peakAt, ENT_QUOTES, 'UTF-8') . '）</span>'
        . '<span>24h 心跳合计 <b style="color:#111827">' . number_format($sumBeat) . '</b> 次</span>'
        . '</div>';
}

/**
 * 读统计缓存 —— **只读，永远不现算** ✓
 *
 * ## 为什么改成只读（2026-10-25）
 *
 * 用户：「stats.php 来完成统计，那么请求的延迟会被放大，我的想法是服务器建个定时任务
 *        来统计，每半小时执行一次输出结果，php 只需要读结果返回」
 *
 * 原来的逻辑有个坑 ✗：
 *   缓存 30 分钟内 ⇒ 很快 ✓
 *   一过 30 分钟 ⇒ **第一个访问的人**会在请求里跑 `stat_scan()` ✗
 *     要扫 `data/ids/` 分片 + 当天 access 日志（几十万行 ✗）
 *     ⇒ 那一次请求等好几秒 ✗ 访问量一上来就堆锁 ✗
 *
 * 现在：
 *   **只有 `stats_compute.php`（cron 每 30 分钟）** 调 `stat_scan()` ✓
 *   本函数只读 `data/stats_cache.json` ✓ 响应稳定毫秒级 ✓ 与数据量无关 ✓
 *
 * 三种情况：
 *   ① 缓存存在（不管多旧）⇒ 直接用 ✓ 过期了也照用，页面上会显示"数据更新于 X 分钟前" ✓
 *   ② 缓存不存在（首次部署 / cron 挂了）⇒ **兜底算一次** ✓ 只为不让页面空白 ✓
 *      这次会慢 ✗ 但只发生一次 ✓ cron 一跑起来就不会再走这条路 ✓
 *   ③ 连兜底都失败 ⇒ 返回空数组 ✓ 页面显示"暂无数据" ✓
 *
 * @return array{0: array, 1: int, 2: bool} [数据, 缓存时间戳, 是否来自缓存]
 */
function load_stats()
{
    $cacheFile = DATA_DIR . '/stats_cache.json';
    $lockFile  = DATA_DIR . '/stats_cache.lock';

    $readCache = function () use ($cacheFile) {
        if (!is_file($cacheFile)) {
            return null;
        }
        $raw = @file_get_contents($cacheFile);
        if ($raw === false || $raw === '') {
            return null;
        }
        $w = json_decode($raw, true);
        return (is_array($w) && isset($w['ts'], $w['data'])) ? $w : null;
    };

    // ① 有缓存就用，不管多旧 ✓（页面会显示"数据更新于 X 分钟前"）
    $w = $readCache();
    if ($w !== null) {
        return array($w['data'], (int) $w['ts'], true);
    }

    // ② 缓存不存在 ⇒ 兜底算一次（只为不让页面空白；正常情况走不到这）
    $fp = @fopen($lockFile, 'c');
    if ($fp !== false && @flock($fp, LOCK_EX | LOCK_NB)) {
        try {
            // cron 与页面兜底使用同一个锁；等待锁期间可能已经有新缓存发布。
            $w = $readCache();
            if ($w !== null) {
                return array($w['data'], (int) $w['ts'], true);
            }
            $data = stat_scan();
            $ts = time();
            // 临时文件 + 原子替换，避免其它只读请求碰到半截 JSON。
            stat_write_json_file($cacheFile, array(
                'ts' => $ts, 'time' => date('Y-m-d H:i:s', $ts), 'data' => $data,
            ));
            return array($data, $ts, false);
        } finally {
            @flock($fp, LOCK_UN);
            @fclose($fp);
        }
    }
    if ($fp !== false) {
        @fclose($fp);
    }
    return array(array(), 0, false);
}

list($S, $cacheTs, $fromCache) = load_stats();
if (($S['stats_schema'] ?? 0) !== 2) { http_response_code(503); echo '统计口径升级中，请稍后刷新。'; exit; }

// 间隔来自当前新版配置，不读历史缓存、不回落旧版 60 秒、不做区间钳制。
try {
    $beatInterval = hbr_new_interval();
} catch (Throwable $error) {
    $beatInterval = null;
}
$S['beat_interval'] = $beatInterval;
$__online = null;
if (!in_array($fmtEarly, array('json', 'svg', 'png'), true)) {
    // 历史聚合先走原缓存，再为本次 HTML / data 请求读取一次实时在线状态。
    $__online = stats_online_payload(stats_live_online_snapshot(), $fmtEarly === 'data' ? 'all' : $__onlineTab);
}

// ★ 2026-10-26 用户要求：`?tab=` 切换 —— 所有 / 主线 / 每个支线（按用户量降序）
//   按钮放在「分支」标题右侧 ✓ 不再用底部分页 ✗
$__tab = isset($_GET['tab']) ? (string) $_GET['tab'] : 'all';
if ($__tab === '') {
    $__tab = 'all';
}

$installs    = (int) ($S['installs'] ?? 0);
$activeToday = (int) ($S['active_today'] ?? 0);
// ★ 24 小时内活跃（滚动窗口 ✓ 2026-10-25 用户点名 ✓）
//   今日活跃 = 从 0 点算 ✓ 这个 = 往前推 24 小时 ✓ 两个都要 ✓
$active24    = (int) ($S['active_24h'] ?? 0);
$active7     = (int) ($S['active_7'] ?? 0);
$active30    = (int) ($S['active_30'] ?? 0);
$newToday    = (int) ($S['new_today'] ?? 0);
$new7        = (int) ($S['new_7'] ?? 0);
$shards      = (int) ($S['shards'] ?? 0);
$curve       = is_array($S['curve'] ?? null) ? $S['curve'] : array();
$models      = is_array($S['models'] ?? null) ? $S['models'] : array();
$systems     = is_array($S['systems'] ?? null) ? $S['systems'] : array();
$hasVersionStats = ($S['app_vers_schema'] ?? 0) === 1;
$appVers     = $hasVersionStats && is_array($S['app_vers'] ?? null) ? $S['app_vers'] : array();
$sources     = is_array($S['sources'] ?? null) ? $S['sources'] : array();
$recent      = is_array($S['recent'] ?? null) ? $S['recent'] : array();

// ── 心跳侧的新指标（2026-10-25 ✓ 用户定的口径）──
//   活跃总时长 = 心跳被请求到的次数 × 服务器要求的间隔时长 ✓
//   接受更新用户 = 同时有 update 上报和 heartbeat 上报 ✓
//   分支 = 发现一个不同的签名就算一个不同分支 ✓
$beatCount    = (int) ($S['beat_count'] ?? 0);
$beatUsers    = (int) ($S['beat_users'] ?? 0);
// $beatInterval 为当前新版间隔或 null；不可用时只应显示「--」。
$playSeconds  = (int) ($S['play_seconds'] ?? 0);
$acceptUpdate = (int) ($S['accept_update_users'] ?? 0);
$branchCount  = (int) ($S['branch_count'] ?? 0);
$branches     = is_array($S['branches'] ?? null) ? $S['branches'] : array();
$branchUsers  = (int) ($S['branch_users'] ?? 0);

// All formats consume the same aggregate population.
$__idsInstalls = (int) ($S['ids_installs'] ?? 0);
$nosigUsers   = (int) ($S['nosig_users'] ?? 0);
$nosigBeats   = (int) ($S['nosig_beats'] ?? 0);

/**
 * 秒 -> 「X 小时 Y 分」✓
 * 少于 1 小时就只给分钟 ✓，少于 1 分钟给秒 ✓
 */
$fmtDuration = function ($sec) {
    // 2026-10-25 用户要求：最小单位**分钟** ✓ 不显示秒 ✗
    //   「不满一分的按照低分那段算」=> **向上取整到分钟** ✓
    //   例：0 秒 -> 1 分钟；90 秒 -> 2 分钟；3700 秒 -> 1 小时 2 分
    $min = (int) ceil(((int) $sec) / 60);
    if ($min < 1) {
        $min = 1;
    }
    $h = intdiv($min, 60);
    $m = $min % 60;
    if ($h <= 0) {
        return $m . ' 分钟';
    }
    return number_format($h) . ' 小时' . ($m > 0 ? (' ' . $m . ' 分') : '');
};

// ── ?format=svg —— README 的徽章与曲线图 ✓ ─────────────────
//
// README 里有这两种用法（原本就是这个设计 ✓）：
//   [![装机量](…/stats.php?format=svg&metric=installs)](…)
//   ![装机量历史](…/stats.php?format=svg&metric=chart)
// ⇒ metric = installs / active / new ⇒ 出一张**单值徽章**
//   metric = chart                  ⇒ 出**装机量曲线**（SVG 折线）
// ── ?format=json —— shields.io endpoint（README 徽章用 ✓）────────────────
//
// ⚠️ 为什么不再用 format=svg 给 README：
//    **GitHub 的图片代理 camo 不渲染外链 SVG** ✗ ⇒ 徽章全是破图 ✗
//    （2026-10-24 实测：5 个 URL 全是 `HTTP 200 / image/svg+xml` ✗ 但 GitHub 就是不显示）
// ⇒ 改成 shields.io endpoint：shields 帮我们渲染成 **PNG** ✓ 且**支持中文** ✓
//
// README 里这样用（url 参数要 urlencode ✓）：
//   ![装机量](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2F…)
//
// $fmtEarly 已在实时在线入口前解析；其它历史格式保留原来的行为。

// ── ?format=data —— 原始聚合数据（2026-10-25 ✓ 排查/对账用）──
//   把 stat_scan() 的结果原样吐出来 ✓ 含心跳新指标 ✓
//   和页面同一份缓存 ✓ ⇒ 数字必然一致 ✓
if ($fmtEarly === 'data') {
    header('Content-Type: application/json; charset=utf-8');
    stats_online_no_store();
    header('Access-Control-Allow-Origin: *');
    // ⚠️ 2026-10-25：这里**必须**把能反推算法的字段摘掉 ✗
    //   用户要求：不展示活跃时长算法（防止被恶意利用）
    //   若原样吐 $S ⇒ 两个数字相除就得到间隔 ✗
    //   ⇒ 摘掉 beat_count / beat_interval / beat_users ✓
    //   play_seconds 保留 ✓（只知道累计时长，反推不出间隔 ✓）
    $pub = $S;
    // 本格式的历史聚合是全局数据，在线数也始终用全局，不能混入所选 tab 的口径。
    $pub['online_count'] = $__online['online_count'];
    $pub['online_observed_at'] = $__online['observed_at'];
    unset($pub['beat_count'], $pub['beat_interval'], $pub['beat_users'], $pub['recent']);
    if (!$hasVersionStats) {
        unset($pub['app_vers']);
    }
    echo json_encode(array(
        'ok'    => true,
        'ts'    => $cacheTs,
        'data'  => $pub,
    ), JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_PRETTY_PRINT);
    exit;
}
if ($fmtEarly === 'json') {
    $metric = isset($_GET['metric']) ? strtolower((string) $_GET['metric']) : 'installs';
    // 配色（2026-10-24 统一 ✓）
    //   ⚠️ active30 原来是 lightgrey ✗ 渲染出来**数值底是灰色** ✗
    //      跟其它四个（蓝/绿）明显不一样 ✗ 用户截图指出「30天活跃明显和其他不一样」
    //   ⇒ 规律：**蓝 = 总量 / 长期窗口**，**绿 = 今日 / 新增**
    //      装机量(蓝) 今日活跃(亮绿) 今日新增(绿) 7天内活跃(蓝) 30天内活跃(蓝)
    $mapJson = array(
        'installs' => array('装机量',      (int) $installs,     'blue'),
        // ⚠️ 2026-10-25：用户说「今日活跃」和「24 小时活跃」重复 ⇒ 页面只留 24 小时 ✓
        //   但 README 里的 ?metric=active 不能失效 ✗ ⇒ 这个 key 改成指 24 小时 ✓
        'active'   => array('24小时活跃',  (int) $active24,     'brightgreen'),
        'active24' => array('24小时活跃',  (int) $active24,     'brightgreen'),
        'new'      => array('今日新增',    (int) $newToday,     'green'),
        'new7'     => array('7天内新增',   (int) $new7,         'green'),
        'active7'  => array('7天内活跃',   (int) $active7,      'blue'),
        'active30' => array('30天内活跃',  (int) $active30,     'blue'),
        // 心跳侧（2026-10-25 ✓）
        //   ⚠️ 时长用「小时」显示 ✓ 徽章放不下「小时」两个字 ⇒ 标签里带单位 ✓
        // 用**分钟** ✓ 小时在这个量级永远是 0.0 ✗ 没意义 ✗
        'playtime'     => array('所有用户24h活跃时长(分)', (int) round($playSeconds / 60), 'purple'),
        'branches'     => array('活跃分支数',     (int) $branchCount,  'orange'),
    );
    list($labJ, $valJ, $colJ) = $mapJson[$metric] ?? $mapJson['installs'];
    header('Content-Type: application/json; charset=utf-8');
    header('Cache-Control: public, max-age=600');
    header('Access-Control-Allow-Origin: *');
    echo json_encode(array(
        'schemaVersion' => 1,
        'label'         => $labJ,
        'message'       => number_format($valJ),
        'color'         => $colJ,
    ), JSON_UNESCAPED_UNICODE);
    exit;
}

// ── ?format=png —— README 的曲线图（GD 直画 ✓ 不依赖字体 ✓）──────────────
//
// ⚠️ 服务器**没有任何中文字体** ✗ ⇒ 坐标轴/日期一律用 ASCII ✓（imagestring 内置字体 ✓）
//    所以这张图只有数字和日期 ✓ 没有中文标题 ✓
//
if ($fmtEarly === 'png') {
    $metric = isset($_GET['metric']) ? strtolower((string) $_GET['metric']) : 'chart';
    header('Cache-Control: public, max-age=600');
    header('Access-Control-Allow-Origin: *');
    if (!function_exists('imagecreatetruecolor')) {
        http_response_code(500);
        header('Content-Type: text/plain; charset=utf-8');
        echo 'GD not available';
        exit;
    }
    if ($metric !== 'chart') {
        http_response_code(400);
        header('Content-Type: text/plain; charset=utf-8');
        echo 'only metric=chart is supported for format=png';
        exit;
    }

    $pts = array();
    foreach ($curve as $p) {
        $pts[] = isset($p['installs']) ? (int) $p['installs'] : null;
    }
    $nn = count($pts);

    $W = 560; $H = 160;
    $padL = 46; $padR = 14; $padT = 14; $padB = 24;
    $im  = imagecreatetruecolor($W, $H);
    $bg   = imagecolorallocate($im, 255, 255, 255);
    $grid = imagecolorallocate($im, 234, 234, 234);
    $txtC = imagecolorallocate($im, 110, 110, 110);
    $line = imagecolorallocate($im, 66, 133, 244);
    $dot  = imagecolorallocate($im, 33, 90, 190);
    imagefilledrectangle($im, 0, 0, $W, $H, $bg);

    if ($nn < 2) {
        header('Content-Type: image/png');
        imagestring($im, 3, $padL, (int) ($H / 2) - 6, 'no data yet', $txtC);
        imagepng($im);
        imagedestroy($im);
        exit;
    }

    $knownPts = array_filter($pts, function ($p) { return $p !== null; });
    $max = $knownPts ? max($knownPts) : 1;
    $min = $knownPts ? min($knownPts) : 0;
    if ($max === $min) {
        $max = $min + 1;
    }
    $plotW = $W - $padL - $padR;
    $plotH = $H - $padT - $padB;

    // 横向网格 + 左侧刻度（ASCII 数字 ✓）
    for ($i = 0; $i <= 4; $i++) {
        $y = $padT + (int) round($plotH * $i / 4);
        imageline($im, $padL, $y, $W - $padR, $y, $grid);
        $v = (int) round($max - ($max - $min) * $i / 4);
        imagestring($im, 2, 4, $y - 6, (string) $v, $txtC);
    }

    // 折线
    $prev = null;
    for ($i = 0; $i < $nn; $i++) {
        if ($pts[$i] === null) { $prev = null; continue; }
        $x = $padL + (int) round($plotW * $i / ($nn - 1));
        $y = $padT + (int) round($plotH * (1 - ($pts[$i] - $min) / ($max - $min)));
        if ($prev !== null) {
            imageline($im, $prev[0], $prev[1], $x, $y, $line);
        }
        imagefilledellipse($im, $x, $y, 5, 5, $dot);
        $prev = array($x, $y);
    }

    // x 轴首尾日期（形如 2026-10-18 → 只取后 5 位 10-18 ✓）
    $d0 = (string) ($curve[0]['day'] ?? '');
    $d1 = (string) ($curve[$nn - 1]['day'] ?? '');
    $d0 = strlen($d0) > 5 ? substr($d0, -5) : $d0;
    $d1 = strlen($d1) > 5 ? substr($d1, -5) : $d1;
    $fw = imagefontwidth(2);
    imagestring($im, 2, $padL, $H - 18, $d0, $txtC);
    imagestring($im, 2, $W - $padR - $fw * strlen($d1), $H - 18, $d1, $txtC);

    header('Content-Type: image/png');
    imagepng($im);
    imagedestroy($im);
    exit;
}

$format = isset($_GET['format']) ? strtolower((string) $_GET['format']) : '';
if ($format === 'svg') {
    $metric = isset($_GET['metric']) ? strtolower((string) $_GET['metric']) : 'installs';

    /** XML 转义 */
    $xe = function ($t) {
        return htmlspecialchars((string) $t, ENT_QUOTES | ENT_XML1, 'UTF-8');
    };

    /** 出一张 shields 风格的单值徽章 */
    $badge = function ($label, $value) use ($xe) {
        $padX = 10;
        $hgt  = 26;
        $wLab = 0;
        $chars = preg_split('//u', $label, -1, PREG_SPLIT_NO_EMPTY);
        foreach ($chars as $ch) {
            $wLab += (strlen($ch) > 1) ? 12 : 6.6;
        }
        $wLab = (int) ceil($wLab) + 20;
        $wVal = strlen($value) * 8 + 20;
        $total = $wLab + $wVal;
        return '<svg xmlns="http://www.w3.org/2000/svg" width="' . $total . '" height="' . $hgt . '"'
             . ' role="img" aria-label="' . $xe($label) . '"><title>' . $xe($label) . '</title>'
             . '<circle cx="' . ($hgt / 2) . '" cy="' . ($hgt / 2) . '" r="0" fill="none"/>'
             . '<rect width="' . $total . '" height="' . $hgt . '" fill="#2f3640" rx="5"/>'
             . '<rect width="' . $wLab . '" height="' . $hgt . '" fill="#4b5563" rx="5"/>'
             . '<text x="' . $padX . '" y="18" fill="#fff" font-size="11"'
             . ' font-family="Segoe UI,Roboto,sans-serif">' . $xe($label) . '</text>'
             . '<text x="' . ($total - $padX) . '" y="19" fill="#fff" font-size="13"'
             . ' font-weight="700" text-anchor="end"'
             . ' font-family="Segoe UI,Roboto,sans-serif">' . $xe($value) . '</text>'
             . '</svg>';
    };

    header('Content-Type: image/svg+xml; charset=utf-8');
    header('Cache-Control: public, max-age=600');
    header('Access-Control-Allow-Origin: *');

    if ($metric === 'chart') {
        // 曲线：由 render_curve_svg 生成，抽走外层的 <svg> 直接用 ✓
        $svg = render_curve_svg($curve);
        // 去掉图例 div（README 里不需要 ✓）
        $svg = preg_replace('#<div style="display:flex.*?</div>#s', '', $svg);
        echo $svg;
        exit;
    }

    $map = array(
        'installs' => array('总装机量', $installs),
        'active'   => array('24小时活跃', $active24),
        'active24' => array('24小时活跃', $active24),
        'new'      => array('今日新增', $newToday),
        'new7'     => array('7天内新增', $new7),
        'active7'  => array('7天内活跃', $active7),
        'active30' => array('30天内活跃', $active30),
        'playtime'     => array('所有用户24h活跃时长(分)', (int) round($playSeconds / 60)),
        'branches'     => array('活跃分支数', $branchCount),
    );
    list($lab, $val) = $map[$metric] ?? $map['installs'];
    echo $badge($lab, number_format((int) $val));
    exit;
}

arsort($models);
arsort($systems);
arsort($sources);

/** `20261018` → `10-18` */
function dayLabel($ymd)
{
    $s = (string) $ymd;
    return strlen($s) === 8 ? substr($s, 4, 2) . '-' . substr($s, 6, 2) : $s;
}

/** `20261018` → `2026-10-18` */
function dayFull($ymd)
{
    $s = (string) $ymd;
    return strlen($s) === 8
        ? substr($s, 0, 4) . '-' . substr($s, 4, 2) . '-' . substr($s, 6, 2)
        : $s;
}

/**
 * 折线图（纯 SVG，不引任何 JS 库 ✓）
 *
 * 三个序列共用一根 Y 轴（按最大值归一化）：
 * 量级差太大（601 / 118 / 34 ✗）⇒ 分开画反而看不出趋势 ✗
 * 绝对值看下面的「按天统计」表 ✓
 */
function render_curve_svg(array $curve)
{
    $W = 860;
    $H = 260;
    $padL = 48;
    $padR = 16;
    $padT = 18;
    $padB = 34;
    $iw = $W - $padL - $padR;
    $ih = $H - $padT - $padB;

    if (count($curve) === 0) {
        return '<div style="color:#888;padding:20px">暂无曲线数据（history.log 还是空的）</div>';
    }

    $series = array(
        array('key' => 'installs', 'name' => '总装机量', 'color' => '#2563eb'),
        array('key' => 'active',   'name' => '活跃',     'color' => '#16a34a'),
        array('key' => 'new',      'name' => '新增',     'color' => '#ea580c'),
    );

    $max = 1;
    foreach ($curve as $p) {
        foreach ($series as $s) {
            $max = max($max, (int) ($p[$s['key']] ?? 0));
        }
    }
    $step = pow(10, max(0, (int) floor(log10($max)) - 1));
    $max = (int) (ceil($max / ($step * 5)) * ($step * 5));
    if ($max <= 0) {
        $max = 1;
    }

    $n = count($curve);
    $dx = $n > 1 ? $iw / ($n - 1) : 0;

    $svg = '<svg viewBox="0 0 ' . $W . ' ' . $H . '" width="100%" style="max-width:' . $W . 'px"'
         . ' xmlns="http://www.w3.org/2000/svg" role="img" aria-label="装机量曲线">';

    for ($i = 0; $i <= 5; $i++) {
        $y = $padT + $ih - ($ih * $i / 5);
        $val = (int) round($max * $i / 5);
        $svg .= sprintf(
            '<line x1="%d" y1="%.1f" x2="%d" y2="%.1f" stroke="#e5e7eb" stroke-width="1"/>',
            $padL, $y, $padL + $iw, $y
        );
        $svg .= sprintf(
            '<text x="%d" y="%.1f" font-size="10" fill="#9ca3af" text-anchor="end">%s</text>',
            $padL - 6, $y + 3, number_format($val)
        );
    }

    $every = $n <= 8 ? 1 : (int) ceil($n / 8);
    for ($i = 0; $i < $n; $i++) {
        if ($i % $every !== 0 && $i !== $n - 1) {
            continue;
        }
        $x = $padL + $dx * $i;
        $svg .= sprintf(
            '<text x="%.1f" y="%d" font-size="10" fill="#9ca3af" text-anchor="middle">%s</text>',
            $x, $H - $padB + 16, h(dayLabel($curve[$i]['day'] ?? ''))
        );
    }

    foreach ($series as $s) {
        $prev = null;
        for ($i = 0; $i < $n; $i++) {
            if (!isset($curve[$i][$s['key']])) { $prev = null; continue; }
            $v = (int) $curve[$i][$s['key']];
            $x = $padL + $dx * $i;
            $y = $padT + $ih - ($ih * $v / $max);
            $partial = ($curve[$i]['status'] ?? '') === 'partial';
            if ($prev !== null) {
                $svg .= sprintf('<line x1="%.1f" y1="%.1f" x2="%.1f" y2="%.1f" stroke="%s" stroke-width="2"%s/>',
                    $prev[0], $prev[1], $x, $y, $s['color'], ($partial || $prev[2]) ? ' stroke-dasharray="4 3"' : '');
            }
            $svg .= sprintf('<circle cx="%.1f" cy="%.1f" r="2.5" stroke="%s" fill="%s"><title>%s %s：%s%s</title></circle>',
                $x, $y, $s['color'], $partial ? '#fff' : $s['color'], h(dayFull($curve[$i]['day'])), h($s['name']), number_format($v), $partial ? '（当日未完结或采集不完整）' : '');
            $prev = array($x, $y, $partial);
        }
    }

    $svg .= '</svg>';

    $legend = '<div style="display:flex;gap:18px;font-size:12px;color:#555;margin-top:6px">';
    foreach ($series as $s) {
        $legend .= '<span><span style="display:inline-block;width:10px;height:10px;'
                 . 'border-radius:2px;background:' . $s['color'] . ';margin-right:5px"></span>'
                 . h($s['name']) . '</span>';
    }
    $legend .= '</div>';

    return $svg . $legend;
}
?>
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="robots" content="noindex, nofollow">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>c001apk_next 统计</title>
<style>
/* 折线图（2026-10-25）✓ 纯内联 SVG，零依赖 */
/* 折线图已改为与「装机量曲线」同款（无额外容器 ✗ 靠 <section> 的 .card 样式 ✓） */
/* 分支区块：标题 + 标签按钮同一行（2026-10-26） */
.h2row{display:flex;align-items:center;gap:12px;flex-wrap:wrap;margin-bottom:6px}
.h2row h2{margin:0}
/* 页面总标题 + 切换按钮同一行（2026-10-26 用户要求）*/
.titlerow{display:flex;align-items:center;gap:14px;flex-wrap:wrap}
.titlerow h1{margin:0}
/* 支线折叠菜单（2026-10-26）✓ 原生 <details> 不用 JS */
.branchmenu{position:relative;display:inline-block}
.branchmenu>summary{list-style:none;cursor:pointer;display:inline-flex;align-items:center;gap:5px;
  padding:3px 10px;border-radius:999px;border:1px solid #e5e7eb;background:#fff;
  color:#374151;font-size:12px;line-height:1.6;user-select:none}
.branchmenu>summary::-webkit-details-marker{display:none}
.branchmenu>summary::after{content:'▾';font-size:10px;opacity:.6;margin-left:2px}
.branchmenu[open]>summary{background:#f3f4f6}
.branchmenu>summary i{font-style:normal;font-size:11px;opacity:.6}
.branchlist{position:absolute;z-index:20;top:calc(100% + 6px);left:0;min-width:220px;
  background:#fff;border:1px solid #e5e7eb;border-radius:10px;box-shadow:0 8px 24px rgba(0,0,0,.08);
  padding:6px;display:flex;flex-direction:column;gap:2px;max-height:320px;overflow:auto}
.bitem{display:flex;justify-content:space-between;gap:12px;padding:5px 9px;border-radius:7px;
  color:#374151;text-decoration:none;font-size:12px}
a.bitem:hover{background:#f3f4f6}
.bitem.on{background:#111827;color:#fff;font-weight:600}
.bitem i{font-style:normal;font-size:11px;opacity:.65}
.tabs{display:flex;flex-wrap:wrap;gap:6px}
.tab{display:inline-flex;align-items:center;gap:5px;padding:3px 10px;border-radius:999px;
     border:1px solid #e5e7eb;background:#fff;color:#374151;text-decoration:none;font-size:12px;line-height:1.6}
a.tab:hover{background:#f3f4f6}
.tab.on{background:#111827;border-color:#111827;color:#fff;font-weight:600}
.tab i{font-style:normal;font-size:11px;opacity:.6}
.tab.on i{opacity:.8}
body{font:14px/1.6 -apple-system,"Segoe UI",Roboto,"Microsoft YaHei",sans-serif;margin:0;padding:20px;background:#f5f6f8;color:#222}
h1{font-size:18px;margin:0 0 4px}
.sub{color:#888;font-size:12px;margin-bottom:16px}
.cards{display:flex;flex-wrap:wrap;gap:12px;margin-bottom:20px}
.card{background:#fff;border-radius:10px;padding:14px 18px;min-width:118px;box-shadow:0 1px 3px rgba(0,0,0,.08)}
.card .v{font-size:22px;font-weight:600;color:#0b6bcb}
.card .k{font-size:12px;color:#888}
.card .online-note{font-size:11px;color:#888;margin-top:3px}
section{background:#fff;border-radius:10px;padding:14px 18px;margin-bottom:20px;box-shadow:0 1px 3px rgba(0,0,0,.08);overflow:auto}
h2{font-size:15px;margin:0 0 10px}
table{border-collapse:collapse;width:100%;font-size:13px}
th,td{padding:5px 8px;border-bottom:1px solid #eee;text-align:left;white-space:nowrap}
th{color:#888;font-weight:500}
td.ua{white-space:normal;word-break:break-all;color:#555;font-size:12px}
.two{display:flex;gap:20px;flex-wrap:wrap}
.two>div{flex:1 1 320px}
</style>
</head>
<body>
<?php
// ── 分页（标签式）──
//   all  = 全部（主线 + 下游）
//   main = 只主线
//   其它 = 某一个下游支线（值 = 签名前 12 位）
//   下游支线**按用户量降序**排列 ✓ 用户多的排前面 ✓
$__mainRows = array();
$__down = array();
foreach ($branches as $__b) {
    if ((string) ($__b['kind'] ?? 'downstream') === 'downstream') {
        $__down[] = $__b;
    } else {
        $__mainRows[] = $__b;
    }
}
usort($__down, function ($a, $b) {
    return (int) ($b['users'] ?? 0) <=> (int) ($a['users'] ?? 0);
});

if ($__tab === 'all') {
    // 全部：主线在前 ✓ 下游按用户量在后面 ✓
    $__rows = array_merge($__mainRows, $__down);
} elseif ($__tab === 'main') {
    $__rows = $__mainRows;
} else {
    $__rows = array();
    foreach ($__down as $__b) {
        if ((string) ($__b['short'] ?? '') === $__tab) {
            $__rows[] = $__b;
            break;
        }
    }
    if (!$__rows) {
        $__tab = 'all';
        $__rows = array_merge($__mainRows, $__down);
    }
}
$__totalUsers = array_sum(array_map(function ($b) { return (int) ($b['users'] ?? 0); }, $__rows));
// 顺手记一下各 tab 的条数（按钮上显示）
$__tabCount = array('all' => count($__mainRows) + count($__down), 'main' => count($__mainRows));
// ★ 2026-11-02 用户要求：主线 tab 的装机量 = **主线自己的**设备数 ✓
//   （原来用的是全局装机量 ✗ 所以看起来主线有 1,7xx 台 ✗ 那是所有分支加起来 ✗）
$__mainUsers = 0;
foreach ($__mainRows as $__b) {
    $__mainUsers += (int) ($__b['users'] ?? 0);
}

// ★ 2026-11-02 C：分支**互斥**后，加总就等于 access 日志里的去重设备数 ✓
//   用来和「装机量」对账 ✓（装机量走 data/ids 分片 ⇒ 另一本账 ✗ 口径不同 ✓）
$__branchSum = 0;
foreach ($branches as $__b) {
    $__branchSum += (int) ($__b['users'] ?? 0);
}
foreach ($__down as $__b) {
    $__tabCount[(string) ($__b['short'] ?? '')] = 1;
}

// ★ 2026-10-26 用户要求：「点击了支线，数据为什么不变化」
//   ⇒ 选中某个**支线**时，卡片和折线图都换成**该支线**的数据 ✓
//   装机量 / 今日新增 / 7 天内新增 来自 `data/ids/` 分片（**没有签名字段** ✗）
//   ⇒ 这三项**拆不出来** ⇒ 显示 `—` 并在卡片下注明 ✓
$__one = null;                       // 选中单个支线（或主线合并）时 = 一行数据
if ($__tab === 'main') {
    // 主线 = 官方所有签名之和（正常 1 条，多签时相加）
    $__one = array(
        'short' => '主线', 'users' => 0, 'active24' => 0, 'active7' => 0,
        'active30' => 0, 'play' => 0, 'hourly' => null, 'last' => 0, 'version' => '-',
    );
    $__hr = array();
    foreach ($__mainRows as $__b) {
        $__one['users']    += (int) ($__b['users'] ?? 0);
        $__one['active24'] += (int) ($__b['active24'] ?? 0);
        $__one['active7']  += (int) ($__b['active7'] ?? 0);
        $__one['active30'] += (int) ($__b['active30'] ?? 0);
        $__one['play']     += (int) ($__b['play'] ?? 0);
        foreach (($__b['hourly'] ?? array()) as $__h) {
            $__t = (int) ($__h['t'] ?? 0);
            if (!isset($__hr[$__t])) {
                $__hr[$__t] = array('dev' => 0, 'beat' => 0);
            }
            $__hr[$__t]['dev']  += (int) ($__h['dev'] ?? 0);
            $__hr[$__t]['beat'] += (int) ($__h['beat'] ?? 0);
        }
        if ((int) ($__b['last'] ?? 0) > (int) $__one['last']) {
            $__one['last'] = (int) $__b['last'];
            $__one['version'] = (string) ($__b['version'] ?? '-');
        }
    }
    if ($__hr) {
        ksort($__hr);
        $__series = array();
        foreach ($__hr as $__t => $__v) {
            $__series[] = array('t' => $__t, 'h' => date('H:00', $__t),
                                'dev' => $__v['dev'], 'beat' => $__v['beat']);
        }
        $__one['hourly'] = $__series;
    }
} elseif ($__tab !== 'all') {
    foreach ($__rows as $__b) {
        if ((string) ($__b['short'] ?? '') === $__tab) {
            $__one = $__b;
            break;
        }
    }
}
// 卡片/图表取值：选支线就用支线数据 ✓ 否则用全局 ✓
// ★ 2026-10-26 用户要求：「主线的数据保持完整，不拆，就从以前的数据往上加」
//   ⇒ **只有支线**显示 `—` ✗ 主线照样用全局的装机量 / 新增 ✓（不减 ✓ 就是旧的数 ✓）
$__isBranch   = $__one && $__tab !== 'main';       // 选的是「某个支线」
$__notSplit   = $__isBranch;                       // 只有支线拆不出来

// ★ 2026-10-26 用户要求：「支线的总装机量就是支线的装机量」
//   ⇒ 支线的时候，装机量 = **该支线的设备数** ✓（不再显示 — ✗）
//   主线照用全局 ✓（用户：「主线不拆，从以前的数据往上加」）
$__cInstalls  = ($__tab === 'main')
    ? $__mainUsers                                   // 主线：它自己的设备数 ✓
    : ($__isBranch ? (int) ($__one['users'] ?? 0) : $installs);

// Match the version table to the same scope as the installs card.
if ($hasVersionStats && $__tab !== 'all') {
    $appVers = array();
    foreach ($__rows as $__b) {
        foreach (($__b['app_vers'] ?? array()) as $version => $n) {
            $appVers[$version] = ($appVers[$version] ?? 0) + $n;
        }
    }
}
arsort($appVers);

// 主线卡片标题：写「主线」，别看成像支线 ✗
if ($__tab === 'main') {
    $__cLabel = '主线';
}
$__c24        = $__one ? (int) ($__one['active24'] ?? 0) : $active24;
$__c7         = $__one ? (int) ($__one['active7']  ?? 0) : $active7;
$__c30        = $__one ? (int) ($__one['active30'] ?? 0) : $active30;
$__cPlay      = $__one ? (int) ($__one['play'] ?? 0) : $playSeconds;
$__cUsers     = $__one ? (int) ($__one['users'] ?? 0) : null;    // 该支线的设备总数
$__cHourly    = $__one ? ($__one['hourly'] ?? array()) : ($S['beat_hourly'] ?? array());
$__cLabelShort = (string) ($__one['short'] ?? '');

// ★ 2026-11-02：所有地方显示分支名时，nosig ⇒ 「未上报签名」✓
if (!function_exists('bl_branch_name')) {
    function bl_branch_name($s)
    {
        return $s === 'nosig' ? '未上报签名' : $s;
    }
}
// ★ 2026-11-02：未上报签名不是"支线"✓ 单独叫名字 ✓
$__cLabel     = $__one
    ? ($__cLabelShort === 'nosig' ? '未上报签名' : ('支线 ' . $__cLabelShort))
    : '全部';
?>

<?php
// ★ 2026-10-26 用户要求：切换按钮放**页面总标题**右侧
//   （不是「分支」小标题 ✗）分：所有 / 主线 / 每个支线 ✓
//   支线顺序按用户量降序 ✓（$__down 已排好 ✓）
$__tabs = array(array('all', '所有', $__tabCount['all']));
if ($__mainRows) {
    $__tabs[] = array('main', '主线', $__tabCount['main']);
}
foreach ($__down as $__b) {
    $__short = (string) ($__b['short'] ?? '');
    // ★ 2026-11-02：没上报签名的这条分支，标签写人话 ✓ 不显示 "nosig" ✗
    $__label = ($__short === 'nosig') ? '未上报签名' : $__short;
    $__tabs[] = array($__short, $__label, (int) ($__b['users'] ?? 0));
}
?>
<div class="titlerow">
  <h1>c001apk_next 统计</h1>
  <div class="tabs">
  <?php
  // ★ 2026-10-26 用户要求：
  //   ① 新访客默认落在「所有」✓
  //   ② 「所有 / 主线」直接列出来 ✓
  //   ③ **支线收进折叠菜单** ✓ 点开再选（原生 <details> ✓ 不用 JS ✓）
  $__mainTabs = array();
  $__branchTabs = array();
  foreach ($__tabs as $__t) {
      if ($__t[0] === 'all' || $__t[0] === 'main') {
          $__mainTabs[] = $__t;
      } else {
          $__branchTabs[] = $__t;
      }
  }
  ?>
  <?php foreach ($__mainTabs as $__t): ?>
    <?php if ($__t[0] === $__tab): ?>
      <b class="tab on"><?= h($__t[1]) ?><i><?= number_format((int) $__t[2]) ?></i></b>
    <?php else: ?>
      <a class="tab" href="<?= h('?' . http_build_query(array_merge($_GET, array('tab' => $__t[0], 'page' => null)))) ?>"><?= h($__t[1]) ?><i><?= number_format((int) $__t[2]) ?></i></a>
    <?php endif; ?>
  <?php endforeach; ?>
  <?php if ($__branchTabs): ?>
    <?php
    // 当前选中的是不是某个支线 ⇒ 折叠菜单自动展开 ✓ 并把标题高亮 ✓
    $__curBranch = null;
    foreach ($__branchTabs as $__t) {
        if ($__t[0] === $__tab) {
            $__curBranch = $__t;
            break;
        }
    }
    ?>
    <details class="branchmenu"<?= $__curBranch ? ' open' : '' ?>>
      <summary>
        <?php if ($__curBranch): ?>
          <b>支线：<?= h($__curBranch[1]) ?>（<?= number_format((int) $__curBranch[2]) ?>）</b>
        <?php else: ?>
          支线 <i><?= count($__branchTabs) ?></i>
        <?php endif; ?>
      </summary>
      <div class="branchlist">
      <?php foreach ($__branchTabs as $__t): ?>
        <?php if ($__t[0] === $__tab): ?>
          <b class="bitem on"><?= h($__t[1]) ?><i><?= number_format((int) $__t[2]) ?></i></b>
        <?php else: ?>
          <a class="bitem" href="<?= h('?' . http_build_query(array_merge($_GET, array('tab' => $__t[0], 'page' => null)))) ?>"><?= h($__t[1]) ?><i><?= number_format((int) $__t[2]) ?></i></a>
        <?php endif; ?>
      <?php endforeach; ?>
      </div>
    </details>
  <?php endif; ?>
  </div>
</div>
<div class="sub">
    数据源：访问日志中合法 SSAID 去重（同一标识 60 天内有请求计入可观测装机量）·
    <?= $fromCache ? '缓存于 ' . h(date('Y-m-d H:i:s', $cacheTs)) : '刚刚重算' ?> ·
    页面生成于 <?= h(date('Y-m-d H:i:s')) ?>
</div>
<div class="muted" style="font-size:12px;margin-bottom:14px">
日志覆盖自 <?= h(dayFull((string) ($S['coverage']['from'] ?? ''))) ?> 起；此前的旧快照保留但不混入新口径曲线。
新增表示本日志覆盖期首见，不等于实际安装日期。7 / 30 天按含今天的自然日计，24 小时为滚动窗口。<br>
现存日志在 11 月 11 日中午至 13 日中午存在采集空档：12 日显示「缺数据」并断线，11 / 13 日观测值不完整。
当日未完结或疑似不完整的数据用空心点 / 虚线表示；缺失期间的数字不能视为真实零值，窗口统计为可观测下限。
</div>

<?php if ($__one): ?>
<div class="muted" style="font-size:12px;margin:0 0 10px">
正在看：<b><?= h(bl_branch_name((string) ($__one['short'] ?? ''))) ?></b>
（<?= number_format((int) ($__one['users'] ?? 0)) ?> 台 · 最后活跃 <?= (int) ($__one['last'] ?? 0) > 0 ? h(date('Y-m-d H:i', (int) $__one['last'])) : '-' ?> · <?= h((string) ($__one['version'] ?? '-')) ?>）
<?php if ($__isBranch): ?>
· 装机量取<b>该支线的设备数</b> ✓ 本页暂未按归属拆分新增指标，显示 <b>—</b>
<?php else: ?>
· 装机量 / 新增沿用<b>全局</b>数（主线就是你的包 ✓ 不需要拆 ✓）；活跃 / 时长是主线自己的 ✓
<?php endif; ?>
</div>
<?php endif; ?>
<?php
$__onlineScopeLabel = $__online['scope'] === 'all' ? '全部'
    : ($__online['scope'] === 'main' ? '主线'
        : ($__onlineTab === 'nosig' ? '未上报签名' : '支线 ' . substr($__onlineTab, 0, 12)));
?>
<div class="cards">
    <div class="card"><div class="v"><?= number_format((int) $__cInstalls) ?></div><div class="k"><?= $__isBranch ? '该支线装机量' : '总装机量' ?></div></div>
    <div class="card"><div class="v"><?= number_format((int) $__c24) ?></div><div class="k">24 小时内活跃</div></div>
    <div class="card"><div class="v"><?= $__notSplit ? '—' : number_format((int) $newToday) ?></div><div class="k">今日新增</div></div>
    <div class="card"><div class="v"><?= number_format((int) $__c7) ?></div><div class="k">7 天内活跃</div></div>
    <div class="card"><div class="v"><?= number_format((int) $__c30) ?></div><div class="k">30 天内活跃</div></div>
    <div class="card"><div class="v"><?= $__notSplit ? '—' : number_format((int) $new7) ?></div><div class="k">7 天内新增</div></div>
<!-- 心跳侧（2026-10-25 ✓）-->
<div class="card"><div class="v"><?= h($fmtDuration((int) $__cPlay)) ?></div><div class="k"><?= $__notSplit ? '该支线24h活跃时长' : '所有用户24h活跃时长' ?></div></div>
<div class="card"><div class="v"><?= $__isBranch ? '1' : number_format($branchCount) ?></div><div class="k"><?= $__isBranch ? '支线条数' : '分支数' ?></div></div>
</div>

<div class="cards">
    <div class="card" id="online-card" data-online-tab="<?= h($__onlineTab) ?>">
        <div role="status" aria-live="polite" aria-atomic="true">
            <div class="v" id="online-count"><?= $__online['available'] ? number_format($__online['online_count']) : '--' ?></div>
            <div class="k">当前在线（<?= h($__onlineScopeLabel) ?>）</div>
            <div class="online-note" id="online-state"><?= $__online['available'] ? '实时' : '实时数据暂不可用' ?></div>
        </div>
        <div class="online-note">仅新版心跳 · 实时 · 每5秒刷新</div>
    </div>
</div>

<section>
<h2>装机量曲线<?php if ($__isBranch): ?><span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（全局）</span><?php endif; ?></h2>
<?php if ($__isBranch): ?>
<div style="font-size:13px;color:#888;padding:16px 0">
  这一块是全局访问日志的逐日重放，<b>没有签名字段</b> ⇒ 拆不到单个支线 ✗<br>
  切回<b>所有</b>或<b>主线</b>就能看到完整曲线 ✓
</div>
<?php else: ?>
<?= render_curve_svg($curve) ?>
<?php endif; ?>
</section>

<section>
<h2>按天统计<?php if ($__isBranch): ?><span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（全局）</span><?php endif; ?></h2>
<?php if ($__isBranch): ?>
<div style="font-size:13px;color:#888;padding:16px 0">
  同样是全局访问日志的逐日重放，<b>没有签名字段</b> ⇒ 拆不到单个支线 ✗<br>
  切回<b>所有</b>或<b>主线</b>就能看到完整表格 ✓
</div>
<?php else: ?>
<table>
<tr><th>日期</th><th>总装机量</th><th>活跃</th><th>新增</th></tr>
<!-- 2026-10-25 心跳侧：这里保持原表格不动 ✓ 分支表单独一段（见下面）-->
<?php
$rows = $curve;
usort($rows, function ($a, $b) {
    return strcmp((string) ($b['day'] ?? ''), (string) ($a['day'] ?? ''));
});
foreach ($rows as $r):
?>
<tr>
    <td><?= h(dayFull($r['day'] ?? '')) ?></td>
    <td><?= isset($r['installs']) ? number_format((int) $r['installs']) : '缺数据' ?></td>
    <td><?= isset($r['active']) ? number_format((int) $r['active']) . (($r['status'] ?? '') === 'partial' ? '（不完整）' : '') : '缺数据' ?></td>
    <td><?= isset($r['new']) ? number_format((int) $r['new']) : '缺数据' ?></td>
</tr>
<?php endforeach; ?>
</table>
<?php endif; ?>
</section>

<div class="two">
<!-- ══ 下游分支（2026-10-25 ✓ 原名「活跃时长与分支」）══════════════════════════════════════ -->
<section>
<h2>过去 24 小时活跃趋势<span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（<?= h($__cLabel) ?>）</span></h2>
<?php
// 2026-10-25 用户要求：折线统计图，统计过去 24 小时每小时的心跳活跃分布
//   数据来自 beat_hourly（stat_scan() 按整点分桶 ✓ cron 每 30 分钟刷新 ✓）
echo render_hourly_chart(is_array($__cHourly) ? $__cHourly : array());
?>

<h2>分支<span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">合计（去重）<?= number_format($__branchSum) ?> 台</span></h2>
<p style="font-size:12px;color:#888;margin:-4px 0 10px 2px">
  分支按当前设备唯一归属统计，活跃、时长和小时图使用相同设备集合。<br>
  总装机量、7 / 30 天活跃与逐日曲线统一来自访问日志；不再用旧 ID 表封顶。<br>
  旧 ID 表去重后保留 <?= number_format($__idsInstalls ?? 0) ?> 条，仅作历史参考，不参与主指标。
</p>
<!--
    2026-10-25 用户要求：不展示活跃时长算法（防止被恶意利用）
    ⚠️ 这里**不要写公式** ✗ 注释在 view-source 里可见 ✗
    具体算法见本地文档「统计系统说明.md」✓ 不进仓库 ✓
-->

<?php if ($branches): ?>
<?php if (!$__mainRows): ?>
<div style="font-size:13px;color:#888;margin-bottom:10px">还没有主线签名数据</div>
<?php endif; ?>
<div class="muted" style="font-size:12px;margin:-4px 0 10px">
<?php if ($__tab === 'all'): ?>
  全部 <?= count($__rows) ?> 条（主线 <?= count($__mainRows) ?> + 下游 <?= count($__down) ?>）✓ 合计 <?= number_format($__totalUsers) ?> 台
<?php elseif ($__tab === 'main'): ?>
  主线 <?= count($__rows) ?> 条 ✓ 合计 <?= number_format($__totalUsers) ?> 台
<?php else: ?>
  单个支线 ✓ <?= number_format($__totalUsers) ?> 台
<?php endif; ?>
</div>
<table>
<tr><th>分支（签名前 12 位）</th><th>类型</th><th>用户数</th><th>最后活跃版本</th><th>最后活跃</th></tr>
<?php foreach ($__rows as $b): ?>
<tr>
<td><code><?= h(bl_branch_name((string) ($b['short'] ?? ''))) ?></code></td>
<td><?php
    // 2026-10-25 用户要求：官方叫「主线」用**绿色**，下游用**蓝色**
    //   （原来官方是蓝色、下游是红色 ⇒ 红色容易让人以为"有问题" ✗ 换成中性的蓝 ✓）
    $__k = (string) ($b['kind'] ?? 'downstream');
    if ($__k === 'main'): ?><b style="color:#16a34a">主线</b><?php
    elseif ($__k === 'test'): ?><b style="color:#16a34a">主线（测试）</b><?php
    else: ?><b style="color:#2563eb">下游</b><?php endif; ?></td>
<td><?= number_format((int) ($b['users'] ?? 0)) ?></td>
<td><?= h((string) ($b['version'] ?? '')) ?></td>
<td><?= (int) ($b['last'] ?? 0) > 0 ? h(date('Y-m-d H:i', (int) $b['last'])) : '-' ?></td>
</tr>
<?php endforeach; ?>
</table>
<?php else: ?>
<div style="font-size:13px;color:#888">还没有签名数据（老客户端不上报 ✗ 新版本才有 ✓）</div>
<?php endif; ?>
</section>

<section>
<h2>机型分布（Top 20）<?php if ($__isBranch): ?><span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（全局）</span><?php endif; ?></h2><?php if ($__isBranch): ?>
<div style="font-size:13px;color:#888;padding:16px 0">这一块是<b>全局口径</b>（不区分签名）⇒ 拆不到单个支线 ✗<br>切回<b>所有</b>或<b>主线</b>就能看到 ✓</div>
<?php else: ?>
<table>
<tr><th>机型</th><th>设备数</th></tr>
<?php $i = 0; foreach ($models as $name => $n): if (++$i > 20) break; ?>
<tr><td><?= h($name) ?></td><td><?= number_format((int) $n) ?></td></tr>
<?php endforeach; ?>
</table>
<?php endif; ?>
</section>

<section>
<h2>系统版本分布<?php if ($__isBranch): ?><span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（全局）</span><?php endif; ?></h2><?php if ($__isBranch): ?>
<div style="font-size:13px;color:#888;padding:16px 0">这一块是<b>全局口径</b>（不区分签名）⇒ 拆不到单个支线 ✗<br>切回<b>所有</b>或<b>主线</b>就能看到 ✓</div>
<?php else: ?>
<table>
<tr><th>系统</th><th>设备数</th></tr>
<?php $i = 0; foreach ($systems as $name => $n): if (++$i > 15) break; ?>
<tr><td><?= h($name) ?></td><td><?= number_format((int) $n) ?></td></tr>
<?php endforeach; ?>
</table>
<?php endif; ?>
</section>

<section id="app-versions">
<h2>客户端版本分布<span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（<?= h($__tab === 'main' ? '主线' : $__cLabel) ?>）</span></h2>
<?php if (!$hasVersionStats): ?>
<p class="sub">版本统计正在更新，请稍后刷新。</p>
<?php else: ?>
<p class="sub">与上方装机量使用同一批去重设备。每台设备按统计窗口内最近一次上报的版本计入；没有上报的归入「未知版本」。</p>
<table>
<thead><tr><th scope="col">版本</th><th scope="col">设备数</th></tr></thead>
<tbody>
<?php foreach ($appVers as $name => $n): ?>
<tr><td><?= h($name) ?></td><td><?= number_format((int) $n) ?></td></tr>
<?php endforeach; ?>
</tbody>
<tfoot><tr><th scope="row">合计</th><td><?= number_format(array_sum($appVers)) ?></td></tr></tfoot>
</table>
<?php endif; ?>
</section>

<section>
<h2>安装来源分布<?php if ($__isBranch): ?><span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（全局）</span><?php endif; ?></h2><?php if ($__isBranch): ?>
<div style="font-size:13px;color:#888;padding:16px 0">这一块是<b>全局口径</b>（不区分签名）⇒ 拆不到单个支线 ✗<br>切回<b>所有</b>或<b>主线</b>就能看到 ✓</div>
<?php else: ?>
<table>
<tr><th>安装来源</th><th>设备数</th></tr>
<?php $i = 0; foreach ($sources as $name => $n): if (++$i > 20) break; ?>
<tr><td><?= h($name) ?></td><td><?= number_format((int) $n) ?></td></tr>
<?php endforeach; ?>
</table>
<?php endif; ?>
</section>
</div>

<section>
<h2>最近 50 条<?php if ($__isBranch): ?><span style="font-size:12px;font-weight:400;color:#888;margin-left:8px">（全局）</span><?php endif; ?></h2><?php if ($__isBranch): ?>
<div style="font-size:13px;color:#888;padding:16px 0">这一块是<b>全局口径</b>（不区分签名）⇒ 拆不到单个支线 ✗<br>切回<b>所有</b>或<b>主线</b>就能看到 ✓</div>
<?php else: ?>
<table>
<tr><th>最后活跃</th><th>机型</th><th>系统</th><th>版本</th><th>安装来源</th><th>设备</th></tr>
<?php foreach ($recent as $r): ?>
<tr>
    <td><?= !empty($r['l']) ? h(date('Y-m-d H:i', (int) $r['l'])) : '-' ?></td>
    <td><?= h($r['m'] ?? '') ?></td>
    <td><?= h($r['s'] ?? '') ?></td>
    <td><?= h($r['v'] ?? '') ?></td>
    <td class="ua"><?= h($r['src'] ?? '') ?></td>
    <td title="已打码，完整标识不展示"><?= h(mask_id($r['uid'] ?? '')) ?></td>
</tr>
<?php endforeach; ?>
</table>
<?php endif; ?>
</section>
<script>
(function () {
    'use strict';
    const card = document.getElementById('online-card');
    if (!card || !window.fetch || !window.AbortController) return;
    const count = document.getElementById('online-count');
    const state = document.getElementById('online-state');
    const tab = card.getAttribute('data-online-tab') || 'all';
    let timer = null;
    let active = null;
    let nonce = 0;
    function stale() {
        // 保留最后一次读到的值；错误和不可用都不能显示成零。
        state.textContent = count.textContent === '--' ? '实时数据暂不可用' : '数据暂未更新（保留上次结果）';
    }
    function schedule() {
        if (!document.hidden && active === null && timer === null) {
            timer = window.setTimeout(poll, 5000);
        }
    }
    async function poll() {
        timer = null;
        if (document.hidden || active !== null) return;
        const controller = new AbortController();
        active = controller;
        const timeout = window.setTimeout(function () { controller.abort(); }, 10000);
        try {
            const url = new URL(window.location.href);
            url.hash = '';
            url.searchParams.set('format', 'online');
            url.searchParams.set('tab', tab);
            url.searchParams.set('_online', String(Date.now()) + '-' + String(++nonce));
            // 公开端点不需要管理员参数，也不把它重复发进轮询访问日志。
            url.searchParams.delete('key');
            const response = await fetch(url.toString(), {
                method: 'GET', cache: 'no-store', credentials: 'omit',
                referrerPolicy: 'no-referrer', signal: controller.signal
            });
            if (!response.ok) throw new Error('online unavailable');
            const data = await response.json();
            const scope = tab === 'all' ? 'all' : (tab === 'main' ? 'main' : 'branch');
            if (data.code !== 0 || data.available !== true || data.scope !== scope
                || !Number.isSafeInteger(data.online_count) || data.online_count < 0
                || !Number.isFinite(data.observed_at)) throw new Error('invalid online result');
            if (document.hidden || controller.signal.aborted) return;
            count.textContent = data.online_count.toLocaleString('en-US');
            state.textContent = '实时';
        } catch (error) {
            if (!document.hidden) stale();
        } finally {
            window.clearTimeout(timeout);
            if (active === controller) active = null;
            schedule();
        }
    }
    document.addEventListener('visibilitychange', function () {
        if (timer !== null) { window.clearTimeout(timer); timer = null; }
        if (document.hidden) {
            if (active !== null) active.abort();
        } else if (active === null) {
            poll();
        }
    });
    // 首屏数字由本次 PHP 请求读取；可见页面再每 5 秒更新，不发重叠请求。
    schedule();
}());
</script>
</body>
</html>
