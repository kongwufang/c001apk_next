<?php
declare(strict_types=1);
require_once __DIR__ . '/conf.php';
function stat_ip_key($ip)
{
    return substr(hash('sha256', STATS_KEY . '|ip|' . trim((string) $ip)), 0, 24);
}
function stat_touch($uid, $ipKey, $attr)
{
    if (!is_dir(DATA_DIR)) {
        mkdir(DATA_DIR, 0700, true);
    }
    $GLOBALS['hbs_test_touches'][] = array('uid' => $uid, 'ip_key' => $ipKey, 'attr' => $attr);
    $path = DATA_DIR . '/fixture-stat.log';
    $rows = is_file($path) ? json_decode((string) file_get_contents($path), true) : array();
    $rows = is_array($rows) ? $rows : array();
    $status = isset($rows[$uid]) ? 'known' : 'added';
    $row = $rows[$uid] ?? array('f' => time());
    $row['l'] = time();
    $row['m'] = $attr['model'];
    $row['s'] = $attr['system'];
    $row['v'] = $attr['version'];
    $row['src'] = $attr['source'];
    if (preg_match('/^[a-f0-9]{16}$/D', $attr['ss']) && trim($attr['ss'], '0') !== '') {
        $row['ss'] = $attr['ss'];
    }
    $rows[$uid] = $row;
    file_put_contents($path, json_encode($rows, JSON_THROW_ON_ERROR), LOCK_EX);
    return $status;
}
