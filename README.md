# c001apk_next

所属fake coolapk下的项目
一位17岁高中生的业余项目

[![装机量](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dinstalls%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php) [![24小时活跃](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dactive24%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php) [![今日新增](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dnew%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php) [![7天内活跃](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dactive7%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php)<br>
[![30天内活跃](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dactive30%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php) [![7天内新增](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dnew7%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php) [![所有用户24h活跃时长](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dplaytime%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php) [![活跃分支数](https://img.shields.io/endpoint?url=https%3A%2F%2Fservice.houlangs.cn%2Fc001apk%2Fstats.php%3Fformat%3Djson%26metric%3Dbranches%26v%3D20261025d)](https://service.houlangs.cn/c001apk/stats.php)

## 致谢

- [**People-11**](https://github.com/People-11) —— 取号算法（对 `libdu.so` 的逆向分析）参考了他的研究成果，感谢他的分享

- 感谢 [**xx572959496**](https://github.com/xx572959496) 提供的 [**PR #28**](https://github.com/kongwufang/c001apk_next/pull/28)，修复了页面顶栏与状态栏背景色不一致，以及个人主页封面展开、收起时的顶栏和状态栏图标配色问题。

- 感谢 [**14896FKR**](https://github.com/14896FKR) 提供的 [**PR #30**](https://github.com/kongwufang/c001apk_next/pull/30)，修复了从消息进入帖子后下拉刷新导致评论回复重复显示的问题。

## 下载 / 更新

最新正式版：**[release-latest](https://github.com/kongwufang/c001apk_next/releases/tag/release-latest)**（正式版与测试版共用同一 versionCode，可互相覆盖安装）

App 内「设置 → 关于」可检查更新：更新检查走自建接口，支持多线路下载。

上面的数据来自[自建统计页](https://service.houlangs.cn/c001apk/stats.php)，30 分钟刷新一次。

统计按**匿名设备标识**计，与账号无关：

## 关于本项目 / Origin

本项目基于上游两个开源项目改编，沿用 **GNU Affero General Public License v3.0 (AGPL-3.0)** 发布，详见 [`LICENSE.md`](./LICENSE.md)。

代码主干血统（lineage）：

```
bggRGjQaUbCoE/c001apk-flutter  (Flutter 重写，已归档)
        │
        ▼
RzdPai/c001apk                (Kotlin 重写，本项目代码主线)
        │
        ▼
kongwufang/c001apk  ──fork──>  kongwufang/c001apk_next  (本仓库)
```

- 上游 Kotlin 主线：[RzdPai/c001apk](https://github.com/RzdPai/c001apk)
- 上游 Flutter 重写（已归档）：[bggRGjQaUbCoE/c001apk-flutter](https://github.com/bggRGjQaUbCoE/c001apk-flutter)

如上游更新，本项目会视情况进行同步（rebase/merge）。所有上游版权与许可声明均完整保留在 `LICENSE.md`。

---

Token/LoginUtil from: [CoolbbsYou](https://github.com/WaitFme/CoolbbsYou)

