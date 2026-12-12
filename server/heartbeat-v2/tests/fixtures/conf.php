<?php
declare(strict_types=1);
date_default_timezone_set('Asia/Shanghai');
define('DATA_DIR', __DIR__ . '/private-data');
define('STATS_KEY', 'fixture-only-not-a-production-secret');
// Deliberate bootstrap side effect: each endpoint must remove this response cookie.
header('Set-Cookie: fixture_bootstrap_cookie=must_not_escape; Path=/');
