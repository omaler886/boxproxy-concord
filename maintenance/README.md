# Concord 维护约定

这是一份公开快照的定制分支，不是官方 APK 的源码还原。此目录不需要保存凭据或编译产物。

## 初次启用（仓库管理员）

1. 在 fork 的 Actions 页面启用工作流，把已审阅的 `concord` 设为默认分支并保护它。两份工作流都应在该分支中。定时任务只从默认分支调度；手动运行也请选择 `concord`，不从 PR 分支运行。
2. 在 Settings → Actions → General 允许工作流创建 PR（Allow GitHub Actions to create and approve pull requests）。组织策略及分支规则还须允许 `GITHUB_TOKEN` 向 `sync/concord-*` 写入并创建到 `concord` 的 PR。不需要批准或自动合并权限，也不要添加可写 PAT 绕过限制。若建 PR 被拒，可手动以日志中的审阅分支向本仓 `concord` 发起，或修正权限后重新调度。
3. 手动运行 **Review upstream changes** 验证流程。此后每天 02:23 UTC（北京时间 10:23）检查。调度可能延迟，长期不活跃的 fork 如已停用需重新启用。
4. **Concord ARM64 debug** 仅在 `concord` 推送或该分支手动调度时构建。在可信合并前人工审查所有源码、包装器和构建依赖。没有 `pull_request` / `pull_request_target` 或同步分支构建。

## 同步及回退

固定起点（本地两个原始 checkout 的 HEAD，初始分支均为 `main`）：

- Android：`https://github.com/boxproxy/com.box.app.git`，SHA-256 `88d940d49d5a9e4bc5583a25b8362c4b49bf0fcfe301b173bf42268608cd9ab8` → 仓库根目录。
- 控制器：`https://github.com/boxproxy/boxproxy.git`，SHA-1 `c68d3471a5fc01494e965e436d69fd8c395cf7a4` → `native-upstream/`。

`upstreams.json` 是已合入的游标。使用原生 Git 协商定制仓的对象格式；两个上游分别取到独立的裸仓，必须是各自游标的后代。按路径以旧上游、定制 HEAD、新上游做三方比较，改写为定制仓自身格式的对象。同步不检出、不构建也不执行上游文件。保留定制改动和文件模式；有重叠修改、删除与修改冲突、危险路径或上游重写历史时中止，不生成审阅分支。重命名按删除与新增处理。控制器内嵌 `.github/` 位于 `native-upstream/` 下，不作为根工作流执行。

无更新不推送。候选变化和游标放在同一个待审分支，仅普通推送。已有待审 PR 时先等人工处理；同一基线和候选内容不重复提交 PR，人工关闭后如需采纳请重新打开或另做人工 PR。发生冲突时，在新的人工分支逐一移植或排除两端对应变更，复核后才更新游标并提交人工 PR，不可只提升游标。回退时连同游标一起回退合并，关闭过期审阅。

## 调试构建

GitHub 托管 Ubuntu runner 使用 JDK 21、Android SDK 37、NDK 28.2.13676358、Rust 1.97.0。工作流从 `native-upstream/boxctl` 交叉编译并替换 runner 工作副本中的 ARM64 资源；运行 `:app:assembleBoxDebug`，检查 `com.boxproxy.box.concord` 和 `check_concord.py --apk … --controller …`。只上传验证后的调试 APK，保存 7 天；无发布、标签或正式签名。每个全新 runner 的调试签名可能不同。

Miuix 默认使用工作流的只读 Packages 权限。如无访问权限，在仓库 Actions Secrets 中成对配置 `MIUIX_USER` 与仅有目标包读取权限的 `MIUIX_TOKEN`；只传给可信 Gradle 步骤。不要把凭据写入项目。日志不上传；若构建失败，在可信本地环境检查依赖和 SDK。

## 离线检查

从仓库根目录执行 `python -B maintenance/test_sync.py -v`（Python 3.10+、支持 SHA-256 的 Git）。测试只写独立临时目录中的 Git 树，不提交、不推送、不联网。`bash -n maintenance/propose.sh` 仅检查语法，不要在开发机直接运行提案脚本。
