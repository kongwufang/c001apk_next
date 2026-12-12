<?php
declare(strict_types=1);
function cdn_client_ip()
{
    $ali = trim((string) ($_SERVER['HTTP_ALI_REAL_CLIENT_IP'] ?? ''));
    if (filter_var($ali, FILTER_VALIDATE_IP)) {
        return $ali;
    }
    $values = explode(',', (string) ($_SERVER['HTTP_X_FORWARDED_FOR'] ?? ''));
    for ($i = count($values) - 1; $i >= 0; --$i) {
        $ip = trim($values[$i]);
        if (filter_var($ip, FILTER_VALIDATE_IP)) {
            return $ip;
        }
    }
    $ip = (string) ($_SERVER['REMOTE_ADDR'] ?? '');
    return filter_var($ip, FILTER_VALIDATE_IP) ? $ip : '';
}
