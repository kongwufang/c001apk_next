<?php
/** Isolated copy only: never include the production configuration or mutate real logs. */
$source = file_get_contents(__DIR__ . '/stat_lib.php');
if (!preg_match('/function stat_heartbeat_seconds\(.*?\n\}/s', $source, $match)) { throw new RuntimeException('missing helper'); }
eval($match[0]);
$cases = array(
    array(array('hb_protocol' => 2, 'iv' => 0), 30, 0),
    array(array('hb_protocol' => 2, 'iv' => 1), 30, 1),
    array(array('hb_protocol' => 2, 'iv' => 86400), 30, 86400),
    array(array('hb_protocol' => 2, 'iv' => 172800), 30, 172800),
    array(array('iv' => 0), 30, 30),
    array(array('iv' => 1), 30, 30),
    array(array('iv' => 60), 30, 60),
    array(array('iv' => 172800), 30, 30),
    array(array('hb_protocol' => 2, 'iv' => -1), 30, 30),
);
foreach ($cases as $case) {
    if (stat_heartbeat_seconds($case[0], $case[1]) !== $case[2]) { throw new RuntimeException('interval compatibility mismatch'); }
}
echo "PASS 9 v2/legacy heartbeat statistics interval cases\n";
