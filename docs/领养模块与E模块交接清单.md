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
| `requireEligible(applicantId)` | 申请人被人工限制（credit LIMITED）时抛业务异常 | 提交申请、审核通过、交接确认（三处） | **需要新增**。建议在 `CreditService` 暴露 `void requireEligible(long userId)` 或 `boolean isLimited(long userId)`，语义为"存在未解除的 LIMITED 决定即受限" |
| `createVisitsForAdoption(adoptionId, animalId, applicantId, handoverAt)` | 建立 7/30/90 三次回访 | 交接事务内，写完 adoption 之后 | **已有基础**：`VisitService.createVisits(adoptionId, effectiveAt, reviewerId)`，D 会传 `handoverAt`、`reviewerId=null`；需要确认事务传播与幂等 |

D 侧端口是 `cn.edu.sar.domain.adoption.FollowUpPort`，E 合入后我补一个 `FollowUpAdapter` 直接委托 `VisitService`。

## 二、D 提供给 E 的能力

E 的 `AdoptionFacts` 接口由 D 实现（代码放 `cn.edu.sar.domain.adoption.adapter.AdoptionFactsAdapter`）：

| 方法 | 语义 |
| --- | --- |
| `Adoption find(long adoptionId)` | 按领养编号查询（含动物名、领养人昵称） |
| `List<Long> idsOf(long userId)` | 某用户的领养编号，供"我的退养"筛选 |
| `history(animalId, adoptionId, from, to, offset, limit)` | 领养历史分页 |
| `countHistory(...)` | 历史总数 |
| `end(adoptionId, cause, sourceId)` | 结束领养（退养接回/死亡），同源事实重放不重复结束 |

## 三、事务与锁的约定

1. **交接的外层事务由 D 开启**（`AdoptionService.confirmHandover`），E 的 `createVisits` 必须加入同一事务（`REQUIRED`），不能 `REQUIRES_NEW`、不能异步。
2. D 的加锁顺序是 **动物 → 申请 → 预留 → 交接 → adoption**。E 的 `end(adoptionId, ...)` 只会按主键更新 `adoption` 行，不额外锁多表；如果 E 先锁 `return_case` / `visit` 再调 D，请提前说明，我们统一顺序。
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

## 六、当前状态

- E 分支（`feat/e-followup-and-operations`）尚未合入 main；
- D 的 `FollowUpPort` 没有实现类，所以**提交申请和交接确认现在返回 503**（失败关闭）；
- D 侧代码已把调用点、事务位置、加锁顺序准备好，E 合并后补一个 `FollowUpAdapter` 即可，预计半小时内完成并复跑测试。
