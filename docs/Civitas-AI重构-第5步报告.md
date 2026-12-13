# Civitas AI 重构第 5 步报告

- 步骤：第 5 步，供应链迁移层（纯逻辑/协议，默认 LEGACY）。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 结论：纯 JDK 的供应链协议层已就位，默认控制权仍为 `LEGACY`。`supplyChain` 10/10 组、137 条断言通过；`logicCore` 10/10 组、433 条断言通过；`navClimb` 10/10 组、207 条断言通过；`settlement` 14/14 组、240 条断言通过；`regression` 通过；完整 `check` 退出码 0。
- **边界：没有启动游戏客户端，没有接真实世界、真实容器、真实背包、真实配方或存档 NBT，没有接 `CitizenGoal`、`TownManager`、旧 `SupplyBoard` 或施工系统，没有进入第 6 步。因此不得宣称本步可以接管真实物品。**

## 1. 权威依据

- `docs/Civitas-重构后AI状态机逻辑-V2.md`：第 7 节任务类型与依赖/需求，第 14 节失败分类，第 18 节强制约束，第 19 节第 5 步，第 20 节验收。
- `docs/Civitas-AI重构-协议冻结.md`：第 7 节依赖图/需求聚合/阻塞释放，第 8 节认领租约，第 12 节 `WorldTransactionService` 与物品守恒，第 14 节新旧控制权功能开关。
- 复用 `com.civitas.ai.core`、`com.civitas.ai.nav`、`com.civitas.ai.settle`；未修改这三个包，也未改旧 Minecraft 路径。

## 2. 新增范围

新增纯 JDK 包 `com.civitas.ai.supply`：

- 主源码：`src/main/java/com/civitas/ai/supply/`
- 逻辑测试：`src/logic/java/com/civitas/ai/supply/SupplyChainPrototypeTests.java`
- 构建任务：`build.gradle` 新增 `supplyChain` JavaExec，并让 `check` 依赖它。

已用 grep 检查新包：没有 `net.minecraft.*` / `net.neoforged.*` import；只依赖 JDK、`com.civitas.ai.core` 与 `com.civitas.ai.settle`。

| 文件 | 作用 |
|---|---|
| `ControlRouter` | 城镇/市民/目标三级开关；解析顺序 target > citizen > town > 默认 LEGACY；切换审计；纯逻辑状态快照/恢复。 |
| `OwnerRegistry` | 市民与目标键的排他所有权记录；LEGACY/NEW 互斥；SHADOW 不能持有；同一市民/目标只允许一个所有者。 |
| `OwnershipDeniedException` | 控制权/所有权冲突的可解释拒绝。 |
| `SupplyTaskType` | `HAUL_ITEM`、`FETCH_MATERIAL`、`DEPOSIT_ITEM`、`GATHER_RESOURCE`、`CHOP_TREE`、`CRAFT_ITEM`、`SMELT_ITEM`。 |
| `SupplyTask` | 包装 `TaskRecord`，附加源/目的端口、配方、批量、站点、工具、资源节点、DemandKey、共享消费者。 |
| `SupplyExecutor` | 七种任务的纯逻辑处理器；只提交 settle 意图，不直接改库存。 |
| `SupplyRuntime` | 结算端口、世界资源端口、环境探针、配方表、容器容量元数据、托管义务、operationId 生成、预留清理。 |
| `SupplyPipeline` | 发布、认领、执行、阻塞、改派、取消、需求聚合、共享供料、依赖登记、计划评分。 |
| `ResourceBoard` | 新协议侧的发布/认领/阻塞/完成纯逻辑板；与旧 `SupplyBoard` 并存但不接线。 |
| `SupplyDependencyManager` | 基于 core `DependencyGraph` 的消费者→依赖边、引用计数、孤儿依赖报告。 |
| `SupplyDepositObligation` | 目的地满时的纯逻辑托管义务；剩余材料保留在原处，不删除。 |
| `WorldResourcePort` / `InMemoryWorldResourcePort` | 有限世界资源节点、预留/确认/回滚；无资源时不生成物品。 |
| `SupplyEnvironment` / `InMemorySupplyEnvironment` | 工作站/工具探针的纯逻辑实现。 |
| `SupplyPlan` / `SupplyRunResult` / `SupplyExecution` | 只读计划评分、执行结果、处理器结果。 |

## 3. 控制权开关与单一所有者

### 3.1 粒度与默认值

- 默认模式固定为 `ControlMode.LEGACY`；`ControlRouter` 的默认值同样是 LEGACY。
- 城镇级、市民级、目标键级均可设置；目标键使用 `TargetKey.display()`。
- 解析顺序：目标覆盖 > 市民覆盖 > 城镇覆盖 > 默认 LEGACY。
- `SupplyPipeline.claim/execute/reassign` 只在有效模式为 `NEW` 时工作；LEGACY 与 SHADOW 一律拒绝驱动。
- 切换记录包含 scope、id、from、to、actor、tick、reason；`ControlRouter.State` 可导出/导入纯逻辑快照。导入在有任何活跃所有者时拒绝，避免把活跃租约切到另一套控制权。

### 3.2 单一所有者

- `OwnerRegistry` 对 CITIZEN 与 TARGET 分别建立独占记录；同一键已有不同 task 或不同系统时抛 `OwnershipDeniedException`。
- `SHADOW` 不能取得所有权，也不能取得生产租约。
- `TaskStateMachine` + `ClaimTable` 继续提供一人一个生产租约、一任务一个认领人、一目标一个写锁。
- NEW 路径认领前先取得市民/目标所有权，再走 `ClaimTable`；认领失败会回滚所有权。
- 测试中显式模拟 LEGACY 持有市民，NEW 认领被拒绝；反向在 NEW 持有时 LEGACY 取得被拒绝。
- 旧令牌、改派（epoch 递增）和终态释放在供应链任务上仍走同一 `ClaimTable`/`TaskStateMachine` 路径。

## 4. 任务处理器语义

所有处理器只通过 `WorldTransactionService.execute(SettlementIntent)` 改库存；处理器自身不调用 `ContainerPort`/`BackpackPort` 的写方法。

| 类型 | 处理器行为 | 失败/边界 |
|---|---|---|
| `HAUL_ITEM` | 源为容器时先 `RESERVE`，再 `TRANSFER` 到背包/容器；成功后结算预留；失败清理预留。 | 源不足/目的背包满 → `BLOCKED` + 释放执行者；不复制物品。 |
| `FETCH_MATERIAL` | 为 parentTask 取料；父任务通过依赖边等待子任务。 | 缺料 → `BLOCKED` + `material:<item>` 依赖 + 释放执行者；父依赖保留。 |
| `DEPOSIT_ITEM` | 背包 → 指定容器；按容器容量元数据先转移可容纳部分。 | 目的地满/部分满 → 创建 `SupplyDepositObligation`，剩余材料留在背包，不丢料；任务 `BLOCKED` 并释放执行者。 |
| `GATHER_RESOURCE` | `WorldResourcePort.probe` → `reserve` → 注册 `Provenance(GATHER)` → `CREDIT` → `confirm`。 | 无资源 → `BLOCKED` + `RESOURCE:<item>`，不伪造 provenance，不生成物品。 |
| `CHOP_TREE` | 复用采集处理器；资源节点可带软阻挡。 | 树叶挡 → `BLOCKED` + `CLEAR:<obstruction>` 依赖；不会凭空出原木。 |
| `CRAFT_ITEM` | 校验站点/工具/配方/输入；再提交 `Craft` 意图，由 settle 原子扣料并产出。 | 缺站点/工具/配方/输入 → `BLOCKED` + 对应依赖；试算失败不扣料。 |
| `SMELT_ITEM` | 在 `CRAFT_ITEM` 基础上强制核对燃料；配方无燃料条目也拒绝。 | 缺燃料/输入 → `BLOCKED` + `material`/`fuel` 依赖；不烧掉燃料，不产出。 |

阻塞顺序统一为：先释放该任务的 settle 预留，再 `TaskStateMachine.block` 释放认领，再释放 `OwnerRegistry` 所有权，最后 `WorldTransactionService.revokeLease`；任务记录保留原因与依赖，执行者可以领取其他任务。

## 5. 需求聚合、依赖与共享供料

- `SupplyPipeline.requestSupply` 以 `DemandKey` 为键；同一键只保留一个有效任务。
- 第二个消费者请求同一键时，复用原任务、增加 consumer、更新引用计数；OPEN 且未被认领时按 `DemandAggregator.grossDemand` 调整共享数量。
- 消费者取消时，先移除该消费者的需求与依赖边；共享任务只有在最后一个消费者消失后才 `CANCELLED`。
- 取消一个消费者任务时，若其依赖的共享子任务已无消费者，也会被取消；有其他消费者时保留。
- 成功时会解除已满足的消费者依赖边，并从 demand 表移除，不重复发单。
- 依赖深度/环路继续由 core `DependencyGraph` 检测，本层不绕过。

## 6. `ResourceBoard` 与旧 `SupplyBoard`

- `ResourceBoard` 提供 `publish`、`claim`、`blocked`、`completed`、`cancelled`、`sync`、任务/条目查询。
- 板只持有 `SupplyTask` 引用，生命周期真值仍在 `TaskRecord`。
- 旧 `com.civitas.town.SupplyBoard` 未被修改、未被调用、未接线；旧路径继续 LEGACY。
- 没有给 `BuildTask` 加字段，没有改 `CitizenGoal`，没有让施工读取新板。
- 新板只由 `SupplyPipeline` 在 NEW/测试中驱动内存任务。

## 7. 结算与物品守恒

- 库存变化全部经 `WorldTransactionService`：`Reserve`、`Transfer`、`Credit`、`Craft`、`ReleaseReserve`。
- operationId 由运行时统一生成，账本包含 tick、taskId、operationId、动作、来源、去向、物品、数量、原因。
- GATHER 的 `Credit` 必须带未消费的 `Provenance(GATHER)`；无来源的 credit 会被 settle 拒绝。
- 缺料、缺工具、缺站点、软阻挡、无资源都返回 `BLOCKED`，不会生成缺失材料或食物。
- DEPOSIT 部分满时只转移容量允许的部分；剩余部分保留在原背包并登记义务，账本只记录真实转移。
- 任务终态、阻塞、取消后都会撤销 settle lease 与所有权；预留由处理器或管线清理。

## 8. 构建集成

`build.gradle` 仅新增：

- `supplyChain` JavaExec；
- classpath 使用 `sourceSets.logic.runtimeClasspath`（main + logic），不含 Minecraft/NeoForge；
- `enableAssertions = true`；
- 入口 `com.civitas.ai.supply.SupplyChainPrototypeTests`；
- `check` 依赖 `supplyChain`。

未改动 `logicCore`、`navClimb`、`settlement`、`regression` 既有任务。

## 9. 测试结果

统一命令前缀：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
```

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `.\gradlew.bat --offline logicCore` | 0 | 10/10 组，433 条断言。 |
| `.\gradlew.bat --offline navClimb` | 0 | 10/10 组，207 条断言。 |
| `.\gradlew.bat --offline settlement` | 0 | 14/14 组，240 条断言。 |
| `.\gradlew.bat --offline supplyChain` | 0 | 10/10 组，137 条断言。 |
| `.\gradlew.bat --offline regression` | 0 | `Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence`。 |
| `.\gradlew.bat --offline check` | 0 | 含四套逻辑测试、jar、verifyReleaseJar，全部通过。 |

### 9.1 强制矩阵映射

| 矩阵 | 测试组 | 断言数 |
|---|---|---:|
| 1. 默认 LEGACY，NEW 管道拒绝驱动，无双重执行 | `testDefaultLegacyAndDualOwnership` | 20 |
| 2. 测试用 NEW：HAUL 成功，账本可追踪 | `testNewHaul` | 12 |
| 3. FETCH 缺料 → BLOCKED + 释放 + 依赖 | `testFetchMissing` | 13 |
| 4. 同 DemandKey 只产生一个供给/取料任务 | `testDemandDedup` | 7 |
| 5. DEPOSIT 满不丢料，产生托管义务 | `testDepositOverflow` | 12 |
| 6. GATHER provenance；无资源/软阻挡不造假 | `testGatherAndChop` | 14 |
| 7. CRAFT/SMELT 失败不扣料；成功扣料+产出 | `testCraftAndSmelt` | 23 |
| 8. 共享供料最后消费者取消才撤 | `testSharedCancellation` | 10 |
| 9. SHADOW 不改库存、不持租约 | `testShadow` | 10 |
| 10. 旧令牌/改派/终态释放在供应链任务上成立 | `testStaleReassignTerminal` | 16 |

## 10. 保护文件与禁区

- `DevBridge.java`、`CitizenGoal.java`、`MaterialGatherer.java`、`TownManager.java`、`WorkRamp.java`、`RampSmoke.java`、`make-civitas-warm.py` 的 SHA-256 与本步开始时一致；比较无差异。
- 未删除 `WorkRamp`；未改旧路径运行行为；未接真实容器/CitizenGoal/施工。
- 未切换任何真实城镇到 NEW；测试中的 NEW/SHADOW 只作用于纯内存实体。
- 未开始第 6 步施工迁移；没有改 `ConstructionJob`/`WorkPackage`/`BlockOperation`/临时通道。
- 未启动游戏客户端，未 push，未 commit，未 reset/checkout/stash，未读取或写出 API key。

## 11. 未验证 / 不得宣称

以下项目需要真实游戏客户端、真实容器/NBT、真实实体或主线程才可验证，本步未做，只能列为未验证：

- 真实 Minecraft `Container`/`ItemStack`/组件/命名物品的读取、预留与转移。
- 真实背包容量、容器槽位/容量、溢出箱、玩家同时取走预留物品。
- 真实方块破坏/树木砍伐/树叶清理掉落、真实 `Provenance` 来源。
- 真实配方注册、工作站/工具探测、燃料燃烧、余物与配方容量。
- 真实 NBT 存档中的任务、预留、托管义务、控制权开关与审计恢复。
- `CitizenGoal`/`TownManager`/旧 `SupplyBoard`/`ConstructionManager` 的接线与旧路径回滚。
- 真实主线程并发、跨区块加载、实体卸载、GUI 显示、性能/MSPT。
- 真实 LEGACY 路径主动注册到 `OwnerRegistry`；本步只在测试中用纯逻辑实体模拟 LEGACY 所有者。

因此：**不得宣称本步可以接管真实物品；不得进入第 6 步施工。**

## 12. 完成判定

- 供应链纯逻辑层已就位：控制开关、所有权、七类任务处理器、依赖/需求聚合、共享供料、资源端口、托管义务、账本路径。
- 默认全部 LEGACY；NEW 只由测试对内存实体显式启用。
- 纯逻辑层无双重执行：模式冲突、所有权冲突、旧 epoch、终态执行均被拒绝。
- `supplyChain` 全绿；`logicCore`、`navClimb`、`settlement`、`regression`、`check` 仍全绿。
- 6 个受保护源码与 `make-civitas-warm.py` 未改；未开客户端；未进入第 6 步；未 commit。
