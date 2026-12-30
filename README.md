
# Nexio Next
## 特性

- 本地优先：课表等数据保存在设备本地，可选 WebDAV 同步。
- 自研「今日」时间轴 / 周视图 / 课程表，支持手指拖拽调课、桌面小组件、课前提醒。
- 液态玻璃 / 柔光玻璃外观（基于 NexioUI 0.1.12、SoftGlass 0.1.10），支持深浅主题与多项外观自定义。
- 校园生活：本机个人版本内置并锁定 **湖北第二师范学院** 本地校园功能包（统一认证自动登录、电费查询、自动同步教务课表），不提供云端功能包目录。
- 自建云端：分享口令、应用内反馈 / 开发进度、AI 教务脚本上传均接入 ZenithLiteAura 自建云端；匿名安装 / 每日活跃统计仅在同意隐私政策后上报，设备标识由服务端 SHA-256 散列，不保存明文；无广告、无第三方商业统计。

## 下载与更新

- GitHub Releases：<https://github.com/ZenithLiteAura/Nexio-Next/releases>
- Gitee 仓库：<https://gitee.com/ZenithLiteAura/nexio-next>
- 应用内「检查更新」只从上述两个仓库读取 Releases（GitHub / Gitee 可在设置里选择）。
- 当前发布版本：**Nexio Next 2.0.5**（versionCode 225，arm64-v8a）。

## 构建

- 需要 JDK 21+、Android SDK 37、Android NDK、Rust 工具链（用于 `native/nexio-native`）。
- 使用 Gradle Wrapper：`./gradlew :androidApp:assembleRelease`（Windows：`gradlew.bat :androidApp:assembleRelease`）。
- NexioUI 与 SoftGlass 为独立开源库；本仓库不含任何签名密钥、签名口令或访问密钥。

## 许可与致谢

- 本项目沿用 **GNU Affero General Public License v3.0（AGPL-3.0）**，协议全文见 [LICENSE](LICENSE)。
- 原 Nexio 项目：Nexio Next 基于其修改，特此鸣谢。
- 开源组件：Jetpack Compose、Kotlin、NexioUI、SoftGlass、OkHttp、Shizuku、warehouse 等，详见应用内「关于 → 特别致谢」。

## 作者

ZenithLiteAura

**由 ZenithLiteAura 维护的独立衍生版课程表应用（Android）。**

Nexio Next 基于原 Nexio 项目修改而来，感谢原 Nexio 项目及所有开源贡献者。本仓库是独立的 Nexio Next 源码与发布仓库，不是原项目官方仓库。
