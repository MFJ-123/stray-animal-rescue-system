# 领养模块（D）与动物照护模块（C）交接清单

本文档用于 D 与 C 对接，列出双方需要提供的接口、事务约定和联调验收步骤。
对应评审意见第 2 轮的第 2、3 条。

## 〇、先看这段：背景与请求

- **背景**：组长 review 提了三条，其中两条要求"领养交接时真正调用 C 的动物状态与条件版本"。我这边把接口和调用点都写好了，但 C 的模块还没合入 main，所以现在只能失败关闭（未接入返回 503）。
- **需要 C 做两件事**：① 新增两个只读方法 `requireAdoptable(animalId)`、`currentConditionVersion(animalId)`；② 确认已有的 `finishCareForAdoption` 能不能加入调用方事务（不要 `REQUIRES_NEW`）。
- **我需要给 C 的**：实现 `AdoptionModulePort` 的四个方法（文档第二节），我会在 C 合并后补提交。
- **想请 C 回答一个问题**：`finishCareForAdoption` 内部会不会先锁动物行？这关系到我们两边的加锁顺序，第三节点写了现状。
- **验收方式**：第四节 7 步联调，两个人一起对着数据库做，第 7 步专门验证"回访失败时整体回滚"。

下面是对接口径和细节。

## 一、D 需要 C 提供的能力

D 侧通过 `cn.edu.sar.domain.adoption.AdoptionIntegration` 端口调用，C 只需提供对应方法，D 写适配器接入。

| 能力 | 用途 | 调用时机 | 失败时要求 |
| --- | --- | --- | --- |
| `requireAdoptable(animalId)` | 动物存在、处于可领养发布状态、未确认死亡、无未结照护交接 | 提交申请、审核通过、交接确认（三处） | 抛业务异常，D 直接返回给前端 |
| `currentConditionVersion(animalId)` | 返回 C 当前有效的领养条件版本号 | 申请人确认条件时、交接前核对 | 必须返回真实版本；查不到视为不可交接 |
| `finishCareForAdoption(actor, animalId, adopterId, adoptionId)` | 交接完成后把照护责任人改为领养人 | 交接事务内，写完 adoption 之后 | 抛异常即整体回滚 |

C 已有 `finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId)`，**这一条只需确认签名和事务传播**。
另外两条（可领养校验、当前条件版本）目前 C 侧还没有对应方法，需要新增，建议都做成只读查询。

## 二、C 需要 D 提供的能力

C 的 `AnimalCarePorts.AdoptionModulePort` 已经定义好，D 负责实现：

| 方法 | 语义 | C 的调用场景 |
| --- | --- | --- |
| `available()` | 领养模块是否已接入 | 归档检查前判断 |
| `openBlockers(animalId)` | 返回该动物的未结领养事项（在审申请、有效预留、待交接） | 死亡归档、暂停发布前检查 |
| `releaseReservation(animalId, reason)` | 释放该动物的有效预留并终止对应申请 | C 暂停领养发布、确认死亡 |
| `endAdoptionOnDeath(animalId, basis)` | 结束当前领养关系，保留历史 | 已领养动物死亡核实后 |

这部分 D 会在 C 分支合入 main 后补一个提交，代码位置 `cn.edu.sar.domain.adoption.AdoptionModuleAdapter`。

## 三、事务与锁的约定

1. **交接的外层事务由 D 开启**（`AdoptionService.confirmHandover`），C 的 `finishCareForAdoption` 必须加入同一事务，
   不能使用 `REQUIRES_NEW`，也不能异步后补。
2. 任一步失败，`adoption`、申请状态、预留释放、审计、outbox 事件一起回滚；C 侧的照护责任变更同样回滚。
3. **锁顺序**：D 目前的顺序是「申请行 → 预留行 → 交接行 → 动物可领养校验」。
   如果 C 的 `finishCareForAdoption` 内部要先锁动物行，请提前告知，我们统一成「动物 → 申请 → 预留」或反向，
   避免并发交接时死锁。
4. 校验类方法（`requireAdoptable`、`currentConditionVersion`）只读，不要在里面开事务或加写锁。

## 四、联调验收（对应 TC-08 回归）

准备：一只已发布、未死亡的动物；两个账号（申请人、领养管理员）。

| 步骤 | 操作 | 预期 |
| --- | --- | --- |
| 1 | 申请人提交申请 → 管理员审核通过 | 申请 `RESERVED`，生成 7 天预留与交接单 |
| 2 | 申请人确认当前条件版本 v | 确认成功 |
| 3 | **在 C 侧更新领养条件到 v+1** | — |
| 4 | 申请人再点确认交接 | 返回 409 `CONDITION_VERSION_CONFLICT`，提示条件已更新 |
| 5 | 申请人按 v+1 重新确认 | 成功，申请记录的版本同步为 v+1 |
| 6 | 双方依次确认 | 生成 **1 条**领养；动物责任人变为领养人；E 生成 **3 条**回访（7/30/90 天） |
| 7 | 让 E 的建回访故意抛异常，再执行一次双方确认 | 无领养记录、申请仍 `RESERVED`、预留仍 `ACTIVE`、动物责任人未变、无 `ADOPTION_HANDED_OVER` 事件 |

第 7 步是"任一步失败整体回滚"的关键证据，建议两个人一起盯着数据库做。

## 五、已完成的 D 侧改动（本轮）

- 提交、审核通过、交接三个入口都调用 `requireEligible`，受限用户在任何一步都会被拒绝；
- 条件确认改为以 C 的当前版本为准，申请记录会同步到最新版本；
- 交接前读取 C 的当前版本，与申请记录版本不一致直接拒绝；
- 新增 3 个集成测试：受限用户拒绝、条件版本更新后拒绝、回访创建失败整体回滚。

对应的测试在 `backend/src/test/java/cn/edu/sar/AdoptionIT.java`，共 10 项。
