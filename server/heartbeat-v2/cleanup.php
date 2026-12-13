<?php
/** Install beside heartbeat_session_lib.php; explicit CLI maintenance, dry run by default. */
declare(strict_types=1);
if (PHP_SAPI !== 'cli') {
    http_response_code(404);
    exit;
}
require_once __DIR__ . '/heartbeat_session_lib.php';
$args = array_slice($argv, 1);
if ($args !== array() && $args !== array('--delete')) {
    fwrite(STDERR, "Usage: php cleanup.php [--delete]\n");
    exit(2);
}
try {
    echo json_encode(hbs_cleanup(null, $args === array('--delete')), JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR) . "\n";
} catch (Throwable $error) {
    fwrite(STDERR, "Cleanup failed; check private storage and configuration.\n");
    exit(1);
}
