# Civitas AI 重构第 6 步报告

- 步骤：第 6 步，纯逻辑施工协议层（`ConstructionJob → WorkPackage → BlockOperation`、空间预留、临时通道）。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 模型：OpenCode Go `deepseek-v4.1-flash`。
- 结论：纯 JDK 施工协议层已就位；默认控制权仍为 `LEGACY`，`NEW` 只在内存测试中有显式开关。`constructionProto` 10/10 组、156 条断言通过；既有 `logicCore` 10/10 组 433 条、`navClimb` 10/10 组 207 条、`settlement` 14/14 组 240 条、`supplyChain` 10/10 组 137 条均通过；`regression` 通过；完整 `check` 通过。
- **边界：没有启动游戏客户端；没有接真实世界、真实方块、真实导航、真实攀爬、真实容器、真实库存或存档；没有接 `CitizenGoal` / `TownManager` / 旧 `ConstructionManager` / `WorkRamp`；没有切换任何真实对象到 `NEW`。因此不得宣称本步已经可以接管游戏内真实施工，也不得据此切换 `NEW`。未开始第 7 步。**

## 1. 权威依据

- `docs/Civitas-重构后AI状态机逻辑-V2.md`：第 10 节移动与站位、第 11 节登高与临时通道、第 13 节施工与建筑边界、第 19 节第 6 步、第 20 节验收。
- `docs/Civitas-AI重构-协议冻结.md`：第 5 节 `ConstructionJob → WorkPackage → BlockOperation`、第 9.5 节站位、第 10 节登高顺序、第 11 节临时通道生命周期、第 12 节 `WorldTransactionService` 与账本、第 14 节新旧控制权。
- 复用：`com.civitas.ai.core`（`WorkPackage`、`BlockOperation`、`TargetKey`、`ClaimTable`、`TaskStateMachine`、`ControlMode` 等）、`com.civitas.ai.nav`（`TemporaryAccess`、`AccessPlanner`、`AccessRegistry`、`SpatialReservationManager`、`BuildTargetRegistry`、`StandSelector`）、`com.civitas.ai.settle`（`WorldTransactionService`）、`com.civitas.ai.supply`（`ControlRouter`、`OwnerRegistry`）。
- 未修改 `logicCore`、`navClimb`、`settlement`、`supplyChain` 的协议实现；施工层只新增代码并复用这些包。

## 2. 新增范围

新增纯 JDK 包 `com.civitas.ai.build`：

- 主源码：`src/main/java/com/civitas/ai/build/`
- 逻辑测试：`src/logic/java/com/civitas/ai/build/ConstructionPrototypeTests.java`
- Gradle：新增 `constructionProto` JavaExec，并让 `check` 依赖它。

| 文件 | 作用 |
|---|---|
| `ConstructionJob` | 施工域对象：`jobId/townId/buildingId/dimensionId`、`blueprintVersion`、当前 `phase`、工序顺序、材料清单、逐格操作规格、`schemaVersion`、总格数、派生的逐格验证完成数。只发工作包/任务，不移动市民、不直接改世界。 |
| `BuildOperationSpec` | 蓝图侧单格规格：阶段、目标格、`PLACE/BREAK/CLEAR`、期望状态、所需物品/数量、是否需要登高。切包时才转为 core `BlockOperation`。 |
| `WorkPackageScheduler` | 默认包大小 8、上限 32；按同一 phase 和六向相邻关系切出连通的 `WorkPackage`；测试可用 1～3 的小包。重复切包不会重复分配同一格。 |
| `TargetKeyLockTable` | 施工格写锁：支持 `BUILD`、`BREAK`、`PLAYER` 三种 owner；整包原子申请，任一格被占用则全部不保留；玩家接手与建造/拆除共用同一 `targetKey` 互斥。 |
| `ConstructionPipeline` | NEW 管道：发布施工域任务、`ControlRouter` 门禁、`OwnerRegistry` 单一所有者、`ClaimTable` 一人一生产租约、包认领、阶段门禁、单格推进、阻塞/失败释放、需求登记、临时通道回收。默认 `LEGACY` 拒绝认领/驱动。 |
| `BlockOperationExecutor` | 单格阶段机：`CHECK → ENSURE_ITEM → RESOLVE_STAND → PREPARE_ACCESS（必要时）→ MOVE → ACT → VERIFY → SETTLE`。MOVE 只产生导航请求意图；ACT/VERIFY/SETTLE 只改内存世界和结算端口。 |
| `BuildWorldPort` / `InMemoryBuildWorld` | 纯逻辑世界端口：区分玩家方块、蓝图方块、施工方块、临时通道方块；临时通道拆除只允许删除同一通道登记过的临时格。 |
| `ConstructionSettlementPort` | 结算端口只读库存 + 扣料：物品必须来自 `WorldTransactionService` 背后的真实内存背包/容器；缺料不生成。 |
| `SiteAccessManager` | 工地共享临时通道：登记、引用计数、`DRAINING` 禁入、最后引用清零后 CLEAR、自上而下拆除、占用检查。 |
| `BuildStepOptions` / `BuildStepResult` / `NavigationIntent` / `BuildRejectedException` | 单步候选站位、阶段轨迹与结果、MOVE 纯意图记录、可解释拒绝原因。 |

## 3. `ConstructionJob`：施工域与完工判定

- 字段包含 `jobId`、`townId`、`buildingId`、`dimensionId`、`blueprintVersion`、`phase`、`phaseOrder`、材料清单、逐格工序、`schemaVersion`、`totalOperations`、派生的 `completedOperations(world)`。
- `materialRequirements()` 从每格所需材料聚合，不用单独维护一份可能与工序不一致的材料表。
- 完工不读取旧 `done` 标志、不信任单个计数器：`isComplete(world)` 遍历每个目标格读取真实世界状态；`verificationFailure(world)` 返回第一个不匹配格和实际方块。
- `markCompleteIfVerified(world)` 只有在整栋逐格验证通过后才进入 `COMPLETE`；否则记录 `FAILED` 原因。
- 施工域不移动市民、不认领执行者、不写世界；认领、站位、通道和结算全部由管道/执行器负责。

## 4. 工作包调度与认领

### 4.1 切包

- 默认 `WorkPackageScheduler.DEFAULT_PACKAGE_SIZE = 8`，最大 32；测试使用 1～3 的小包验证边界。
- 只把同一 `phase`、六向相邻的格子放进同一切割分量；再按连通前沿增长到包大小上限，保证每个包内部连通，而不是简单按坐标切片。
- 包内每格保留独立 `BlockOperation`、独立 `operationId` 和独立目标锁；整包认领不能替代单格校验。
- 已分配的 operation 会被记录，重复 `cut` 不会重复派发同一格。
- 后续 phase 的包在认领前检查更早 phase 是否逐格验证完成，避免地基未完成就派屋顶/墙体包。

### 4.2 认领与单一所有者

- 默认 `ControlRouter` 的 default 是 `LEGACY`。`ConstructionPipeline.claim` 只有在有效模式为 `NEW` 时才继续；否则抛 `OwnershipDeniedException`，不产生租约、不写目标锁、不写结算账本。
- `OwnerRegistry` 先取得市民所有权，`ClaimTable + TaskStateMachine` 再取得一人一个生产租约，任务进入 `CLAIMED → RUNNING`。
- 包认领成功后，`OwnerRegistry` 记录 citizen owner；同一市民再次认领另一个包会被拒绝。
- 同一 `targetKey` 由 `TargetKeyLockTable` 原子锁定；建造、拆除、玩家接手都使用这一互斥表。另一个包或玩家抢占同一格会失败，且不会留下半套目标锁。
- 认领失败会回滚目标锁、`BuildTargetRegistry` 激活和 owner 记录；不会出现“旧系统 + 新系统同时推进同一格”。

## 5. 单格执行器与阶段机

固定阶段顺序：

```text
CHECK → ENSURE_ITEM → RESOLVE_STAND → PREPARE_ACCESS（必要时）→ MOVE → ACT → VERIFY → SETTLE
```

- **CHECK**：再次读取目标格。已经是期望状态时直接 `SUCCESS`，`CHECK` 后立即结束，不进入扣料，不显示行为完成以外的进度。
- **ENSURE_ITEM**：只从 `ConstructionSettlementPort` 的真实库存读取；不足时返回 `BLOCKED`，不生成材料，不伪造预留。
- **RESOLVE_STAND**：调用 `StandSelector`；候选站位同时经过 `BuildTargetRegistry` 和 `SpatialReservationManager`。另一名市民的活跃 `BUILD_BLOCK.targetPos` 不会被选为站位。失败释放本任务空间锁，不持锁等待。
- **PREPARE_ACCESS**：仅在高处站位需要时进入；复用 `AccessPlanner` 与 `TemporaryAccess`。顺序为：已有 AVAILABLE 共享通道 → 脚手架 → 梯子 → 泥土/圆石；`OAK_PLANKS` 被计划器和构造器双重拒绝。
- **MOVE**：只创建 `NavigationIntent`（任务、包、格、站位、accessRef、序号、tick），不调用真实 `NavigationAdapter`，不改真实实体位置。
- **ACT**：经内存世界端口放置/拆除；玩家方块、蓝图方块、临时通道方块的 origin 被区分，施工方块才可写。
- **VERIFY**：读回世界；不匹配立即 `FAILED`，不能进入 `SETTLE`。
- **SETTLE**：需要材料时通过 `WorldTransactionService` 提交 `DEBIT`；成功后才 `operation.settle()` 并推进包游标。结算失败会回滚刚放置的施工方块并保留失败原因。

失败与游标：

- 单格 `FAILED` 时由包记录并 skip，游标只前进，不回退已完成格。
- 包结束时仍有 skipped/failed 格，不能 `isComplete()`；即使所有后来格完成，也不会虚报整包完成。
- 最后一格不能完成时，任务、包和 job 停在 `FAILED`/`BLOCKED`，原因为空不通过；`check` 测试验证了最后格失败和最后格缺料两条路径。

## 6. 临时通道与回收

- 通道属于工地：`TemporaryAccess` 以 `accessId + buildingId + dimensionId` 登记，任务只持有引用，不拥有通道。
- `SiteAccessManager` 使用引用集合；同一任务重复引用是幂等的；最后引用释放前不拆格。
- 生命周期由 `TemporaryAccess` 执行：`PLANNED → BUILDING → AVAILABLE → DRAINING → DISMANTLING → REMOVED`；`DRAINING` 下 `addReference` 被拒绝。
- 只有引用计数归零且 `canClear()` 才 `requestClear`；回收按 `dismantleOrder()` 自上而下逐格执行。
- 拆除前检查全部剩余通道坐标是否被市民占用；占用时返回 `BLOCKED_OCCUPIED`，不拆底格。
- 世界端口只允许删除 `origin=TEMPORARY_ACCESS && ownerId=accessId` 的方块；玩家方块和蓝图楼梯/梯子/脚手架不会被当作临时通道删除。
- 显示文本使用真实类型（如“脚手架”“沿脚手架上行”），不包含“施工楼梯”。
- 新系统没有 `WorkRamp` 规划/延长入口；`OAK_PLANKS` 被 `AccessPlanner` 和 `TemporaryAccess` 双重拒绝。`WorkRamp` 文件未修改、未删除，旧路径行为未改变。

## 7. 空间预留

- `SpatialReservationManager` 统一短期锁：站位（`STAND`）、施工目标格（`BUILD_TARGET`）、通道入口/出口（`ACCESS_ENTRY/ACCESS_EXIT`）。
- 站位选择由 `StandSelector` 先进行全部候选判断，再一次性申请站位锁；目标锁和通道端锁随后申请，失败时释放该任务已持有的全部空间锁。
- 每次 `step` 结束、阻塞、失败、成功都会释放短期锁；测试断言阻塞后该包无残留空间锁。不存在持锁 sleep/等待循环。
- `TargetKeyLockTable` 负责整个包生命周期的目标格互斥；短期 `SpatialReservationManager` 负责单步执行期间的站位/目标/通道端占用，两者职责分开。

## 8. 结算、材料与账本

- 材料的唯一来源是 `ConstructionSettlementPort` 读取的 `WorldTransactionService` 内存背包/容器库存。
- 消耗通过 `SettlementIntent.Debit` 提交，走 `VALIDATE → PREPARE → COMMIT → VERIFY → SETTLE`；账本记录 tick、taskId、operationId、动作、来源、去向、物品、数量、原因。
- 缺料时账本为空、背包数量不变、目标格不写；测试验证了“库存为 0 → BLOCKED，无凭空材料”。
- 已有材料时成功格逐格产生真实 `DEBIT`，账本条目可按 `packageId` 追踪；测试验证了数量、物品、任务和动作，且施工层不产生 `CREDIT`。
- 临时通道材料也走同一结算端口扣料；现有可用通道优先，不重复扣料。

## 9. 构建集成

- `build.gradle` 新增 `constructionProto`：

```groovy
tasks.register('constructionProto', JavaExec) {
    dependsOn tasks.named('logicClasses')
    classpath = sourceSets.logic.runtimeClasspath
    mainClass = 'com.civitas.ai.build.ConstructionPrototypeTests'
    enableAssertions = true
}
tasks.named('check') { dependsOn 'constructionProto' }
```

- 为保证纯 JDK 测试不依赖游戏源码编译，新增 `logicMain` source set，只编译 `src/main/java/com/civitas/ai/**`，`logic` 测试改用该输出。原有四个测试任务名称和入口不变。
- 因新增包路径包含 `build`，而 `.gitignore` 原有 `build/` 会误忽略源码，已加入两条源码目录例外（`src/main/java/com/civitas/ai/build/`、`src/logic/java/com/civitas/ai/build/`）；未改变构建输出忽略规则。
- `check` 依赖：原有四套逻辑测试、`constructionProto`、`regression`、jar 和 `verifyReleaseJar`。

## 10. 测试结果

统一前缀：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
```

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `.\gradlew.bat --offline logicCore` | 0 | 10/10 组，433 条断言。 |
| `.\gradlew.bat --offline navClimb` | 0 | 10/10 组，207 条断言。 |
| `.\gradlew.bat --offline settlement` | 0 | 14/14 组，240 条断言。 |
| `.\gradlew.bat --offline supplyChain` | 0 | 10/10 组，137 条断言。 |
| `.\gradlew.bat --offline constructionProto` | 0 | 10/10 组，156 条断言。 |
| `.\gradlew.bat --offline regression` | 0 | `Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence`。 |
| `.\gradlew.bat --offline check` | 0 | 六套逻辑测试、regression、jar、verifyReleaseJar 全部通过。 |

### 10.1 第 6 步强制矩阵映射

| 矩阵 | 测试组 | 断言数 |
|---|---|---:|
| 1. 默认 LEGACY 拒 NEW 驱动；无双重执行 | `testDefaultLegacyAndDualExecution` | 19 |
| 2. WorkPackage 切分与认领；同一 targetKey 互斥 | `testPackageCuttingAndClaims` | 18 |
| 3. CHECK 已完成 → SUCCESS 不扣料 | `testCheckAlreadySatisfied` | 7 |
| 4. 缺料 ENSURE_ITEM → BLOCKED + 释放执行者 | `testMissingItemBlocked` | 14 |
| 5. 站位不得占用活跃建造目标格 | `testStandDoesNotOccupyBuildTarget` | 7 |
| 6. PREPARE_ACCESS 材料顺序；OAK_PLANKS 被拒 | `testAccessOrderAndPhaseTrace` | 20 |
| 7. 通道引用/自上而下拆除；最后引用才 CLEAR | `testAccessLifecycleAndTeardown` | 22 |
| 8. 游标失败格跳过不回退；不虚报完工 | `testCursorSkipNoFalseCompletion` | 20 |
| 9. 最后一格失败 → BLOCKED/FAILED 有原因 | `testFinalCellFailure` | 12 |
| 10. 库存变化经 settle 账本；无凭空补料 | `testSettlementLedgerAndNoFabrication` | 17 |

## 11. 保护文件与禁区

本步开始与结束的 SHA-256 一致：

| 文件 | SHA-256（前 16 位） |
|---|---|
| `src/dev/java/com/civitas/town/DevBridge.java` | `64A810D9F06C9327` |
| `src/main/java/com/civitas/entity/CitizenGoal.java` | `0AED34585E9F4DF8` |
| `src/main/java/com/civitas/entity/MaterialGatherer.java` | `6862BD6B583F1ACE` |
| `src/main/java/com/civitas/town/TownManager.java` | `093EFB9EF8EEBFD9` |
| `src/main/java/com/civitas/town/WorkRamp.java` | `1024A79F487D365A` |
| `src/smoke/java/com/civitas/entity/RampSmoke.java` | `BB28D99D61F343CB` |
| `make-civitas-warm.py` | `0D2EF07ED062C94C` |
| `AGENTS.md` | `528A90EA33399F46` |

- 未修改/删除 `WorkRamp`；未改旧路径运行行为；未接管真实世界或 `CitizenGoal`；未切换 `NEW`。
- 未启动游戏客户端，未 push，未 commit，未执行 `git reset/checkout/stash`，未读取或写出 API key。
- 未开始第 7 步。

## 12. 未验证 / 不得宣称

以下项目需要真实游戏客户端、真实方块状态、真实实体/主线程/容器和存档才能验证，本步均未做：

- 游戏内真实方块放置/拆除、权限检查、区块加载/卸载、方块实体、掉落物和真实 `BlockState`。
- 真实 `NavigationAdapter` 路径、真实站位到达、真实攀爬上下行、碰撞、实体占用和玩家同时通行。
- 真实玩家方块/蓝图楼梯的识别与保护；本步只证明内存 origin 标记路径。
- 真实容器、`ItemStack`、命名物品、背包容量、容器槽位、玩家并发取料和真实账本持久化。
- `CitizenGoal`、`TownManager`、旧 `ConstructionManager`、`WorkRamp` 的真实接线和旧路径迁移。
- 多 NPC 压力、MSPT/TPS、跨区块、保存/读档恢复和真实主线程并发。
- 跨 phase 的包在真实世界中的动态重规划；本步只实现 claim 前的逐格 phase 门禁。

因此：**不得宣称本步可以接管游戏内真实施工、真实攀爬或真实容器，也不得据此切换 `NEW`。**

## 13. 完成判定

- 纯逻辑施工层已就位：施工域、工作包、单格阶段机、空间预留、临时通道与账本扣料。
- 默认 `LEGACY`；`NEW` 只由测试切换到纯内存对象。
- 禁木板施工楼梯：新系统无新建/延长入口，`OAK_PLANKS` 被双重拒绝。
- 无凭空材料：缺料 `BLOCKED`，材料只从结算端口真实库存扣除。
- `constructionProto` 全绿；既有四套逻辑测试、`regression` 和 `check` 仍全绿。
- 受保护源码与 `AGENTS.md` 未改；未开客户端；未进第 7 步；未 commit。
