<?php
// App 唯一硬编码的 bootstrap 配置入口。
// 线上入口：https://service.houlangs.cn/c001apk/appconfig/（akarin.app/service 镜像仍可用）。
// 只返回第一方接口地址；不要在这里放任何密钥。
declare(strict_types=1);

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store, max-age=0');
header('X-Content-Type-Options: nosniff');

$body = @file_get_contents(__DIR__ . '/endpoints.json');
if ($body === false) {
    http_response_code(500);
    echo '{"code":500,"message":"endpoint config missing"}';
    return;
}
echo $body;
