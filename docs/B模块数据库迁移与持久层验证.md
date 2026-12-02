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
