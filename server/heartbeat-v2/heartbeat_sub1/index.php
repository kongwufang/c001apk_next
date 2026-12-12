<?php
/** Skinny generic heartbeat URL. May be hosted at any configured HTTPS origin. */
declare(strict_types=1);
require_once dirname(__DIR__) . '/heartbeat_session_lib.php';
hbs_serve('beat');
