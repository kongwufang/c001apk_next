<?php
/** Canonical skinny heartbeat. Device identity is recovered from the verified requestid session. */
declare(strict_types=1);
require_once dirname(__DIR__) . '/heartbeat_session_lib.php';
hbs_serve('beat');
