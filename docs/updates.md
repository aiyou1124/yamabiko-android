# 跟进 Yamabiko 正式版

[Android 工作流](../.github/workflows/android.yml) 从 [Yamabiko Releases](https://github.com/AFK-in-RL/yamabiko/releases) 取正式版，解析标签指向的完整提交，再编译这个提交的 `mobile` 包。Go 版本取自该提交的 `go.mod`，tsubasa 依赖由同一份 `go.mod` 和 `go.sum` 决定。比如 Yamabiko `v300.04` 对应 tsubasa Go 模块 `v1.300.4`。

## 选择构建方式

| 触发方式 | 结果 |
| --- | --- |
| 推送到 `main`，或提交 PR | 用最新正式版跑测试和构建，提供调试 APK |
| 每 6 小时的第 17 分钟（UTC） | 默认分支检查最新正式版。上游和 Android 源码组合已有发布记录时跳过。有签名密钥时自动发布 |
| Actions → Android → Run workflow | `version` 可选 `latest` 或指定正式版，如 `v300.04`。默认只构建。在默认分支勾选 `publish` 才会尝试发布 |

调试 APK 在运行详情页的 **Artifacts** 中，下载后解压安装 `app-debug.apk`。调试包名有 `.debug` 后缀，能与正式版共存。不同运行的调试签名可能不同。没有签名密钥时，定时检查会复用仍在 14 天保留期内的同一份调试产物。填好密钥后可立即手动运行并勾选 `publish`。

手动运行时还可勾选 `emulator`，调试包会额外包含 x86_64。工作流启动 Android 11 模拟器及上游自带的本地 `trialexit`，用 UDP 回显验证 Android 数据包处理、JNI 和 Go 隧道。该测试使用套接字代替系统 TUN。系统 VPN 授权、设备路由和真实服务器仍需另行验证。正式包仅包含 arm64-v8a。

## 配置正式签名

如果已经发布过正式 APK，请使用原签名密钥。首次发布可用 JDK 的 `keytool` 创建独立的 PKCS12 密钥库，例如在 PowerShell 中运行以下命令，按提示设置密码，妥善离线备份文件和密码。

```powershell
keytool -genkeypair -keystore "$HOME/yamabiko-release.p12" -storetype PKCS12 -alias yamabiko -keyalg RSA -keysize 3072 -validity 10000
```

在 GitHub 仓库 **Settings → Secrets and variables → Actions → New repository secret** 中配置以下四项。缺少其中一项就只会输出调试包。请勿提交密钥库、Base64 内容或密码到 Git。

| 名称 | 内容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 密钥库的单行 Base64 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_ALIAS` | 密钥别名，示例为 `yamabiko` |
| `ANDROID_KEY_PASSWORD` | 私钥密码，使用上述 PKCS12 命令时与密钥库密码相同 |

已登录 GitHub CLI 时，可在仓库目录用下面的 PowerShell 命令直接设置第一项，避免在终端显示密钥。

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME/yamabiko-release.p12")) | gh secret set ANDROID_KEYSTORE_BASE64
```

## 发布与排错

1. 在 Actions 中启用工作流，确保仓库策略允许发布任务写入仓库内容。手动运行 `latest` 并勾选 `publish`。构建任务只读，不接收签名密钥。签名任务使用独立运行器，只下载本次构建的未签名 APK，核对包名、版本号、ARM64 架构和对齐后签名。
2. 在 Releases 下载正式 APK 和 `SHA256SUMS`。每次发布使用 `100000 + github.run_number` 作为 Android 的 `versionCode`，例如 `android-v300.04-100001`。本地首版可用 `100000`。旧运行无法覆盖更高版本，需重新启动一次工作流。切换仓库或更换工作流导致计数重置时，先调整基数。
3. 发布说明记录了上游与 Android 的完整提交。请保留说明末尾的 HTML 注释，工作流据此去重。手动指定标签发布的版本不会主动标记为 Latest。回退核心后如需恢复自动跟进，请确认新版本使用更高的版本号。
4. 上游更换许可证或声明、校验和不符、移动端接口不兼容或测试失败时，工作流会停止。先查失败的步骤，核对变化后再更新适配代码和声明。自动跟进会信任上游新版本的代码，构建通过也不能替代真机连接测试。

## 本地检查

在仓库根目录运行以下命令。第一条只查询版本和提交。第二条运行离线单测。第三条需先将上游目标提交检出到对应目录并安装匹配的 Go 工具链。

```sh
python3 scripts/resolve_upstream.py latest
python3 -m unittest discover -s scripts -v
python3 scripts/check_upstream.py .upstream/yamabiko
```
