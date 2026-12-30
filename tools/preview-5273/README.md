# 5273 单机教学演示

本目录保留 Windows 本地演示环境的 PostgreSQL 快照、备份和旧切分绑定修复功能。两个 Java 文件单独编译，默认 Maven 打包不会加载演示过滤器。常规开发与正式、教学分侧部署继续使用[仓库说明](../../README.md)。

## 已有演示环境升级

需要 JDK 21 或更高版本、Node 22 和原演示环境的 PostgreSQL 16。使用原 Windows 账号，确认已保留最近的完整备份。脚本从当前用户的 %LOCALAPPDATA%\NJU-Legal-5273 读取 pg、pgdata 和用当前账号保护的 pg.secret。数据库仅监听本机 55473。不要同时配置 FORMAL_DB_* 或 TEACHING_DB_*。

在仓库根目录的 PowerShell 中执行以下命令。

~~~powershell
.\mvnw.cmd -DskipTests package
npm.cmd --prefix frontend ci
.\tools\preview-5273\Build.ps1
~~~

构建成功后，在原环境中保存编辑并关闭原有前后端，避免沿用占用相同端口的旧进程。双击本目录的「启动系统.cmd」，再访问 [系统首页](http://127.0.0.1:5273/#/platform)。前端使用 preview5273 模式连接 18088。修改 Java 源码后重新打包、构建，使用「重启后端.cmd」切换。

## 数据保护

数据库中的 preview_state 表按 main 和 check 分区各保留最近 20 次提交。每次写入后更新 runtime/backups 下的最新快照和当日副本。服务运行时每天 00:05 另执行一次备份，日期副本保留 30 天。未保存到服务器的编辑无法恢复。

快照包含账号密码哈希、任务、文书原文、切分、标注、练习、作答及反馈。压缩文件没有加密，请将备份另存到受限的加密目录。禁止把 runtime、凭据、测试账号或备份提交到仓库。

普通启动找不到快照会停止。仅在已确认目标分区为空时，可用 Start-Backend.ps1 -Initialize -Snapshot 指定受信任的完整 .json.gz 文件。加 -Check 使用独立的 check 分区和端口 18089。旧网页导出的部分备份不能替代完整快照。脚本不会创建数据库、重置已有分区或从 GitHub 下载数据。

旧版已放行但没有命题绑定的工作项可由维护者在独立副本中通过 JVM 参数 -Dpreview.repairBinding 指定工作项编号。只有尚无命题草稿、校验通过且各人提交的切分内容和边界一致时才允许修复，成功后记录审计。常规启动不执行修复。
