# B 模块数据库迁移与持久层验证

阶段三交付 C2/C3 的 Flyway 草案和 JDBC 仓储。正式迁移为 V008、V009、V011，编号待 D 登记。V008 依赖 C 的 `animal_type`，V011 依赖 C 的 `animal`。A 的 V001～V005 继续照常使用。

## 迁移接入

| 文件 | 建表与约束 |
|---|---|
| [V008__clue_review_and_follow.sql](../db/migration/V008__clue_review_and_follow.sql) | 线索、审核历史、关注。含 `clue_follow(clue_id,user_id)` 复合主键、账户和动物类型外键、公开/候选/历史索引。 |
| [V009__rescue_task_and_participant.sql](../db/migration/V009__rescue_task_and_participant.sql) | 任务、报名、进度、任务与动物关联。两个可空生成列限制未结任务和活动报名，历史终态保留。 |
| [V011__task_animal_animal_fk.sql](../db/migration/V011__task_animal_animal_fk.sql) | C 档案迁移之后增加动物端外键。正式执行前确认 `task_animal` 没有孤儿引用。 |

`backend/src/test/resources/db/b-migration-fixtures/` 中 V007、V010 **仅用于本地外键验证**。BMigrationIT 显式加载该目录，生产默认位置仍为 `classpath:db/migration`。E 的 V006 并非 B 依赖，独立验证允许相应的编号空缺。合入共享环境前需要 D 登记最终顺序并由 C 提供正式前置迁移。暂定脚本改号后同步验证说明和测试的预期版本。生产启动需等正式前置迁移就绪。

旧版 `RescueStore`、其 Java 调用方和两个旧 SQL 草稿保留在 `tests/b/legacy`，仅由原独立测试工程引用。主工程只编译新的分域仓储。本阶段未接入 C2/C3 控制器和 workflow。

## 仓储事务约定

- 业务入口开始事务。仓储的锁定、创建和更新要求已有事务。批量锁方法按主键或复合键逐条锁定。配额计数需要相应账户或任务锁，跨包顺序由业务调用方遵守。
- 线索、任务和报名更新匹配对象 ID、预期版本和前态，成功后版本加一。零行时根据现行记录返回 `VERSION_CONFLICT` 或 `STATE_CONFLICT`，供 A 公共异常处理器映射为 HTTP 409。
- 仅将指定的 MySQL 1062 唯一索引冲突转换为 `CLUE_HAS_OPEN_TASK` 或 `ACTIVE_PARTICIPATION_EXISTS`。其他主键冲突、外键、检查约束和连接错误照常抛给外层。
- 提醒标记以当前待认领状态、24 小时边界及空提醒标记为条件，跳过已处理对象。任务锁、审计及事件由后续业务事务统一编排。
- 持久化以 UTC 转换 Instant 和 DATETIME(6)。公开查询只读取公开投影，关键词仅搜索批准公开摘要。HTTP 层负责把对象编号格式化为字符串。

## 复跑

在专用 MySQL 8.0.46 实例上创建两个空库，名称均以 `sar_b_` 开头，字符集为 utf8mb4。为独立测试账号授予这两个库的权限。将 `SAR_B_MYSQL_EMPTY_URL`、`SAR_B_MYSQL_UPGRADE_URL` 设置为两个不同的 JDBC URL，建议连接参数 `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8`。账号和密码通过 `SAR_B_MYSQL_USER`、`SAR_B_MYSQL_PASSWORD` 提供。

```powershell
Set-Location backend
.\mvnw.cmd test
.\mvnw.cmd -Pmysql-it '-Dit.test=BMigrationIT' verify
```

复跑时使用新的两个空库。完整应用集成测试在正式 C 迁移和业务入口接入后运行。

## 2026-12-02 本地验证结果

`SELECT VERSION()` 返回 `8.0.46`，实例默认引擎为 InnoDB、默认字符集为 utf8mb4，JDBC 会话使用 UTC。两个独立库的 `flyway_schema_history` 均记录 `001, 002, 003, 004, 005, 007, 008, 009, 010, 011`，共 10 行且 `success=1`。V007、V010 是本地外键夹具。空库路径一次迁至 V011。升级路径先到 V005 并写入账户，升级后原账户仍在。两库的 Flyway validate 均通过，再执行 migrate 均无待执行脚本。

| 实测项目 | 结果 |
|---|---|
| `./mvnw.cmd test` | 6 项通过，0 失败、0 错误、0 跳过。 |
| `./mvnw.cmd -Pmysql-it '-Dit.test=BMigrationIT' verify` | 7 项真实库用例通过，0 失败、0 错误、0 跳过。同次执行基础测试 6 项。 |
| `./mvnw.cmd -f ../tests/b/pom.xml test` | 旧草稿迁移位置后的独立 H2 回归 8 项通过，0 失败、0 错误、0 跳过。 |
| `python scripts/check_plan.py` | 资料校验通过，覆盖 40 条需求、21 项验收、10 项质量目标、23 项任务及基线哈希和链接。 |
| `SHOW CREATE TABLE` | 核对七张 B 表均为 InnoDB、utf8mb4。时间列为 DATETIME(6)，线索、任务和报名的版本列均为 BIGINT NOT NULL DEFAULT 0。 |
| clue / clue_review / clue_follow | 核对线索公开、候选、上报者、主线索和审核历史索引，关注的联合主键及两端外键存在。 |
| rescue_task / participant | 两个 STORED 生成列及唯一索引存在。并发插入同一主线索只有一项未结任务成功。COMPLETED、CANCELLED 释放任务槽位，WITHDRAWN、EXITED 释放报名槽位，重新报名可保留原历史。 |
| task_progress / task_animal | 核对历史索引、结果和收件人快照、任务动物联合主键、按动物索引及两端外键。不存在的动物编号触发 FK 错误。 |
| 仓储冲突与查询 | 验证过期版本及状态不符导致的零行更新，验证事务回滚、公开脱敏查询、同区域 24 小时候选和待认领提醒边界。 |
| 迁移和构建边界 | V001～V005 与 `origin/main` 一致。生产 JAR 含三份 B 迁移，测试夹具和旧版 `RescueStore` 均未打包。 |

单测和集成测试报告分别生成于 `backend/target/surefire-reports` 与 `backend/target/failsafe-reports`。本轮真实库验证覆盖建表、仓储和数据库唯一性。正式实现的 100 并发认领、跨模块 workflow、审计/outbox 和三角色页面联调尚未运行。

## 阶段四后端联调

阶段三记录保留其当时的验证范围。阶段四已用主 Spring Boot 工程的真实会话、对象权限、回执、审计、outbox 和 JDBC 替代旧草稿与独立 H2 测试工程。仍需使用测试资源中的 V007、V010 夹具搭起本地结构。生产运行依赖正式 C 迁移。C 的动物及附件接口由 `CRescuePort` 承接，生产容器中没有实现 Bean 时，相应 HTTP 写入或下载入口返回 503。

完整 Maven 集成测试需要三个独立的空库，库名均以 `sar_b_` 开头。其中两个库仍用上文的 `SAR_B_MYSQL_EMPTY_URL` 和 `SAR_B_MYSQL_UPGRADE_URL` 供迁移测试使用。第三个库连接配置使用 `SAR_DB_URL`、`SAR_DB_USER`、`SAR_DB_PASSWORD`。三个 JDBC URL 均设 UTC 会话参数。仅在本地测试命令的进程环境中设置以下变量。

```powershell
$env:SPRING_FLYWAY_LOCATIONS = 'classpath:db/migration,classpath:db/b-migration-fixtures'
$env:SAR_OUTBOX_ENABLED = 'false'
$env:SAR_RESCUE_REMINDER_ENABLED = 'false'
Set-Location backend
.\mvnw.cmd test
.\mvnw.cmd -Pmysql-it verify
```

`BBackendIT` 使用可控时钟和局部 C 测试端口。测试覆盖真实会话与 CSRF、线索公开投影、请求回执与版本冲突、100 路任务认领、暂停资格竞争、协作确认与撤回竞争、转派旧键、验收轮次、跨包撤回和合并、提醒边界、审计和 outbox 故障回滚。`BMissingCareIT` 启动没有 C 服务 Bean 的上下文并核对 HTTP 503 与数据回滚。正式 C 档案、附件和 E 通知消费仍需联合验证。

阶段四最终执行结果为基础测试 6 项、真实 MySQL 集成测试 50 项，均通过，0 失败、0 错误、0 跳过。50 项中含 B 后端 10 项、缺少 C 服务测试 1 项、B 迁移 7 项和既有基础集成 32 项。100 路认领由同一启动闸门同时发起，任务只有一名负责人成功，负责人已有三项未结时也无法领取第四项。

测试实例为 MySQL 8.0.46、InnoDB、utf8mb4。应用测试库与两个迁移测试库成功到达 V011。已检查 `backend/target/sar.jar` 中的 workflow、后台任务、对象策略和控制器类，生产包中未发现旧仓储、旧适配桩或测试夹具。

## 阶段五交付清单

| 交付 | 文件或入口 |
|---|---|
| 实际 API 与会话 | `frontend/src/api/clue.ts`、`rescue.ts`、`bCommands.ts`，复用公共请求、会话和版本命令。对象编号以字符串传输。写请求失败时保留原键和原请求体，409 刷新记录并保留可复制的提交内容。 |
| 普通用户 | `#/clue`、`#/clue/report`、`#/clue/mine`。含公开浏览、关注、上报、补充、撤回和终止申请。定位失败会把焦点移回文字地点。 |
| 有效志愿者 | `#/rescue`、`#/rescue/:taskId`。覆盖任务分组、认领、协作、执行时间线、结果提交。 |
| 救助管理员 | `#/clue/review`、`#/rescue/manage`、`#/rescue/:taskId`。覆盖审核、候选与合并、关闭和重新组织、指派、转派、验收、取消和优先级。 |
| 附件接入 | `AttachmentPicker.vue` 验证图片类型和 1～6 张上报照片，预留 C 的上传适配器。未接入正式上传服务时可关联已有附件编号。`AttachmentDownload.vue` 每次通过对象接口重新授权，根据 `attachmentId` 和同源 `downloadPath` 下载。 |
| 验收 | `frontend/src/api/bCommands.test.ts`、`frontend/e2e/b-rescue.spec.ts`、`backend/src/test/java/cn/edu/sar/BE2EServer.java`、`backend/target/sar.jar`。 |

运行环境为 Windows、Node.js 24.22.3、npm 11.6.2、Java 17 和 MySQL 8.0.46。Playwright 使用 Chromium 内核，在 1366×900 和 390×844 两个视口上测试。B 的端到端场景分别在真实 Spring Boot、会话和 MySQL 环境验证主流程，C 缺失的动物类型与附件绑定通过独立测试夹具提供。测试在上报已成功落库后模拟 503，断言原请求原样重试且仅有一条线索。另通过另一会话先更新真实任务以制造 409，断言最新状态和进度刷新、原结果草稿保留。长文本及可见表单控件的位置纳入宽度检查。

### 浏览器验收复跑

先从仓库根目录执行 `./scripts/build.ps1`。在本地 MySQL 上另建一个 `sar_b_` 开头的空库，设置 `SAR_DB_URL`、`SAR_DB_USER`、`SAR_DB_PASSWORD`。通过 `SAR_BOOTSTRAP_ADMIN_ACCOUNT` 和 `SAR_BOOTSTRAP_ADMIN_PASSWORD` 为测试库创建管理员。可在仓库根目录以测试入口加载统一 JAR，`$bootTest` 为 Maven 本地仓库中的 `spring-boot-test-3.5.16.jar` 绝对路径。

```powershell
$env:SAR_PORT = '38190'
$testClasses = (Resolve-Path backend/target/test-classes).Path
java "-Dloader.path=$testClasses,$bootTest" '-Dloader.main=cn.edu.sar.BE2EServer' -cp backend/target/sar.jar org.springframework.boot.loader.launch.PropertiesLauncher
```

在另一个终端设置 `SAR_E2E_URL=http://127.0.0.1:38190`、`SAR_E2E_ADMIN_ACCOUNT` 和 `SAR_E2E_ADMIN_PASSWORD`。B 测试夹具中的 `SAR_E2E_B_TYPE_ID` 为 `1`，`SAR_E2E_B_ATTACHMENT_ID` 为 `71`。设置后进入 `frontend` 执行 `npm run test:e2e`。如使用本机 Chromium 浏览器，可通过 `SAR_BROWSER_EXECUTABLE` 指定可执行文件。Java 测试入口和 C 测试夹具均通过外部测试类路径加载，仅用于独立库。

### 2026-12-02 最终验收记录

| 命令 | 实际结果 |
|---|---|
| `npm test` | 14 项通过，含 B 专项 5 项。 |
| `npm run build` | 类型检查及 Vite 生产构建通过。 |
| `npm run test:e2e` | 20 项通过，1366×900 和 390×844 各 10 项，其中 B 主链路在每个视口各 1 项。 |
| `./scripts/build.ps1` 和 `./scripts/build.ps1 -WithMysqlTests` | 均成功生成统一 `sar.jar`。最终 JAR 中的 30 个静态文件与 Vue 构建目录和浏览器运行用 JAR 逐字节一致，包内无夹具和旧桩。 |
| `./mvnw.cmd -Pmysql-it verify` | 在真实 MySQL 8.0.46 上通过 50 项集成测试。最终统一构建再次通过同一套集成测试，0 失败、0 错误、0 跳过。 |
| `python scripts/check_plan.py` | 通过 40 条需求、21 项验收、10 项质量目标、23 项任务及基线哈希和链接的资料检查。 |

最终 E2E 库有两条已关闭线索和两条已完成任务，Flyway 10 条测试迁移均成功，到 V011。宽度检查和人工截图检查通过。上报重试、结果冲突、结案各有手机及桌面截图，保留在本地工作区 `../.work/b-stage5-evidence`（相对仓库根目录）。

### 待联合验收

| 成员 | 待联调事项 |
|---|---|
| A | 评审业务路由注册、角色入口和公共客户端接线，确认正式会话与路由使用一致。 |
| C | 提供真实动物类别、档案、附件绑定和下载授权，接入上传适配器，并复测跨对象附件授权及验收关联。 |
| D | 确认 V008、V009、V011 的正式编号和前置顺序，使用 C/E 正式迁移复跑空库安装及从 V005 升级。 |
| E | 接入 B 的通知事件、审核接收人，并验证取消快照、提醒去重及消息跳转重新授权。 |
