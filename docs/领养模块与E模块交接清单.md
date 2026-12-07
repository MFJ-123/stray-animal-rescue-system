# 领养模块（D）与退养回访模块（E）交接清单

本文档用于 D 与 E 对接，列出双方需要提供的方法、事务约定和联调步骤。
对应评审意见"申请资格检查、交接后三次回访仍依赖 E，需用真实服务跑通"。

## 〇、先看这段：背景与请求

- **背景**：领养交接完成后，E 要为新领养建立第 7、30、90 天的三次回访；申请人被人工限制时，D 的提交、审核、交接都要拒绝。
- **D 需要 E 做两件事**：
  1. 提供"申请人是否被限制"的查询或校验方法（目前 `CreditService` 只有 `decide` / `reviewDecision`，没有对外查询）；
  2. 确认 `VisitService.createVisits(adoptionId, effectiveAt, reviewerId)` 能在 D 的外层事务里执行，并对同一 adoptionId 幂等。
- **D 给 E 的**：实现 E 定义的 `AdoptionFacts`（5 个方法），E 退养接回时通过它结束领养，不直接读 adoption 表。
- **验收方式**：第五节 7 步，重点看"3 条回访"和"建回访失败整体回滚"。

## 一、D 需要 E 提供的方法

| 方法 | 用途 | 调用时机 | 现状 |
| --- | --- | --- | --- |
| `requireEligible(applicantId)` | 申请人被人工限制（credit LIMITED）时抛业务异常 | 提交申请、审核通过、交接确认（三处） | **已提供**：`CreditService.isLimited(long)` 与 `requireEligible(long)`，受限时抛 409 `APPLICANT_LIMITED`，只读、可在外层事务内调用 |
| `createVisitsForAdoption(adoptionId, animalId, applicantId, handoverAt)` | 建立 7/30/90 三次回访 | 交接事务内，写完 adoption 之后 | **已确认**：`VisitService.createVisits(adoptionId, effectiveAt, reviewerId)` 为 `@Transactional`（默认 REQUIRED），加入调用方事务；按 `adoption_id + sequence_no` 幂等，重放 `created=0` |

D 侧端口是 `cn.edu.sar.domain.adoption.FollowUpPort`，E 合入后我补一个 `FollowUpAdapter` 直接委托 `VisitService`。

## 二、D 提供给 E 的能力

E 的 `AdoptionFacts` 接口由 D 实现（代码放 `cn.edu.sar.domain.adoption.adapter.AdoptionFactsAdapter`）：

| 方法 | 语义 |
| --- | --- |
| `Adoption find(long adoptionId)` | 按领养编号查询（含动物名、领养人昵称）；**已结束的领养也要返回，`endedAt` 非空**——E 用它判断“还能不能提交反馈、要不要发提醒” |
| `List<Long> idsOf(long userId)` | 某用户的领养编号，供"我的退养""我的回访"筛选；**必须包含已结束的领养**，否则退养接回后本人反而看不到自己那条退养记录 |
| `history(animalId, adoptionId, from, to, offset, limit)` | 领养历史分页 |
| `countHistory(...)` | 历史总数 |
| `end(adoptionId, cause, sourceId)` | 结束领养（退养接回/死亡），同源事实重放不重复结束；在 E 的接回事务内调用，走 REQUIRED 即可 |

## 三、事务与锁的约定

1. **交接的外层事务由 D 开启**（`AdoptionService.confirmHandover`），E 的 `createVisits` 必须加入同一事务（`REQUIRED`），不能 `REQUIRES_NEW`、不能异步。
2. D 的加锁顺序是 **动物 → 申请 → 预留 → 交接 → adoption**。E 接回的实际顺序是 **志愿者账户行（`access.lockActiveVolunteer`）→ `return_case` → 动物（C 的 `resumeCareAfterReturn`）→ `adoption`（D 的 `end`，按主键 UPDATE）→ `visit`（逐条置 `CANCELLED`）**：账户行只被资格暂停与接回用到，两条链不在同一对象上反向加锁；`adoption` 之前的“动物”一步与 D 的链条同向，因此不构成环。`createVisits` 只 INSERT `visit`、不碰 `adoption`，不会在 D 的链条中间插一把锁。
3. 交接失败时，D 的 adoption、申请状态、预留、审计、事件与 E 的 visit 计划必须一起回滚——这一点 D 侧已有自动化用例（用测试替身模拟失败），接真实 E 后需要再跑一次。

## 四、字段与状态约定

- 传入 E 的 `adoptionId` 是 D 的 `adoption.id`，交接成功后才存在；E 的 visit 表以 `adoption_id + sequence(1/2/3)` 唯一。
- 回访日期基准是交接时刻（D 传 `Instant handoverAt`），不是申请时间。
- 资格受限口径：以 E 的 `credit_decision` 中"存在未解除的 LIMITED"为准，解除后允许新申请，但不复活已终止的旧申请——这一点 D 已经按"终止即终止"实现。

## 五、联调步骤（与 C 的清单合并执行）

准备：一只已发布动物、两个账号（申请人、领养管理员）、E 的信用限制能力可用。

| 步骤 | 操作 | 预期 |
| --- | --- | --- |
| 1 | 申请人提交 → 管理员审核通过 | 申请 `RESERVED` |
| 2 | 申请人确认条件 v、管理员 C 侧把条件改成 v+1 | 交接被拒 409 |
| 3 | 申请人按 v+1 重确认 | 可以继续 |
| 4 | 双方依次确认 | 生成 1 条领养；C 的照护责任人变为领养人 |
| 5 | 查 E 的回访表 | 3 条（7/30/90 天），`adoption_id` 一致，序号 1/2/3 |
| 6 | 让 E 的 `createVisits` 故意抛异常，重跑一次交接 | 无领养记录、申请仍 `RESERVED`、预留仍 `ACTIVE`、C 责任人未变、无 `ADOPTION_HANDED_OVER` 事件、无 visit 记录 |
| 7 | 人为把申请人置为受限，再试提交/审核/交接 | 三处都返回受限错误，不生成新申请或预留 |

第 6、7 步是评审要求的重点。

## 六、E 的答复（本轮已实现，可直接联调）

### 6.1 资格校验：`CreditService.isLimited(long)` / `requireEligible(long)`

```java
public boolean isLimited(long userId)        // 只读，返回是否存在仍在生效的信用限制
public void requireEligible(long userId)     // 受限时抛 BusinessException(409, "APPLICANT_LIMITED", ...)
```

- 判定口径是**同一来源事实（`event_id`）的决定链**：根 `LIMITED` 之后若出现更晚的 `LIMITED`（复核维持）或 `CLEARED`（复核解除），这条根决定就不再代表当前状态；链上只有 `REVIEW` 时限制不解除，所以**复核期间仍算受限**。第二次违约走“待复核”的新事实，不会额外把账户限制住。
- 不带登录身份：直接传 `applicantId`，可以在提交申请（申请人自己）、审核、交接（管理员操作）三处调用，不依赖 `CurrentAccess`。
- 不抛异常的 `isLimited` 供需要自己组装提示的场合用；两个方法都只读，在外层事务里调用不会打断 D 的事务。
- 建议 D 在三处统一调 `requireEligible`，把 409 `APPLICANT_LIMITED` 原样透出，前端能据此显示“因信用限制暂停办理”，与“越权 403”区分开。

### 6.2 回访计划：`VisitService.createVisits(long adoptionId, Instant effectiveAt, Long reviewerId)`

- `@Transactional`（未指定传播，即 `REQUIRED`）：**加入 D 的交接事务**，不新开、不同步、不异步；D 之后任何一步抛异常，三条 visit 一起回滚（已加用例验证：事务内建 3 条后抛异常，回滚后按序号全查不到）。
- 幂等：`visit` 表唯一键 `adoption_id + sequence_no`，写入用 `INSERT ... ON DUPLICATE KEY UPDATE`；同一 `adoptionId` 重放返回既有三条 `visitIds`，`created=0`。D 重试交接不会插入第二批。
- `effectiveAt` 传交接时刻（回访日按 7/30/90 天从它往后推），`reviewerId` 传 `null` 合法，语义是“由领养管理员核验”。
- `animalId`、`applicantId` 这两个参数 E 侧没有用：回访只挂在 `adoptionId` 上，领养人由 `AdoptionFacts.find(adoptionId).userId()` 反查。D 的 `FollowUpAdapter` 直接忽略即可。

### 6.3 一处行为变更：`reviewerId=null` 的到点提醒改发领养人

原实现遇到 `reviewer_id` 为空直接跳过，意味着 D 每次传 `null` 建的三个计划**永远不会有人收到到点提醒**（需求 0033 要求到点提醒）。现在改为：`reviewer_id` 为空时，用 `AdoptionFacts.find(adoptionId)` 取当前领养人作为收件人；领养已结束或模块未接入时仍然跳过。

- 理由：提醒正文本来就是“第 N 次回访应在 X 前提交反馈”，是说给领养人听的，发给核验人对不上。
- 指定了 `reviewer_id` 的计划行为不变，仍是发给核验人。
- 如果你们希望管理员也收到一份，可以把事件拆成两条（领养人 DUE / 管理员 REVIEW），这是另一个改动，先不做。

### 6.4 交给 D 的两条实现约束

1. `AdoptionFacts.find(adoptionId)` 对**已结束**的领养也要返回值、`endedAt` 非空——E 用它拦“结束后还能提交反馈”和“结束后还发提醒”。
2. `AdoptionFacts.idsOf(userId)` 要**包含已结束的领养**：退养接回会把领养置为结束，若 `idsOf` 只给进行中的，领养人接回后再看自己的退养记录就空了（`ReturnService.list` 按它做范围）。

## 七、当前状态

- E 分支（`feat/e-followup-and-operations`）尚未合入 main；
- D 的 `FollowUpPort` 没有实现类，所以**提交申请和交接确认现在返回 503**（失败关闭）；
- D 侧代码已把调用点、事务位置、加锁顺序准备好，E 合并后补一个 `FollowUpAdapter` 即可，预计半小时内完成并复跑测试；
- E 侧的资格校验、回访计划事务与幂等、`AdoptionFacts` 调用点都已就绪，联调时按第五节 7 步走；E 的用例覆盖了第 5 步（3 条回访、序号 1/2/3、日期基准为交接时刻）和第 6 步的回滚形态（用测试替身触发异常）。
