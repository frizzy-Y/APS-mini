# APS-mini 机加工排程工作台

try for mini aps

本工程依据《机加工轻量排程 WorkBuddy 实施需求书》记录的演示流程重新实现。前端采用 Vue 3 和 Vite，后端采用 Java 17、Spring Boot、Maven 和 MyBatis-Plus，PostgreSQL 保存工作区和排程版本，OR-Tools CP-SAT 在后端本地运行。排程、比较和发布均可独立于大模型使用。

## Windows 本机启动

项目使用 Git 管理源码、启动脚本和操作手册。查看或记录修改的方法见文末「版本记录」。

双击项目根目录的 **启动排程.cmd**。首次启动需要联网下载缺少的开发工具和依赖，并编译前后端。浏览器地址为 <http://127.0.0.1:8766/>。工具保存在项目的 `.tools`，运行日志和数据库保存在 `.local`。脚本默认创建独立的 PostgreSQL 集群，在本机端口 55437 上运行，使用该私有集群初始化时生成的 `postgres` 数据库。数据库口令仅用于本机开发，保存在 `.local/db.password`。

如需使用已有 PostgreSQL，请先创建空数据库并给应用账号建表权限，然后在同一 PowerShell 窗口设置环境变量。已有服务器模式会使用下列连接启动。

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:5432/aps_workbench'
$env:SPRING_DATASOURCE_USERNAME = 'aps'
$env:SPRING_DATASOURCE_PASSWORD = (Get-Credential -UserName aps -Message 'PostgreSQL').GetNetworkCredential().Password
.\scripts\start.ps1
```

执行 `.\scripts\stop.ps1` 可停止本项目的本地服务，并保留数据库。修改源码后可停止服务，再运行 `.\scripts\start.ps1 -Rebuild`。后端日志在 `.local/spring.log` 和 `.local/spring.err.log`。

## 在 IDEA 中运行当前源码（Windows）

1. 用 IDEA 打开含有根 `pom.xml` 的项目目录。在窗口顶部的运行配置下拉框选择 **APS 本地开发**，点击旁边的绿色三角 ▶。
2. 在底部 **运行** 窗口查看构建和启动日志。看到 `Started ApsApplication` 后打开 <http://127.0.0.1:8767/>。进入「工单排程」即可查看开发库的工单。
3. 点击 **运行** 窗口中的红色方块 ■ 结束开发服务。保存 Java 或 Vue 修改后，再点 ▶ 重新构建和运行。开发数据保存在 PostgreSQL 的 `aps_dev` 模式中，下次启动仍可使用。

同一个入口也可以在 IDEA 的 PowerShell 终端从项目根目录运行，用 Ctrl+C 停止：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\scripts\run-dev.ps1
```

开发版与 8766 端口的演示版共用本机 PostgreSQL 进程，各自使用独立的业务表。结束开发服务后数据库继续运行。

### 单独启动 Vue 前端

在 IDEA 启动 **APS 本地开发** 后，新开一个终端，从项目根目录运行：

```powershell
.\frontend\start-local.cmd
```

打开 <http://127.0.0.1:5173/>。这个页面从 8767 的开发后端读取工单。编辑并保存 `frontend/src` 中的 Vue 文件，浏览器会自动更新。在启动前端的终端按 Ctrl+C 可结束 Vite，后端仍由 IDEA 控制。

### 查看本地 PostgreSQL 业务表

首次运行时，`scripts/start-postgres.ps1` 会准备便携 PostgreSQL、初始化数据目录并启动数据库。开发后端连接成功后执行 `backend/src/main/resources/schema.sql`。工单表是 `aps_dev.aps_work_order`，设备表是 `aps_dev.aps_machine`，产品工序表是 `aps_dev.aps_product_step`。

在 IDEA 的 **数据库 → + → 数据源 → PostgreSQL** 中填写主机 `127.0.0.1`、端口 `55437`、数据库 `postgres` 和用户 `aps_local`。密码取自本机 `.local/db.password`。测试连接后，在 **Schemas（模式）** 勾选 `aps_dev`，展开 **Tables（表）** 即可查看数据。

如果使用命令行，在项目根目录运行 `.\scripts\db-console.cmd`。它使用 `.tools/pg-client/bin/psql.exe` 或 PATH 中的 `psql.exe`，自动连接上述开发区。如果在另一台机器上需要安装 psql，可以从 PostgreSQL 的 [Windows 下载页](https://www.postgresql.org/download/windows/) 获取客户端。

在 `postgres=>` 或 `postgres=#` 提示符下输入 `\dt` 查看表，输入 `\q` 退出。下面这条查询可核对工单的件数与交期：

```sql
SELECT id, quantity, due_date FROM aps_dev.aps_work_order ORDER BY id;
```

## 第一次试排

1. 打开工作台，确认开始日期为 2026-11-25。示例工单 WO-001 为 5 件传动轴，整单工时 2 小时，交期 2026-11-26。
2. 试算当前工单。车削占 60%，两台车床平分，5 件按整数拆给 CK6140 和 CK6150。铣削占 40%，由 X5032 完成。
3. 检查日计划。11 月 25 日应出现下面三条任务。工序必须按顺序完成，页面使用天作为展示单位。

| 工序 | 设备 | 件数 | 工时 |
| --- | --- | ---: | ---: |
| 车削 | CK6140 | 3 | 0.72 h |
| 车削 | CK6150 | 2 | 0.48 h |
| 铣削 | X5032 | 5 | 0.80 h |

4. 将这个候选方案发布为基线。要试验设备故障，可在输入中把 CK6140 在 11 月 25 日的可用工时全部扣减，再次试算。检查车削和后续铣削日期、交期与基线的差异后决定是否发布。
5. 刷新页面查看版本记录。试算保存候选版本，发布会切换当前生效版本。已经被后续编辑或其他发布操作取代的候选需要重新试算。

## 数据流和扩展

- 勾选希望纳入试算的新工单。已发布的工单会一并重算，保留它们对设备产能的需求。累计完成数按工单、工序登记，尚未完成的件数参与重排。每次发布形成一份完整计划，旧版本可回查。
- 订单按优先级、交期、工单号依次派工。每道厂内工序先按配比分配整数件，再由 OR-Tools CP-SAT 把工时放入最早的可用设备时段。外协根据分到的件数匹配供应商档位，按工厂工作日推算返回日期。
- 工作区保存设备、外协供应商、工作日历、产品工艺、工单、停机和累计完工反馈。工艺模板可被工单自己的工艺路线覆盖。交期、资源分配比例、可用工时和工作日历共同决定结果。
- `GET /api/workspace` 读取当前输入与修订号。`PUT /api/workspace` 保存修改。`POST /api/plans` 接收修订号和输入快照并试算。`GET /api/plans` 和 `GET /api/plans/{id}` 读取历史和明细。`POST /api/plans/{id}/publish` 发布指定候选。
- `GET /api/erp/orders` 读取内置 ERP 工单，`GET /api/mes/events` 提供设备故障和累计完工样例。`GET /api/agent/providers` 返回预留的 DeepSeek、Kimi 提供商及 API Key 认证方式。真实 ERP、MES 和模型服务需要后续配置对接。
- 智能体后续可将“周三车床停机一天，看看哪些单会延期”等自然语言转成工作区变更草稿，调用既有试算接口，依据版本差异生成解释。建议保留人工发布动作，并把模型 Key 的录入、加密保存和调用放在服务端。本版无须录入模型 Key。

## 开发和测试

有 Java 17、Maven、Node.js 22.16+ 和 PostgreSQL 的开发环境，可分别启动前后端。

Maven 仅打包构建主机使用的 OR-Tools 原生库，支持 Windows x64，以及 Linux 和 macOS 的 x64、ARM64。切换部署平台时请在相应平台重新构建。

```shell
cd backend
mvn test
mvn spring-boot:run
```

```shell
cd frontend
npm install
npm run dev
```

Vite 将 `/api` 请求转发到本机 8766 端口。后端会在连接的 PostgreSQL 数据库中初始化专用表和示例数据。数据库集成测试接受 `APS_TEST_DATABASE_URL`、`APS_TEST_DATABASE_USERNAME`、`APS_TEST_DATABASE_PASSWORD`，在隔离的临时 schema 中执行，要求测试账号能创建 schema。

使用本项目的便携 PostgreSQL 做集成测试时，先在项目根目录运行 `.\scripts\start-postgres.ps1 -TestDatabase`，再在同一 PowerShell 窗口执行 Maven 测试。脚本会设置这些环境变量。项目路径含中文时，脚本会在当前用户 TEMP 目录建立英文路径别名，数据库文件存放在项目的 `.local/pgdata`。

## 对照演示验收

后端已用实际 PostgreSQL 17 和 Windows 版 OR-Tools 验证。Maven 通过 14 项测试，其中 11 项覆盖排程规则，另外 3 项覆盖演示数据、API 与数据库事务、旧工作区拆表升级。下面按需求编号列出复核位置和已核实的结果。

另在隔离数据库中以 Edge 浏览器验证了从 ERP 导入并勾选工单、试算、检查日负荷与甘特、发布、导入 MES 样例、重排并比较版本的流程。样例中 CK6140 首日负荷为 9%，剩余 7.28 小时。主演示库只预留了 WO-001 的候选 V1，供计划员自行审核。

| 验收项 | 如何复核 |
| --- | --- |
| AC-01 入口、持久化 | 通过浏览器进入工作台。在版本记录打开已发布方案并刷新，服务端按 PostgreSQL 中的版本号返回同一快照。企业微信工作台的实际入口留待现场配置。 |
| AC-02 设备 | 设备支持日工作时长、能力和启停。带正配比的资源被停用时，试算指出所属工单和工序。 |
| AC-03 工艺、AC-06 配比 | 工艺按模板次序执行。工序占比和同一工序各资源配比分开校验。工单覆盖保存在工单快照；其余工单使用原模板。 |
| AC-04 外协、AC-05 日历 | 测试覆盖外协工作日、后道开工、缺协商周期、调班休息和设备停机。热处理供应商的样例档位可在外协资料查看。 |
| AC-07 工单池 | 从 ERP 示例池勾选工单导入，再勾选本次参与试算的单据。数据库测试验证暂缓的新单留在输入快照，当前结果仅包含参加本次排程的工单。 |
| AC-08 试算、AC-09 拆分 | 已从打包后的服务复算 WO-001，得到上表的三条记录。自动测试另覆盖跨日整数件、设备占用和优先级。 |
| AC-10 设备计划、AC-11 订单甘特图 | 在同一版本打开设备日计划和订单甘特图，按工单、设备或日期核对任务。两处共用持久化的求解结果。 |
| AC-12 审核 | 试算工作副本，在版本比较中核对调整，再发布。数据库测试覆盖重复提交、已过期版本拒绝发布和旧版可回查。 |
| AC-13 异常与重排 | 在 WO-001 基线上给 CK6140 登记 11 月 25 日损失 8 小时。已实测 CK6150 仍在 25 日完成，CK6140 与后续 X5032 移至 26 日，交期当天完工。另有测试覆盖累计反馈倒退和重复停机事件。 |

本地程序采用计划员单角色。现场联调需要 ERP/MES 的接口地址、认证方式、工单和事件字段映射，以及企业微信应用配置。当前报工精度为工单、工序累计件数，如要追踪每台机的单次报工还需对接现场任务标识。

## 版本记录

在项目目录打开终端。每完成一项修改，先查看差异，再提交一次。提交说明写清具体的业务变化，之后可按时间、文件或提交说明回查。

```powershell
git status --short
git diff
git add -p
git diff --cached
git commit -m "调整车削工序的设备配比校验"
git log --oneline --decorate -10
```

`git add -p` 用于选择已跟踪文本文件的改动。新增文件或更新 Word、PDF 时，用 `git add -- "文件路径"` 指定要提交的文件。如果 Git 提示缺少作者身份，可在此仓库运行 `git config --local user.name "你的姓名"` 和 `git config --local user.email "你的提交邮箱"`。

本项目的初始快照标记为 `baseline-2026-12-05`。可用 `git diff --stat baseline-2026-12-05 HEAD` 查看此后各文件的累计改动，用 `git log --follow -- "文件路径"` 查看某个文件的提交记录。工单、报工和排程发布记录保存在 PostgreSQL，通过工作台的“方案版本”查看业务计划历史。

本地提交后，运行 `git push origin main` 可把版本记录同步到 [GitHub 项目仓库](https://github.com/frizzy-Y/APS-mini)。
