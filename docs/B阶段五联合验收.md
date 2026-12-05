# B 阶段五联合验收

## 复跑环境

使用 MySQL 8.0.46、InnoDB、utf8mb4 与 UTC JDBC 会话。分别为全套 IT、空库迁移、从 V005 升级和浏览器流程创建专用空库。后端测试读取 SAR_DB_URL、SAR_DB_USER、SAR_DB_PASSWORD、SAR_B_MYSQL_EMPTY_URL、SAR_B_MYSQL_UPGRADE_URL、SAR_B_MYSQL_USER、SAR_B_MYSQL_PASSWORD。B 迁移测试要求两个专用迁移库为空，名称以 sar_b_ 开头。Flyway 使用 classpath:db/migration，预期版本为 001～009、011、012。启动 E2E 应用时使用浏览器专用库和独立附件目录，设置 SAR_BOOTSTRAP_ADMIN_ACCOUNT、SAR_BOOTSTRAP_ADMIN_PASSWORD。Playwright 通过 SAR_E2E_URL、SAR_E2E_ADMIN_ACCOUNT、SAR_E2E_ADMIN_PASSWORD 连接应用。运行时从 C 服务读取 CAT 编号并上传 PNG。

## 给 E 的联调清单

A 的 OutboxService 只认领已注册类型。PR #7 的 VisitReminderHandler 注册 VISIT_REMINDER。下列两类救助事件已由 B 写出，等待 E 注册 OutboxHandler。objectType 均为 TASK，objectId 是任务的十进制字符串。payload 是 Map<String,String>。taskId 取自信封 objectId。

| eventType | 稳定 eventKey | payload 示例 | 消费约定 |
|---|---|---|---|
| TASK_UNCLAIMED | B:TASK:{taskId}:UNCLAIMED | `{"auditId":"31","status":"OPEN","version":"0"}` | OPEN 满 24 小时登记一次。E 读取当前救助管理员名单，逐人发“任务 #… 已超过 24 小时无人认领”。版本为写事件时的任务版本。 |
| TASK_CANCELLED | B:TASK:{taskId}:CANCELLED | `{"auditId":"45","status":"CANCELLED","version":"4","progressId":"19"}` | progressId 指向本次 CANCELLED 历史。B 在清理前保存负责人和 PENDING/ACTIVE 报名人的去重快照。建议 B 提供只读 Java 查询，将 taskId 与 progressId 一并核验后返回接收人。E 复核账户并发送简短通知。 |

E 在消费事务中使用 MessageService.deliver(eventKey, recipientId, summary)，数据库按 (recipient_id,event_key) 去重。验收覆盖重投一次仅一条消息、两个收件人各收到一条、取消后报名清理仍可投递，以及打开历史链接时重新授权。事件和摘要均不得含原图、精确地点或私有进度正文。

### 统计查询

现有入口为 GET /api/v1/reports/summary 与 GET /api/v1/reports/export。参数为 from、to（ISO 日期，含最后一天）、dimension、region。E 的扩展接口为 StatisticsService.MetricsSource.dimension() 与 summary(LocalDate from, LocalDate to, String region)，后者返回 List<Row>，每行包含 dimension、key、value。当前 B 的 CLUE/TASK 维度尚未注册，请 E 与 B 确认以下口径后接入。

| 推荐维度 | 推荐指标 | B 数据口径 |
|---|---|---|
| CLUE | REPORTED、按 outcome 分组的 CLOSED | clue.created_at 统计上报，clue.closed_at 统计结案。按 clue.region 过滤。 |
| TASK | ACCEPTED、RESCUED、CANCELLED | 已通过验收的任务按完成时刻计。救助成功还要求 result_kind=RESCUED。取消按 CANCELLED 历史的 created_at 计一次。任务区域取关联线索的 region。 |

待拍板项包括 B 报告日期按 Asia/Shanghai 换算 UTC 半开区间、区域授权来自服务端，以及页面与 CSV 复用同一查询。E 当前 FOLLOWUP 默认按 UTC 解释日期。接入测试应包含午夜边界、零行、取消、未找到动物及导出一致性。共享库发布前请 D 核对迁移登记并确认历史中是否出现试验性 V007/V010。曾使用夹具的测试库应另建库重跑，已上线库需单独核对校验和及升级方案。

## 2026-12-04 本地实测

| 操作 | 结果 |
|---|---|
| Git 现场 | 分支 feat/0007-0018-cross-module，PR #9 本地合并提交 707dc6d。已核对无未决冲突或 Git 锁。 |
| MySQL 环境 | SELECT VERSION() 为 8.0.46，默认引擎 InnoDB，数据库字符集 utf8mb4。集成库、空库迁移、升级迁移和 E2E 各用独立测试库。 |
| 后端 ./mvnw.cmd test | 26 项通过，0 失败、0 错误、0 跳过。使用测试进程已安装的 Mockito Java agent。 |
| 后端 ./mvnw.cmd -Pmysql-it verify | 65 项集成测试通过，0 失败、0 错误、0 跳过。BBackendIT 10 项包括 100 并发认领仅 1 人成功、3 个未结任务配额拦住第 4 个、真实 C 校验下的任务验收关联。BMigrationIT 7 项核对约束，同时验证空库安装、从 V005 升级和账户数据保留。 |
| 前端 npm test | 14 项通过。 |
| 前端 npm run build | 类型检查与 Vite 构建通过。 |
| 前端 npm run test:e2e | 20 项通过，1366×900 与 390×844 各 10 项。每个视口均用真实 C API 上传 PNG，管理员下载内容逐字节匹配，无关志愿者下载返回 403。救助主链路从上报完成至结案，真实 HTTP 409 后刷新数据并保留草稿。提交回执丢失通过浏览器模拟 503，服务端提交与幂等重放均为实际行为。 |
| scripts/build.ps1 | 统一构建成功。最终 JAR 的 52 个静态资源、298 个业务 class 和 11 个正式迁移均与 E2E 启动包逐字节一致。正式包已核对包含 C 适配器。 |
| python scripts/check_plan.py | 40 条需求、21 条验收、10 个质量目标、23 项任务及基线哈希和链接通过。 |

每条迁移路径均到 V012，实际版本为 001、002、003、004、005、006、007、008、009、011、012。V010 为空号。浏览器库最终有 2 条 CLOSED 线索、2 条 COMPLETED 任务及 2 条已绑定 PNG 记录。Playwright 在两个视口各保留上报重试、409 提示和结案截图，共 6 张。

最终产物 `backend/target/sar.jar` 的 SHA-256 为 `fc8c1606faa500e7ff3deb56dd69f221775cdee63c70d7e60278a14d855b9f6e`。

### 待推送与通知

- B 的收尾改动保存在本地集成工作树，待提交与推送。
- C 评审真实适配器的动物访问条件及附件历史权限。A 复核共享路由和权限边界。
- D 确认共享环境的 V008、V009、V011 登记与执行顺序。空库与 V005 升级路径已在本地验证。
- E 认领本报告列出的两个消费者和 CLUE/TASK 统计，并与 B 复核取消快照查询和授权。

## 公开字段评审修复

SAR-SYS-0009 与 TC-02。审核操作在同一事务持久化批准集合。公开列表和详情按该集合返回字段。区域、物种编号、状态筛选及时间排序也受批准范围约束。只批准摘要时接口数据只含 `publicSummary`，列表卡片不生成详情链接。需要从公开列表点击查看详情时，审核同时批准 `clueId`。保留已知详情 URL 的正常访问和关注行为。

V013 新增 `clue.public_fields`，已发布的历史线索保留必然经过审核的摘要，其余历史字段的批准范围无法还原，因此迁移后继续隐藏。原 V008/V009/V011 未修改。验证期间使用独立测试库，应用到共享库前请 D 协调 V006/V012 与 V013 的执行顺序。

B 独立评审分支基于 C 的 PR #8。运行依赖 C 的 V007、动物可见性、照护交接检查和附件接口。D、E 的实现由各自 PR 提交，现有集成分支用于联合复测。GitHub 的共享工作流当前仅对指向 main 的 PR 触发，待 A 为堆叠 PR 开启检查，或等 C 进入 main 后将 B 的 PR 改为指向 main。BMigrationIT 的两个独立空库仍须配置 SAR_B_MYSQL_* 才会运行。

本轮回归记录。独立评审分支通过 26 项后端单测、50 项 MySQL 8.0.46 集成测试、14 项前端测试、前端构建、20 项 Playwright 测试（1366px 与 390px 各 10 项）及资料检查。联合分支通过 65 项 MySQL 集成测试。仅摘要用例对两个 HTTP 响应执行精确字段校验。升级库覆盖 V013 对历史记录只保留摘要字段，独立分支由 V011 升级，联合分支由 V012 升级。

## C 最新实现联调与死亡关联回归

同步 C 提交 `d9b3f33` 后，保留 C 的附件父对象授权入口和当前发布版本的公开副本校验。B 通过同一扩展接口提供线索审核及任务进度附件授权。CARE 责任由 C 的真实提供者接入。CARE 自动配置测试只核对 CARE 提供者，允许 A 的测试上下文接入其他模块的真实提供者。

C 确认死亡时写入 `death_confirmed=TRUE` 并清除 `death_pending`。B 的事务内校验在动物行锁与访问授权之后拒绝确认死亡的档案，返回 409 `ANIMAL_DEATH_CONFIRMED`。新测试先完成一笔有效关联，再走 C 的真实报告和核实。随后用 B HTTP 接口提交第二项任务，验证未归档且已确认死亡的动物无法新增关联，任务状态和结果记录未变，已完成任务仍可查询原关联编号。

独立评审分支在 MySQL 8.0.46 上通过 36 项后端单测、54 项集成测试。B 集成测试含 11 项，新增死亡联动回归通过。联合分支通过 69 项 MySQL 集成测试。前端单测 14 项、生产构建、资料校验和独立分支双视口浏览器测试均通过。
