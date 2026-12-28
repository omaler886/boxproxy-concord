# BoxProxy Concord · 非官方实验分支

[Android 上游](https://github.com/boxproxy/com.box.app) ｜ [原生控制器上游](https://github.com/boxproxy/boxproxy) ｜ [官方发行渠道](https://github.com/boxproxy/boxproxy-releases)

本分支从公开的 Android 和 Rust 两个源码仓库开发。官方发行仓库的标签 `26.12.25.94c95d0` 是兼容性参考，**不是**这两份源码的版本号。不能把本分支当成该 APK 的完整重编译版。上游 APK 不是此分支的更新包。

## 核心身份

| 界面选择 | 控制器 ID | 程序位置（相对运行目录） | 独立工作目录 |
|---|---|---|---|
| Meow | `meow` | `bin/meow` | `meow/` |
| Concord 普通版 | `concord` | `bin/concord` | `concord/` |
| Concord Smart | `concord-smart` | `bin/concord-smart` | `concord-smart/` |

程序和运行缓存不共用，同一时间只运行一个接管系统网络的实例。不要以改名覆盖 Meow 或 Mihomo 的方式安装。两个 Concord 版本都需要支持 Android Root TUN 和受管模式的 ARM64 可执行程序，本仓库不提供用户订阅、密钥或可直接使用的节点。版本字符串应包含 `-root`；只有 HTTP 代理功能的普通 CLI 不能代替 Root TUN 构建。Smart 专属策略不能假定在普通版可用。

## 核验步骤

1. 确认设备为受控测试机，备份官方 App 和配置，并退出其他代理的接管。即使包名不同，系统的网络规则仍然共用。不要卸载官方 App 来解决签名冲突。
2. 在目标版本对应的工作目录使用独立配置，先检查目标程序版本，再执行 `-t -d <目录> -f <生成配置>`。正式启动去掉 `-t`。配置须检查控制器生成的最终结果，不能只检查导入的原文件。
3. 外管 TUN 应关闭 `auto-route`、`auto-redirect`、`strict-route` 和 `auto-detect-interface`，确认 TUN 名称与路由目标一致。使用双栈时同时检查真实 IPv6 出口；不要把合成的 AAAA 地址当作出口验证。
4. 在隔离设备实测两种版本的启停、切换、重载、错误配置、关闭后残留，以及既有核心的配置和文件是否保持原样。用非敏感测试流量分别检查 IPv4、IPv6，TCP/UDP 53、STUN 和浏览器 DNS/WebRTC。
5. 断开代理节点、强制终止测试核心以及切换网络时另行验收。一次成功访问或配置预检不能证明持续断流保护。不得把历史独立测试脚本的策略表和流量标记直接叠加到 BoxProxy 上。

## 安装与切换

应用名 Box Concord，独立包名 `com.boxproxy.box.concord`。不替换官方应用。先停用其他接管实例，再到代理设置选择 Concord，选择普通版或 Smart，分别导入来源可信的 ARM64 程序与对应 YAML。若使用压缩包，先解压再选择其中的可执行文件。结构校验不验证发布者身份。Meow 在公开基线中缺失，本分支提供独立入口而非复制发行版实现。

开启自动配置同步后，DNS 劫持选项以 App 为准；若想接收 UDP 和 TCP 的 53 端口，两项都要启用，劫持模式不能设成禁用。代理端还要支持 UDP；本分支没有新增永久的物理出口封锁。

## TUN 启动后退出（外置内核调用器）

设置 → TUN 启动后退出，默认开启。保留原 Material、MIUIX 界面与多内核管理。首页启动或重启必须同时满足以下条件才自动关闭界面：boxctl 成功、确认进程运行、TUN 模式、通知和 Wi-Fi 网络联动都关闭。若需要常驻通知或 Wi-Fi 自动启停，保留原选项即可。系统可能缓存界面进程。

在基础代理配置中选 Concord 和普通版或 Smart，再选择完整 YAML。APK 不携带内核。点击「下载或导入」选择本地程序，或明确确认从 omaler886/concord-android-cli 的 android-latest / smart-latest 下载独立程序。下载时核对同一发布渠道的 SHA256SUMS 和 ARM64 ELF 格式（不是独立签名），成功后替换对应 bin 文件，不自动启动。缺失时启动只提示路径。原 boxctl 负责加载配置和设置路由，非额外启动器，不要叠加其他代理的接管。退出界面不是关闭代理，重新打开应用可停止。卸载或需要直连前，先确认停用。

打包：按下文编译同源 ARM64 boxctl。在本仓库根目录执行 `python stage_launcher.py <ARM64控制器> <仓库外的新目录>`，在新目录运行 `gradle :app:testBoxDebugUnitTest :app:assembleBoxRelease`。构建不需要内核。

普通版与 Smart 均开放 TUN、TProxy、Redirect、Mixed、Enhance；仅 TUN 可选启动后退出。发布前执行 `python check_concord.py --apk <最终包> --controller <同源控制器>`，并以非 root 用户在 Linux 执行 `python3 verify_modes.py <最终包> <Android sysroot> <外部普通版程序> <外部Smart程序>`。后者需要 QEMU 和 PyYAML，仅做配置预检和规则演练。未签名包不可安装。

## 构建与验证

先按 [构建流程](.github/workflows/build.yml) 交叉编译本仓原生控制器并装入应用资产，再打包。仅运行上游 Gradle 命令会打包旧控制器，不能作为定制版使用。定时任务见[上游维护说明](maintenance/README.md)。

以普通用户运行 `python3 smoke_concord.py <本机构建的控制器>` 验证两版配置隔离、DNS 开关与原始输入未被覆盖；验证 Android 构建时可追加 `--qemu-sysroot <Android运行库根目录>`。仅在临时数据库内测试，不操作设备。

## 本地检查

`python check_concord.py` 检查两端源码的核心 ID 清单。`python check_concord.py --apk <调试包> --controller <本次构建的ARM64控制器>` 额外验证包内控制器字节一致、ELF 架构和两个核心标识。静态检查不能替代真机测试。

## 更新与回退

默认分支为定制分支 `concord`；上游变更走单独的待审分支。先核对变更、构建和回归结果，再合并，不要直接重置定制分支。若合入后回归，请在修复分支上回退相关合并并重新构建。Android 和原生代码各自保留上游许可。
