<?php
// App 唯一硬编码的 bootstrap 配置入口。
// 可经 https://akarin.app/service/c001apk/appconfig/（镜像）或 service.houlangs.cn 访问。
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
