# appconfig — App 第一方接口地址 bootstrap

App 只硬编码 `https://akarin.app/service/c001apk/appconfig/`；每次进程启动会拉取这份配置：

- 先同步读取上次成功落盘的配置，随后后台刷新；
- 拉取/校验失败保留旧配置；
- 成功则整体替换全部接口地址，下一次请求立即生效。

`endpoints.json` 是实际下发的 URL 表（9 个值，全部必须是 HTTPS、不能带 userinfo 或 fragment）：

| key | 用途 |
|---|---|
| `update` | 手动检查更新（stable + org） |
| `antoupdate` | 自动更新元数据 |
| `emojipack` | 表情包清单 |
| `notice` | 侧栏公告 |
| `userverify` | 用户认证表 |
| `reliablelink` | 可信链接白名单 |
| `report` | 数字联盟 ID 轮换上报 |
| `heartbeat` | 心跳注册入口 |
| `stats` | 关于页装机统计 WebView |

当前值全部是 `service.houlangs.cn`（更快更稳定）；bootstrap 域名是 `akarin.app`（海外域名用于安全入口）。
修改 `endpoints.json` 后下一次 App 冷启动自动生效，无需发版。

`index.php` 只是原样输出这份 JSON，并设置 `Cache-Control: no-store`。
