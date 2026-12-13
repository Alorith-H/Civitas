# Civitas AI 重构第 7 步报告

- 步骤：第 7 步，纯逻辑需求活动栈与玩家参与（`com.civitas.ai.need`）。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 模型：OpenCode Go `deepseek-v4.1-flash`（未读取或写出任何 API key）。
- 结论：活动栈、需求优先级/评估、打断协调、玩家接手/供料/贡献协议已以纯 JDK 原型就位；默认控制权仍为 `LEGACY`，`NEW` 只在测试中显式开启。`needActivity` 10/10 组、135 条断言通过；既有 `logicCore` 10/10 组 433 条、`navClimb` 10/10 组 207 条、`settlement` 14/14 组 240 条、`supplyChain` 10/10 组 137 条、`constructionProto` 10/10 组 156 条全部通过；`regression` 通过；指定构建命令整体 `BUILD SUCCESSFUL`。
- **边界：没有启动游戏客户端；没有接真实世界、真实方块、真实导航、真实容器、真实需求/饥饿/天气/床、真实施工进度或存档；没有接 `CitizenGoal` / `TownManager` / 旧 `ConstructionManager` / `WorkRamp`；没有改 GUI；没有把任何真实对象切换到 `NEW`。因此不得宣称本步已经可以接管真实市民需求或游戏内 GUI。未开始第 8 步；未 commit。**
- 受保护文件：`DevBridge.java`、`CitizenGoal.java`、`MaterialGatherer.java`、`TownManager.java`、`WorkRamp.java`、`RampSmoke.java`、`make-civitas-warm.py`、`AGENTS.md`、所有 `*_station.json` 与门牌相关他人文件均未修改；使用 SHA-256 快照逐文件复核通过。未执行 `git reset/checkout/stash`，未 push。

## 1. 权威依据

- `docs/Civitas-重构后AI状态机逻辑-V2.md`：第 9 节需求、日程与打断；第 17 节玩家参与；第 19 节第 7 步；第 20 节验收。
- `docs/Civitas-AI重构-协议冻结.md`：第 3 节 `SUSPENDED` 转换与租约上限；第 4.3 节 `ActivityStack`；第 8 节认领租约与 `byTargetKey`；第 14 节新旧控制权与玩家接手。
- 复用：`com.civitas.ai.core`（`ActivityMode`、`ClaimTable`、`ClaimToken`、`FakeClock`、`ItemInventory`、`Ledger`、`TaskRecord`、`TaskStateMachine`、`TaskStatus`、`TargetKey`）、`com.civitas.ai.supply`（`ControlRouter`，默认 `LEGACY`）、`com.civitas.ai.nav`（`SpatialReservationManager`）、`com.civitas.ai.build`（`TargetKeyLockTable`）。
- 未修改 `logicCore`、`navClimb`、`settlement`、`supplyChain`、`constructionProto` 的既有实现或测试。

## 2. 新增范围

新增纯 JDK 包 `com.civitas.ai.need`：

- 主源码：`src/main/java/com/civitas/ai/need/`（16 个文件）。
- 逻辑测试：`src/logic/java/com/civitas/ai/need/NeedActivityPrototypeTests.java`。
- Gradle：新增 `needActivity` JavaExec，并让 `check` 依赖它。

| 文件 | 作用 |
|---|---|
| `NeedPriority` | 冻结优先级：立即危险 > 紧急生理 > 睡眠与天气 > 工作 > 社交 > 闲逛；只允许严格更高优先级。 |
| `NeedKind` | `DANGER/EAT/SLEEP/SHELTER/WORK/SOCIAL/WANDER`，映射优先级、活动模式与辅助标记。 |
| `NeedSignals` / `NeedDecision` | 只读输入与一次评估结果；工具/材料缺失放在 `taskDependencies`，不伪装成生理需求。 |
| `NeedEvaluator` | 纯逻辑需求评估；饥饿与睡眠迟滞；天气、工作、社交、闲逛；不生成、不消耗、不预留物品。 |
| `ActivityFrame` / `ActivityStack` | 有限恢复上下文；默认深度 3，可配置；禁止重复需求；只允许更高优先级；栈不持有租约。 |
| `FoodStockPort` / `InventoryFoodStock` | 食物只读/消耗真实库存端口；缺粮返回 0，绝不补面包。生产记录可通过实现同一端口接入。 |
| `BoxReservationPort` / `InMemoryBoxReservations` | 打断时释放箱内预留的纯端口；不接真实容器。 |
| `NavigationIntentPort` / `InMemoryNavigationIntents` | 安全边界只允许停止旧导航意图，不允许在需求层发起新寻路。 |
| `InterruptPorts` | 把食物、箱内预留、旧导航、空间锁四个外部资源组合成一个安全边界输入。 |
| `InterruptCoordinator` | 与 `TaskStateMachine` 协作：RUNNING/WAITING → SUSPENDED；超时安全交接；恢复前重新验证；辅助需求不建第二个生产租约。 |
| `RestoreCheck` | 恢复前需求、库存、站位、目标四项验证输入；协调器另校验任务版本、目标身份和租约令牌。 |
| `PlayerWorkClaim` / `ContributionBoard` | 玩家目标租约记录与“贡献只记一次”的内存任务板标记。 |
| `PlayerParticipation` | 协议层玩家接手、撤销 NPC 认领、目标锁、受保护 NPC 申领入口、真实库存供料、解除缺料阻塞；默认 LEGACY。 |

## 3. 需求优先级与评估

### 3.1 优先级

`NeedPriority` 的序为：

```text
IMMEDIATE_DANGER
  > URGENT_PHYSIOLOGICAL
    > SLEEP_AND_WEATHER
      > WORK
        > SOCIAL
          > IDLE
```

`outranks` 是严格大于。同级或更低优先级只能等待或另行交接，不能压栈。

### 3.2 评估器

- `DANGER` 直接来自立即危险信号，优先于一切普通需求。
- `EAT` 使用饥饿迟滞：饥饿值 `<= 6` 进入，`>= 14` 退出；避免在阈值附近抖动。
- `SLEEP` 使用睡眠迟滞：`>= 70` 进入，`<= 30` 退出。
- `SHELTER` 由天气暴露触发，属于“睡眠与天气”层。
- `WORK` 只在有可领取生产工作时提出；`SOCIAL`、`WANDER` 更低。
- 工具/工作站缺失进入 `NeedDecision.taskDependencies`，不会生成 `EAT/SLEEP` 等生理需求；测试已断言缺镐仍是 `WORK` 且依赖中带 `minecraft:wooden_pickaxe`。
- 评估器不产生任何世界或库存副作用。

### 3.3 食物

- `FoodStockPort.availableMeals()` 只读真实库存；`consumeMeal()` 只在数量足够时移除真实食物。
- `InterruptCoordinator` 在 EAT 前先检查；缺粮返回 `BLOCKED_NO_FOOD` 并登记 `SupplyWait`，任务保持 RUNNING，不挂起生产，也不生成食物。
- 测试断言：库存为 0 时 `needActivity` 找不到任何面包；显式加入 1 个真实面包后才允许进食，且只消耗 1 个。

## 4. ActivityStack

- 构造参数 `maxDepth` 默认 `DEFAULT_MAX_DEPTH = 3`；测试另用深度 2 验证越界。挂起窗口默认 `100` tick，可配置。
- `pushWork` 保存生产恢复上下文：`taskId`、`targetKey`、`taskRevision`、`claimEpoch`、`leaseExpireTick`、原状态（RUNNING/WAITING）、挂起起始/截止 tick、背包材料快照。
- `pushNeed` 保存辅助/恢复需求帧；不创建认领，不写 `ClaimTable`。
- 每次压栈检查顺序：重复需求 → 深度上限 → 严格更高优先级。重复优先于深度/优先级报告，便于诊断。
- `frameId` 单调生成；支持按帧移除、移除顶部辅助需求、查询挂起超时帧。
- 栈只保存上下文；测试断言整个 `WORK → EAT → DANGER` 期间 `ClaimTable.snapshot()` 始终只有 1 条生产租约，`claimEpoch` 不变。
- 严格优先级下可叠出 `WORK → EAT → DANGER`；按冻结优先级，`SHELTER`（睡眠与天气）不能打断 `EAT`（紧急生理），这是有意遵守“只允许更高优先级打断”而非放宽栈规则。

## 5. InterruptCoordinator

### 5.1 打断顺序

1. `ControlRouter.effectiveMode(town, citizen, target)` 必须为 `NEW`；默认 `LEGACY` 在产生任何租约/预留/导航变化前直接拒绝。
2. 校验 `ClaimToken` 仍为当前租约。
3. 拒绝 `WORK` 作为新需求。
4. 校验重复、深度、严格更高优先级。
5. EAT 先检查真实食物；缺粮只登记供料等待。
6. 任务必须为 `RUNNING/WAITING`；已 `SUSPENDED` 时只允许把更高优先级辅助帧叠加到已有恢复上下文，不新建租约。
7. 安全边界：停止旧导航意图、释放箱内预留、释放本任务全部空间锁、快照但绝不改背包。
8. 通过 `TaskStateMachine.transition(task, SUSPENDED, ...)` 挂起；`SUSPENDED` 转换保留限时租约，清除 `reserved` 与 `operationId`。
9. 先压入生产恢复帧，再压入需求帧；EAT 在实际消费失败时立即安全交接，不留下“已挂起但没吃到”的半状态。

### 5.2 超时安全交接

- 挂起截止 = `min(now + suspensionLimit, leaseExpireTick)`，有上限，不能无限续租。
- `expireSuspensions()` 对到期的生产恢复帧再次停止导航、释放预留/空间锁，执行 `SUSPENDED → BLOCKED`，`TaskStateMachine` 释放租约与执行者，移除恢复帧。
- 测试用 `FakeClock` 前进 101 tick，断言：任务 `BLOCKED`、`assigneeId == null`、`ClaimTable` 无认领、无残留挂起记录、无生产帧。

### 5.3 恢复前重新验证

`restore(task, RestoreCheck)` 在任何恢复前检查：

- 需求是否仍成立；
- 任务 `taskRevision` 是否等于挂起时版本；
- 目标是否仍是同一 `targetKey`；
- 库存是否仍满足；
- 站位是否仍有效；
- 目标本身是否仍有效；
- 租约令牌是否仍当前且未过期。

任一失败：不恢复旧路径，执行安全交接 `SUSPENDED → BLOCKED` 并释放执行者。若有更高优先级辅助需求仍在栈顶，返回 `WAITING_FOR_HIGHER_NEED`，不改变任务。全部通过才 `SUSPENDED → RUNNING/WAITING` 并清理恢复上下文。

## 6. PlayerParticipation（协议层，不改 GUI）

### 6.1 玩家接手

- 默认 `LEGACY` 拒绝 NEW 玩家管道；测试中先显式 `setTownMode(..., NEW, ...)`。
- 接手前要求任务有当前 NPC 认领与 `targetKey`；先取得 `TargetKeyLockTable` 的玩家写锁，owner 为 `player:<playerId>:<taskId>`，保证同一玩家不同任务可独立释放。
- 通过 `TaskStateMachine.transition(task, BLOCKED, "player ... took over ...")` 撤销 NPC 认领、清执行者、清箱内预留；任务在玩家持有期间不是 `OPEN`，原始 `ClaimTable.claim()` 无法重新认领，避免 NPC/玩家双写。
- 记录 `PlayerWorkClaim`：任务、玩家、目标锁 owner、`revokedClaimEpoch`、接手后的任务版本、tick。
- NEW 参与管道提供受保护的 NPC 申领入口 `claimAsNpc`：先检查玩家目标锁与玩家-owned 任务，再委托 `TaskStateMachine.claim`；测试中同一 `targetKey` 的 NPC 申领被 `TARGET_LOCKED` 拒绝，且不留下隐藏租约。真实 NPC 调度器必须走这个受保护入口或等价检查，不能直接绕过目标锁。
- 玩家释放时释放目标锁，`BLOCKED → OPEN`，NPC 可重新认领。
- 第二个玩家对同一 `targetKey` 接手会被目标锁拒绝，且冲突方任务保持原状态。

### 6.2 贡献只记一次

- `ContributionBoard` 以 `targetKey` 为键，第一次 `markOnce` 返回真，后续返回假。
- `recordContribution` 还要求：玩家仍持有该任务接手、任务版本未变、目标未变、`ClaimTable` 中无 NPC 认领。任一不满足拒绝，绝不与 NPC 双写。
- 测试断言：首次记录成功，第二次失败，`contributionCount(targetKey) == 1`；贡献者仍为 `alice`。
- 该标记是内存施工/任务板标记；本步没有写真实蓝图进度。

### 6.3 玩家供料与缺料解除

- `depositMaterial` 只向真实 `ItemInventory` 记账：`Ledger.credit(operationId, taskId, "player:<id>", destination, ...)`；同一 `operationId` 重放不重复加物品。
- 任务处于 `BLOCKED`、物品匹配、真实库存数量覆盖任务需求、且目标未被玩家占锁时，执行 `BLOCKED → OPEN`，解除缺料阻塞。
- 测试断言：先供 2 个石头仍 `BLOCKED`；再供 2 个后真实库存为 4、任务 `OPEN`、账本 2 条；重放第二条不增加库存或账本；LEGACY 下拒绝，库存仍为 0。

## 7. 测试矩阵

`NeedActivityPrototypeTests` 10 组全部通过，共 135 条断言：

| # | 场景 | 结果 |
|---|---|---|
| 1 | 默认 LEGACY 拒 NEW 需求端点与玩家管道 | PASS |
| 2 | EAT 可打断 WORK；同级/更低不可；DANGER 最高 | PASS |
| 3 | 禁止重复压栈；默认深度 3；深度 2 越界拒绝 | PASS |
| 4 | 打断释放箱内预留/空间锁/旧导航，保留背包 3 个石头 | PASS |
| 5 | 挂起租约超时 → 安全交接 → 释放执行者 | PASS |
| 6 | 需求失效/目标版本变化不盲目恢复；有效上下文可恢复 | PASS |
| 7 | EAT 缺粮阻塞等待供料、不生成面包；真实库存才可吃；缺工具是依赖 | PASS |
| 8 | 辅助需求不产生第二生产租约，epoch 不变 | PASS |
| 9 | 玩家接手撤销 NPC 认领、targetKey 互斥（含受保护 NPC 入口）、贡献只记一次 | PASS |
| 10 | 玩家真实库存供料解除缺料阻塞、账本幂等、LEGACY 拒绝 | PASS |

既有套件结果：

| 套件 | 组数 | 断言 |
|---|---:|---:|
| `logicCore` | 10 | 433 |
| `navClimb` | 10 | 207 |
| `settlement` | 14 | 240 |
| `supplyChain` | 10 | 137 |
| `constructionProto` | 10 | 156 |
| `needActivity` | 10 | 135 |
| `regression` | — | PASS |

## 8. 构建集成与命令

`build.gradle` 新增：

```groovy
tasks.register('needActivity', JavaExec) {
    group = 'verification'
    description = 'Run the pure-logic need activity stack and player participation tests (default LEGACY).'
    dependsOn tasks.named('logicClasses')
    classpath = sourceSets.logic.runtimeClasspath
    mainClass = 'com.civitas.ai.need.NeedActivityPrototypeTests'
    workingDir = layout.buildDirectory.get().asFile
    enableAssertions = true
}
tasks.named('check') { dependsOn 'needActivity' }
```

执行：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore navClimb settlement supplyChain constructionProto needActivity regression
```

结果：`BUILD SUCCESSFUL`；`regression` 输出 `Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence`。

## 9. 受保护文件与限制复核

- 未修改/删除受保护源码：`DevBridge.java`、`CitizenGoal.java`、`MaterialGatherer.java`、`TownManager.java`、`WorkRamp.java`、`RampSmoke.java`、`make-civitas-warm.py`。
- 未修改 `AGENTS.md`、任何 `*_station.json`、门牌相关他人文件。
- 未删除 `WorkRamp`；未改旧路径运行行为；未接管真实世界/`CitizenGoal`；未切换 `NEW`；未改 GUI。
- 未执行 `git reset/checkout/stash`、未 push、未 commit；未启动游戏客户端；未开始第 8 步。
- 新增代码不含 `net.minecraft.*` / `net.neoforged.*` import；需求与玩家管道不生成食物或材料，所有物品增加都来自测试显式放入的真实 `ItemInventory` 或账本 `credit`。

## 10. 未验证项（不得据此宣称已完成实机接管）

1. 未接 `CitizenGoal` / `TownManager` 的真实饥饿、睡眠、雨雪、床、食物容器与实体生命周期；本步是纯逻辑原型。
2. 未接真实导航、真实空间锁、真实方块世界；`NavigationIntentPort` 只记录“停止旧意图”，`SpatialReservationManager` 是内存锁。
3. 未接真实工地箱与 `ContainerPort` 预留；`BoxReservationPort` 是纯端口。`ai.settle.WorldTransactionService.suspend` 可作为后续真实预留释放适配点，但本步未接线。
4. 未接 `WorldTransactionService` 的完整 `VALIDATE → PREPARE → COMMIT → VERIFY → SETTLE`；玩家供料使用共享 `Ledger.credit` 幂等记账，真实容器提交仍需后续适配。
5. 未持久化 `ActivityStack`、挂起租约、玩家目标锁、`ContributionBoard`、`ControlRouter` 开关；读档恢复未验证。
6. 未接 GUI、头顶文字、审批/关闭自动审批；未修改任何界面。
7. 未做多 NPC 长期压力、10/50/100 NPC、MSPT/TPS/存档增长测试；这是第 8 步范围，未开始。
8. 未在真实服务端主线程 tick 上验证；计时使用 `FakeClock`。
9. 严格优先级下 `SHELTER` 不能打断 `EAT`；若未来需要“天气优先于饥饿”的场景，必须通过显式优先级升级规则修改冻结协议，而不是放宽栈检查。

## 11. 完成判定

- [x] 活动栈 + 需求优先级/评估 + 打断协调 + 玩家参与纯逻辑就位。
- [x] 默认 `LEGACY`；NEW 仅在测试显式开启。
- [x] 无凭空食物/材料；缺粮阻塞等待供料。
- [x] `needActivity` 10/10 组、135 断言全绿。
- [x] 既有五套测试 + `regression` 仍绿。
- [x] 受保护源码与他人文件未改；未开客户端；未进第 8 步；未 commit。
- [ ] 真实市民需求/GUI/世界接管：**未做，不在本步宣称范围**。
