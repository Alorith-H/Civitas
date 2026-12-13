# Civitas AI 重构第 1 步：协议冻结

> 文档 ID：`CIVITAS-AI-FREEZE-STEP1-V2`  
> 性质：只冻结协议，不实现、不迁移、不启动游戏客户端。  
> 权威方案：`docs/Civitas-重构后AI状态机逻辑-V2.md`（以下简称 **V2**）。  
> 结论：本文件不修改 V2 的任何方案结论；只把 V2 中已经确定的协议写成可检查、可测试、可交接的冻结条款。

---

## 1. 文档元信息

| 项目 | 内容 |
|---|---|
| 重构步骤 | 第 1 步：协议冻结 |
| 文档性质 | 仅文档；不修改 `.java`、资源、构建脚本、测试代码 |
| 依据 | `docs/Civitas-重构后AI状态机逻辑-V2.md`，重点第 5、6、7、8、9、11、12、14、15、18、19、20 节 |
| 统计时刻 | 2026-12-13 15:57:24（UTC+8） |
| 工作目录 | `C:\Users\28351\Desktop\MinecraftMod` |
| 分支 | `cursor/civitas-continue-8a3a` |
| 基线提交 | `a6b049be9c72eea9113692557b73cfc250cac70a` |
| 工作树状态 | 统计时已有 6 个受跟踪源码改动：`DevBridge.java`、`CitizenGoal.java`、`MaterialGatherer.java`、`TownManager.java`、`WorkRamp.java`、`RampSmoke.java`；另有未跟踪 `make-civitas-warm.py`、`DSH_TASK_FREEZE.md`、V2。本文件统计的是**当前工作树内容**，不是 V2 开头引用的旧约数 |
| 行数统计口径 | 对每个文件执行 `(Get-Content -LiteralPath <file>).Count`，包含空行与注释；不沿用“约 5829 / 约 3061 / 约 770”等旧统计 |
| 冻结范围 | 任务生命周期、市民三轴、施工对象模型、tick 顺序、依赖与需求、认领租约、导航与攀爬、临时通道、世界结算与账本、失败恢复、存档、新旧控制权、差异登记、阶段门禁 |
| 非冻结范围 | 具体 Java 接口签名、具体类文件拆分、数值调参最终值、UI 视觉、建筑/蓝图/经济系统重写、第 2 步实现 |
| 密钥与外部系统 | 本步骤未读取或写入任何 API key；未启动游戏客户端；未 push；未使用 Grok Build |

### 1.1 协议优先级

1. **V2 是唯一方案权威。**
2. 本文件只补充 V2 未展开的执行协议、字段语义、状态守卫和验收口径。
3. 本文件与 V2 冲突时，以 V2 为准，并在第 16 节登记；不得用当前代码反向修改方案。
4. 当前代码只是“现状证据”，不是协议来源。

### 1.2 冻结的含义

- 冻结的是**行为协议**，不是某个类的实现方式。
- 第 2 步可以在不接 Minecraft 世界的前提下，按本文件实现纯逻辑核心和单元测试。
- 第 2 步不得因为旧代码已有某种写法，就降低 V2 的约束。
- 任何对状态集合、租约语义、唯一入口、物品守恒、临时通道、阶段门禁的改动，都必须先改 V2 或建立新的冻结版本，不能在实现中静默改变。

### 1.3 术语

| 术语 | 含义 |
|---|---|
| 任务 / Task | 任务板上可调度、可认领、可保存的最小生产或辅助工作单元 |
| 工作包 / WorkPackage | 一组相邻且工序兼容的施工格，是施工任务的认领和游标单位 |
| 单格操作 / BlockOperation | 对一个目标格的一次可独立校验、独立结算的放置/拆除/清理操作 |
| 生产租约 / Production Lease | 一名市民对一项生产任务的唯一有效执行权 |
| 辅助动作 | EAT、SLEEP、SHELTER 等需求动作；可挂起主任务，但不能成为第二个生产租约 |
| 目标键 / targetKey | 维度 + 方块坐标；用于建造、拆除、玩家接手的互斥 |
| 结算 / Settlement | 对世界状态和库存变化执行可验证、可记账的提交 |
| 临时通道 | 工地共享的脚手架、梯子或兜底垫块，不是市民私有的临时状态 |

---

## 2. 当前代码真实现状

### 2.1 重新统计的行数与包路径

以下为本次重新打开文件统计的结果。合计 12 个文件、**12,432 行**。

| 文件 | 包路径 | 真实行数 | 统计时主要角色 |
|---|---|---:|---|
| `CitizenGoal.java` | `com.civitas.entity` | **5,828** | 市民唯一大状态机、决策、移动、施工、采集、需求、临时垫块 |
| `TownManager.java` | `com.civitas.town` | **3,097** | 城镇主循环、岗位/住房、材料统计、紧急补给、玩家工作、GUI 快照 |
| `ConstructionManager.java` | `com.civitas.city` | **769** | 施工切片、认领、租约、推进、不可达重试、玩家/工人目标读取 |
| `SiteBoard.java` | `com.civitas.city` | **83** | 工地共享任务的短锁、工作台计数 |
| `SupplyBoard.java` | `com.civitas.town` | **256** | 专岗供给请求的发布、认领、完成清理 |
| `WorkRamp.java` | `com.civitas.town` | **407** | 旧木板施工楼梯的规划、延长、行走、回收与持久化 |
| `MaterialGatherer.java` | `com.civitas.entity` | **946** | 材料谱系、配方/熔炼推演、采集目标、现场合成/熔炼 |
| `BuildTask.java` | `com.civitas.city` | **53** | 施工切片 DTO 与 NBT 存取 |
| `TownStorage.java` | `com.civitas.town` | **522** | 真实容器读写、插入/取出、仓库/工地箱索引 |
| `TownSavedData.java` | `com.civitas.town` | **123** | 世界级城镇 SavedData 入口 |
| `CitizenBlocks.java` | `com.civitas.entity` | **311** | 市民唯一的方块可达/视线/破坏/放置工具类 |
| `TravelProgress.java` | `com.civitas.entity` | **37** | 每 20 tick 的移动采样与侧移/重算/换目标判定 |

为理解现状另核读的支撑文件：`BuildingInstance.java` 361 行、`Town.java` 660 行、`CitizenEntity.java` 542 行、`SupplyRequest.java` 154 行、`FetchPlanner.java` 76 行。

> 注意：`ConstructionManager.java`、`SiteBoard.java`、`BuildTask.java` 的真实包是 **`com.civitas.city`**，不是 `com.civitas.town`。`CitizenBlocks.java`、`TravelProgress.java` 在 **`com.civitas.entity`**。

### 2.2 `CitizenGoal.java`：27 个混合状态

- 类入口：第 81 行，`public final class CitizenGoal extends Goal`。
- 状态枚举：第 5781～5808 行，`private static enum State`，共 **27 个**常量：
  `IDLE`、`MOVING_EAT`、`EATING`、`MOVING_SLEEP`、`SLEEPING`、`MOVING_WORK`、`WORKING`、`MOVING_HAUL_PICKUP`、`MOVING_HAUL_DROP`、`MOVING_WANDER`、`WANDERING`、`STUCK`、`MOVING_MATERIALS`、`MOVING_CRAFT`、`MOVING_BUILD_STEP`、`MOVING_BUILD_FETCH`、`MOVING_SITE_PULL`、`MOVING_GATHER`、`MOVING_BLOCK`、`MOVING_DEPOSIT`、`MOVING_MERCHANT_PICKUP`、`MOVING_MERCHANT_DROP`、`MOVING_MERCHANT_BANK`、`MOVING_SCOUT`、`MOVING_DIG`、`MOVING_PICKUP`、`GATHERING`。
- 构造函数在第 199 行，`setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK))`，直接占用移动和视角。
- 主 tick 在第 249 行：先维护需求，再按 `State` 分支；`SLEEPING`、`EATING`、`STUCK`、`WANDERING`、`GATHERING`、`WORKING` 与移动分支并列处理。
- 选择入口在第 353 行 `chooseNext`：依次处理垫块回收、觅食、拾取、脱困、躲雨、职业分支、工地工作、闲逛/睡觉。
- 移动入口：第 2414 行 `startTravel`、第 2425 行 `beginMove`、第 2463 行 `repath`、第 2592 行 `tickTravel`、第 2832 行 `arrive`。
- 直接移动控制：`getNavigation().moveTo(...)`、`getNavigation().stop()`、`getMoveControl().setWantedPosition(...)`、`getJumpControl().jump()`、`getNavigation().createPath(...)` 均可在本类出现；例如第 2469、2474、2625、2730、5205、5231、5499 行。没有 `NavigationAdapter`。
- 施工选择：第 1078 行 `chooseBuildStep`；先让所有仍非 retiring 的 `WorkRamp` 进入回收，再通过 `ConstructionManager.ensureTasks`、`claim`、`nextOpen` 取得 `BuildTask` 和当前目标。
- 施工认领释放：第 1294 行 `releaseClaims` 只遍历 `Town.buildings` 并调用 `ConstructionManager.release`；不释放 `SiteBoard`、`SupplyBoard` 或其他锁。
- 旧楼梯：第 856 行 `startRamp` 现在只把已有且未 retiring 的木板梯转入回收；第 947 行 `workRamp` 仍保留“非 retiring 时放置 `OAK_PLANKS`”的完整分支（第 1060～1068 行），也保留 `extend`、`walkRamp` 和“搭设施工楼梯 / 沿施工楼梯登高”等文案。
- 登高：第 5242 行 `CLIMB_PRIORITY` 为脚手架、梯子、泥土、圆石；第 5323 行 `prepareHighAccess`；第 5350 行 `tryScaffold`；第 5392 行 `placeLadderToward`；第 5435 行 `placeScaffoldingToward`；第 5487 行 `planWorkStep`；第 5559 行 `cleanupClimbPads`。
- 临时垫块：`climbPads`、`padMaterials`、`padSites` 是**每个市民自己的**字段（第 134～143 行）；`savePads` 最多保存 16 个（第 145～157 行）；放置上限为 3 个（第 5489 行）；回收按 Y 降序（第 5564 行），会避开脚下方块，但仍不是工地共享通道账本。
- 直接补给：第 5302～5315 行在无脚手架/梯子且供给失败时直接生成 8 个 `SCAFFOLDING` 放入市民背包，注释明确称“Stage-1 climb kit”。这与 V2 的“不得凭空补材料”冲突。
- 其他混合职责：拾取、砍树/挖矿、合成/熔炼、工地取料、仓库搬运、市场、存料、梯子/垫块、玩家可见 `activity` 字符串全部在同一个类中。

### 2.3 `TownManager.java`：城镇主循环与补给旁路

- 类入口：第 38 行。
- 城镇 tick：第 1072 行 `tick` 按 `20 / DEV_SPEED` 取模，不是每个游戏 tick 都执行。
- 城镇内部 tick：第 1087 行 `tickTown`，负责容器维护、紧急食物、装饰补给、围栏/工地箱、提案审批、规划、生产点维护、工资、住房/岗位、迁移。
- 紧急食物：第 2302 行 `ensureEmergencyFood`；容器为空时向真实容器插入 16 个面包；无容器时可在市政厅旁**新建箱子**并放入面包和掉落 4 个面包（第 2334～2357 行）。
- 装饰补给：第 2366 行 `ensureDecorSupplies`，按 `ConstructionManager.outstanding` 需要直接向工地箱插入花盆和虞美人。
- 腾空位：第 2398 行 `freeSlotsForFood` 直接把泥土、圆石、木板、原木、云杉台阶等设为 `ItemStack.EMPTY`，没有掉落、没有账本。
- 材料统计：第 2435 行 `missingMaterials` 以当前工地箱 + 仓库的实时数量计算；没有预留、在途、已承诺产出的统一扣除。
- 玩家工作：第 1893 行 `playerWork`；FARM 分支直接生成 2 个小麦（第 1916 行）；SMELT 分支从仓库取出原料后直接生成成品、不核对燃料和真实炉子（第 2047～2078 行）。
- 物资写入：第 1604 行 `addStockToTown` 直接插入工地箱/仓库，失败则掉落到世界；没有来源账本。
- 建城启动物资：第 216 行 `seedStarterStock` 一次性写入大量木材、石料、食物、工具等；这是建城引导路径，不是运行时采集/生产路径，也没有统一账本。
- 岗位/住房：第 1384 行 `assignJobs`、第 1360 行 `assignHomes`；`syncCitizen` 第 965 行把实体状态同步到 `CitizenRecord`，其中 `activity` 只是显示字符串。
- 完工：第 1556 行 `onBuildingCompleted` 直接改建筑状态，并让 `WorkRamp` 进入回收。

### 2.4 `ConstructionManager.java`：切片认领，但没有工作包/单格操作

- 类入口：第 20 行，包 `com.civitas.city`。
- 任务生成：第 99 行 `ensureTasks`，按 `phase + floorDiv(x,4) + floorDiv(z,4)` 分成 `BuildTask`；每片大小不固定，通常是一个 4×4 水平区域在当前工序内的格子。
- 认领：第 342 行 `claim`；租约为 `now + 400L`（第 397 行），没有 `claimEpoch`、`taskRevision`、`leaseExpireTick` 命名，也没有全局一人一租约索引。
- 释放：第 160 行 `release` 只清 `BuildTask.claim` 和 `claimUntil`。
- 当前目标：第 647 行 `nextOpen` 会跳过已经满足的世界格并推进游标；第 659 行 `completeAt` 按位置找头切片并推进。
- 不可达：第 612 行 `noteUnreachable` 清认领、设置 400 tick 的 `retryAfter`、把头格轮转到末尾。
- 阶段：第 73 行 `PHASES`；第 704 行 `openPhase` 取第一个仍有未完成任务的阶段。
- 没有 `WorkPackage`、`BlockOperation`、`operationId`、`targetKey`、`blockedReason`、`retryBudget` 或结算账本。
- `BuildingInstance` 还保留 `workClaimCitizen`（仅第 1470 行用于优先级参考，没有真正赋值/释放流程）、`stationLock`（60 tick 站点锁）等旧锁；这些是额外的历史锁，不等同于 V2 的 ClaimManager。

### 2.5 `SiteBoard.java` 与 `SupplyBoard.java`

**`SiteBoard.java`（83 行，`com.civitas.city`）**

- 第 15 行类入口；第 19 行 `claim`，按 `BuildingInstance.taskOwner` / `taskUntil` 做短锁。
- 锁过期后可以被其他市民覆盖；没有显式 `release` 方法，也没有 epoch、revision、任务状态。
- 第 33 行 `countTables`、第 67 行 `held` 负责共享工作台计数。

**`SupplyBoard.java`（256 行，`com.civitas.town`）**

- 第 17 行类入口。
- 第 58 行 `requestIfSpecialist`：同一物品已有未完成请求时直接复用；请求种类由 `SupplyRequest.Kind` 决定。
- 第 107 行 `claimNext`：只在 `claimedBy` 指向的市民死亡/不存在时允许改派；没有租约到期时间。
- 第 141 行 `findClaimed`；第 194 行 `pruneDone`，只删除 `DONE` 并限制最多保留 32 条。
- `SupplyRequest.Status` 是 `OPEN/NEED_INPUT/PRODUCING/READY/DONE`，这是**生产请求状态**，不是 V2 的任务生命周期，也没有 `BLOCKED/WAITING/SUSPENDED`。

### 2.6 `WorkRamp.java`：旧木板施工楼梯仍完整存在

- 第 15 行类入口；第 16 行 `MATERIAL = "minecraft:oak_planks"`。
- 第 77 行 `acquire`：市民租约 180 tick；第 87 行 `retire`；第 90 行 `next` 在回收时倒退。
- 第 117 行 `plan`：从已完工楼板向下规划整跑楼梯；第 173 行 `extend`：最多 40 格，绕开蓝图格；第 229 行 `waypoint`：给导航提供分段路点；第 273 行 `workStand`、第 284 行 `accessStand`。
- 第 345 行 `placed` 推进已建格；第 351 行 `removed` 回退；第 356 行 `inspect` 检查损坏。
- 第 366 行 `save`、第 377 行 `load` 把 cells/built/retiring 等持久化到 `BuildingInstance`。
- 标准 live 流程在 `CitizenGoal.chooseBuildStep` / `startRamp` 中会先 `retire()`，所以“新建木板梯”在当前正常路径上被调用纪律压制；但 `workRamp` 内仍有非 retiring 的木板放置分支，`approachPoint` 也仍可能调用 `ramp.waypoint`。因此这是**部分对齐 + 旧路径残留**，不是机制性禁止。

### 2.7 `MaterialGatherer.java`：材料推演与实际库存修改混在一起

- 第 28 行类入口。
- 第 59 行 `resolve`、第 112 行 `craftIngredients`、第 242 行 `planSupply`：递归推演“已有/合成/熔炼/采集”，深度上限 8，并做简单 visiting 检测。
- 第 313 行 `advanceInventorySteps` 直接修改市民背包；第 378 行 `tryFieldSmelt`、第 618 行 `tryFieldCraft` 在背包内完成转换。
- 第 409 行 `findTarget` 等负责世界采集目标。
- 没有账本、operationId、配方余物/燃料核对、失败恢复；推演和实际扣料不是同一事务。

### 2.8 其余冻结对象

**`BuildTask.java`（53 行，`com.civitas.city`）**

- 字段仅：`phase`、`steps`、`claim`、`claimUntil`、`retryAfter`、`done`（第 12～18 行）。
- `save/load` 只持久化这些字段（第 20、39 行）。
- 没有 `taskId`、`status`、`taskRevision`、`claimEpoch`、`workPackageCursor`、`operationId`、`blockedReason`、`schemaVersion`。

**`TownStorage.java`（522 行，`com.civitas.town`）**

- 第 26 行类入口；第 56 行 `ContainerSlot`；第 143 行 `fetchFrom`；第 392 行 `insert`；第 437 行 `extract`；第 470 行 `withdrawToInventory`。
- 直接对真实 `Container` 读写；调用方负责是否预留、是否回滚；没有事务、账本、幂等 operationId。
- 第 135 行 `isReserved` 仅跳过自定义命名物品，不等同于任务级预留。

**`TownSavedData.java`（123 行，`com.civitas.town`）**

- 第 21 行类入口；`DATA_NAME = "civitas_towns"`；第 32 行 `load`、第 42 行 `save`。
- 只汇总 `Town.save()`；没有世界级 SchemaVersion、任务/依赖图/结算意图/临时通道账本段。

**`CitizenBlocks.java`（311 行，`com.civitas.entity`）**

- 第 25 行类入口；第 26 行 `REACH = 4.5`；第 31 行 `inReach`；第 101 行 `clearSight`；第 222 行 `destroy`；第 263 行 `place`。
- 第 281 行 `claimBreak` / 第 293 行 `releaseBreak` 是单方块内存锁，不是任务租约。
- `destroy` 先算 drops，再 `level.destroyBlock(pos, false, citizen)`，再把 drops 放入背包/掉落；**没有统一账本**，且世界修改、物品归属、任务完成判定分散在调用方。

**`TravelProgress.java`（37 行，`com.civitas.entity`）**

- 第 4 行类入口；`Action` 为 `CONTINUE/SIDESTEP/REPATH/RETRY_TARGET`；第 16 行 `sample`。
- 以 20 tick 为采样步长；40 tick 侧移、80 tick 重算、100 tick 换目标；没有 `taskId/claimEpoch/taskRevision` 令牌，也没有目标格占用检查。

### 2.9 现状结论

当前代码仍是“一个 Goal 大状态机 + 多套局部锁 + 直接世界/库存修改”的结构：

- 决策、认领、移动、站位、施工、临时通道、物品变化没有唯一所有者；
- 施工有切片但没有工作包/单格操作模型；
- 存在至少三套主要认领（ConstructionManager、SiteBoard、SupplyBoard），另有 WorkRamp 180 tick 租约、SitePlots 60 tick `stationLock`、CitizenBlocks `BREAKING` 单格锁等微锁；
- 同一市民是否只有一个生产租约，没有全局双向索引来强制；
- 导航没有唯一入口，施工没有 `NavigationAdapter/ClimbController`；
- 临时通道是“每个市民的垫块列表”，不是工地共享资源；
- 物品变化没有统一事务和账本，并存在多处直接生成/清除物品的补救路径。

---

## 3. 任务生命周期与允许转换

### 3.1 任务最小记录

每项任务至少包含以下字段。字段名可以在第 2 步按 Java 习惯调整，但语义不得减少。

| 类别 | 字段 |
|---|---|
| 身份 | `taskId`（稳定唯一）、`townId`、`type`、`parentTaskId`（可空） |
| 目标 | `buildingId`（可空）、`targetKey` / `targetPos`（可空）、`dimensionId`、`itemId`、`count` |
| 调度 | `priority`、`source`（规划/施工/物流/需求/玩家）、`createdTick`、`updatedTick`、`deadlineTick` |
| 状态 | `status`、`phase`、`assigneeId`、`blockedReason`、`failCount`、`lastFailReason`、`cooldownUntil` |
| 依赖 | `dependencyIds`、依赖消费者/引用计数（由依赖图维护） |
| 租约/版本 | `claimEpoch`、`taskRevision`、`leaseExpireTick`、`ownerSystem`（`LEGACY`/`NEW`） |
| 资源 | `reserved`（任务预留的容器物品及来源）、`workPackageCursor`（施工任务）、`operationId`（当前操作） |
| 存档 | `schemaVersion` |

### 3.2 状态与租约

| 状态 | 是否有有效认领/租约 | 允许转换 |
|---|---|---|
| `OPEN` | 无 | `CLAIMED`、`BLOCKED`、`SUCCESS`、`CANCELLED`、`FAILED` |
| `CLAIMED` | 有 | `RUNNING`、`OPEN`、`BLOCKED`、`SUSPENDED`、`SUCCESS`、`FAILED`、`CANCELLED` |
| `RUNNING` | 有 | `WAITING`、`BLOCKED`、`SUSPENDED`、`OPEN`、`SUCCESS`、`FAILED`、`CANCELLED` |
| `WAITING` | 有，短时 | `RUNNING`、`BLOCKED`、`SUSPENDED`、`OPEN`、`SUCCESS`、`FAILED`、`CANCELLED` |
| `BLOCKED` | 无 | `OPEN`、`SUCCESS`、`FAILED`、`CANCELLED` |
| `SUSPENDED` | 有，限时 | `RUNNING`、`WAITING`、`BLOCKED`、`OPEN`、`SUCCESS`、`FAILED`、`CANCELLED` |
| `SUCCESS` / `FAILED` / `CANCELLED` | 无 | 无（终态） |

说明：

- `OPEN` 表示可被调度，不等于已经满足全部前置条件；依赖未满足时应保持 `BLOCKED` 或在认领前重新聚合。
- `BLOCKED` 是任务状态，不是市民状态；进入 `BLOCKED` 必须释放执行者，不能占着市民原地等待。
- `WAITING` 只用于短暂占位冲突、短时外部等待；超过短等待预算必须转 `BLOCKED` 或 `SUSPENDED`，并释放相应资源。
- `SUSPENDED` 用于需求/天气/临时避险等可恢复挂起；保留限时租约，但必须有上限，超时安全交接。
- `CLAIMING` 是同步申领动作，不是长期状态，不进入状态表。

### 3.3 转换守卫与原子性

所有转换必须通过 `TaskStateMachine`，并带原因、版本和资源释放规则；不允许调用方直接改 `status` 字段。

1. **`OPEN → CLAIMED`**：必须在服务端主线程原子完成“任务无认领 + 市民无生产租约 + 冷却已过 + 目标仍有效”的检查；成功时 `claimEpoch++`、写入 `assigneeId`、`leaseExpireTick`。
2. **`CLAIMED → RUNNING`**：执行器完成站位/依赖预检并开始首个动作；失败则回 `OPEN` 或 `BLOCKED`，不得留下半启动导航。
3. **`RUNNING ↔ WAITING`**：仅因短暂占位、容器瞬时满、短时让行等；必须有等待上限。
4. **`RUNNING/WAITING → SUSPENDED`**：只能由更高优先级需求/危险/天气流程在安全边界发起；保留任务、背包材料和限时租约，释放箱内预留与不再使用的空间锁。
5. **`CLAIMED/RUNNING/WAITING/SUSPENDED → BLOCKED`**：前置缺失（材料、工具、工作站、依赖、通道未完成、区块未加载等）；必须先安全交接再清租约。
6. **`BLOCKED → OPEN`**：依赖完成、材料到位、世界变化或冷却提前解除后，由依赖/需求事件唤醒；不得由市民在移动中随意重选。
7. **`ANY → SUCCESS`**：必须有结果校验证据；施工至少满足目标世界状态/单格结算校验，物品任务至少满足真实库存转移校验。
8. **`ANY → CANCELLED`**：目标失效、玩家取消、建筑取消、任务被替换；取消不得重复结算。
9. **`ANY → FAILED`**：重试/恢复预算耗尽、循环依赖不可解、永久不可达等；必须保留可解释原因。
10. **终态不可复活**：需要继续做同样工作时创建新任务，不复用旧 `taskId`。

### 3.4 终态释放顺序

进入 `SUCCESS/FAILED/CANCELLED` 时，按以下顺序释放，任何一步失败都不能让任务重新变成可执行：

1. 在安全边界停止导航/攀爬直驱，作废该任务的 `operationId` 与导航令牌。
2. 释放站位、床、工作站、容器交互点、通道入口等空间预留。
3. 释放箱内 `reserved`；背包中已领取材料按 V2 处理，不得复制或丢弃。
4. 登记退料/托管义务；需要归库的通过 `DEPOSIT_ITEM`，未完成前保持可追踪。
5. 解除依赖边、消费者引用；只取消没有其他消费者的子任务。
6. 清除双向认领索引和租约；`claimEpoch` 不再复用。
7. 写账本/审计记录，更新 GUI 原因。
8. 发布依赖唤醒事件。

### 3.5 版本与令牌

- `taskId` 在任务生命周期内稳定。
- `claimEpoch` 初始为 0；每次被认领、改派、玩家接手、系统切换时递增；租约续期**不**递增。
- `taskRevision` 在任何使旧执行上下文失效的变化时递增：目标/站位、阶段、工作包游标、依赖集合、预留集合、关键数量、世界结算前提。状态迁移也可以递增，便于拒绝旧回调。
- `operationId` 每次世界/库存操作唯一；同一 `operationId` 不得重复扣料或重复放置。
- 所有导航、空间预留、动作回调、结算都必须携带并校验 `taskId + claimEpoch + taskRevision + leaseExpireTick`（必要时加 `operationId`）。任一不匹配，返回 `STALE_TOKEN`，不产生世界修改。

### 3.6 一人一个生产租约

- 一个市民在任务板上最多一个有效**生产**租约。
- 辅助任务（EAT/SLEEP/SHELTER）不构成第二个生产租约；它们只能挂起主任务或借用同一 ActivityStack 的恢复上下文。
- `ClaimManager` 同时维护 `byCitizen` 和 `byTask` 双向索引；认领和释放必须在同一主线程原子更新。
- 市民被死亡、移除、卸载、切换控制权时，生产租约必须按第 15 节规则处理，不能留下无人负责但不可再认领的任务。

---

## 4. 市民三轴

### 4.1 三个正交轴

| 轴 | 取值 | 语义 |
|---|---|---|
| `ActivityMode` | `IDLE`、`WORK`、`NEED`、`RECOVERY` | 当前处于空闲、生产工作、生理/天气需求、恢复/避险 |
| `ActionState` | `NONE`、`MOVING`、`ACTING`、`WAITING` | 当前动作层的即时状态 |
| `LifecycleState` | `LOADED`、`UNLOADED`、`DEAD`、`REMOVED` | 实体的生命周期状态 |

三轴正交，不允许用一个枚举同时表达“去哪”“做什么”“是否加载”。

### 4.2 组合约束

| 组合 | 是否允许 | 说明 |
|---|---|---|
| `IDLE + NONE + LOADED` | 允许 | 可评估需求/领取任务 |
| `WORK + MOVING/ACTING/WAITING + LOADED` | 允许 | 必须持有一个生产租约或处于其安全交接阶段 |
| `NEED + MOVING/ACTING/WAITING + LOADED` | 允许 | 可挂起主任务，不得领取第二个生产任务 |
| `RECOVERY + MOVING/ACTING/WAITING + LOADED` | 允许 | 脱困、避险、退料、恢复；不得伪装成生产 |
| `UNLOADED + NONE` | 允许 | 不推进动作；租约只能按宽限规则保留 |
| `DEAD/REMOVED + NONE` | 允许 | 立即停止动作，按死亡/移除流程释放和结算 |
| 非 `LOADED` 却 `MOVING/ACTING` | 禁止 | 未加载实体不能推进世界动作 |
| `WORK + NONE + LOADED` | 仅限同步交接窗口 | 不得长期停留；应尽快进入动作或释放 |

### 4.3 ActivityStack

- 保存有限的恢复上下文，例如 `WORK → EAT → SHELTER`。
- 初始深度上限建议 3，最终由测试调整；禁止重复压入同一需求。
- 栈只保存恢复所需上下文，不产生第二个生产租约。
- 只允许更高优先级打断；打断必须发生在单次世界结算的安全边界。
- 恢复前重新验证需求、任务版本、目标、库存和站位；不得盲目恢复旧路径。
- 食物只能来自真实库存或生产，不能由需求系统凭空生成。

### 4.4 显示字段

`CitizenRecord.activity`、市民头顶文字、GUI 文本只能从三轴和当前任务派生，不能作为权威状态。旧代码的 `activity` 字符串可以作为 LEGACY 兼容显示，但 NEW 控制权下不得用它驱动决策。

---

## 5. `ConstructionJob → WorkPackage → BlockOperation`

### 5.1 三层对象

| 层 | 职责 | 不负责 |
|---|---|---|
| `ConstructionJob` | 建筑/升级的施工域对象：蓝图版本、工序、材料清单、总进度、完工判定 | 谁去、怎么走、临时通道 |
| `WorkPackage` | 一组相邻、工序兼容的待施工格；任务板认领和游标单位 | 绕过单格校验、批量扣料 |
| `BlockOperation` | 单个目标格的一次放置/拆除/清理/校验操作 | 改派其他任务、修改市民路径 |

### 5.2 `ConstructionJob`

至少包含：

- `jobId`、`townId`、`buildingId`、`dimensionId`；
- `blueprintVersion`、`phase`、`jobStatus`；
- 目标格集合/工序计划、材料清单、工序依赖；
- `totalOperations`、`completedOperations`、`schemaVersion`；
- 完工判定必须逐格验证，不得只信旧 `done` 标志或计数器。

施工域只发任务，不直接移动市民、不直接改变市民状态。

### 5.3 `WorkPackage`

- 初始建议 8～32 个相邻且工序兼容的格；最终值由测试调整，不是方案变更。
- 字段至少包含：`packageId`、`jobId`、`targetKeys`、`phase`、`priority`、`dependencyIds`、`claimEpoch`、`taskRevision`、`leaseExpireTick`、`workPackageCursor`、`blockedReason`、`retryBudget`、`schemaVersion`。
- 一个工作包由一名市民持有一个有效生产租约；同一建筑的其他市民可以持有其他不重叠工作包。
- 工作包内每格仍独占修改权；不得因为整包已认领就跳过单格目标锁。
- 包可因不可达/材料/站位失败而拆分或跳过已记录格，但不得把失败格直接标记为完成。

### 5.4 `BlockOperation`

字段至少包含：

- `operationId`、`taskId`、`packageId`、`targetKey`；
- `operationType`（`PLACE`/`BREAK`/`CLEAR`/`VERIFY` 等）；
- `expectedState`、`requiredItemId`、`count`；
- `stand` / 到达条件、`accessRef`（若需登高）；
- `status`、`retryBudget`、`failReason`；
- `claimEpoch`、`taskRevision`。

单格执行阶段固定为：

`CHECK → ENSURE_ITEM → RESOLVE_STAND → PREPARE_ACCESS（必要时）→ MOVE → ACT → VERIFY → SETTLE`

规则：

1. `CHECK` 再次读取世界；若格已经是目标状态，直接 `SUCCESS`，不扣料。
2. `ENSURE_ITEM` 只从真实库存/任务预留取得；缺料转 `BLOCKED`，不生成材料。
3. `RESOLVE_STAND` 不得选到其他活跃 `BUILD_BLOCK` 的目标格。
4. 单格失败可跳过并记录待处理格，但不得虚报完工。
5. `VERIFY` 必须验证实际方块/库存结果，`SETTLE` 才能推进 `workPackageCursor`。
6. 同一格同一时刻最多一个有效操作；建造、拆除、玩家接手通过同一 `targetKey` 互斥。
7. 最后一格必须能结算；若最后一格无法完成，任务停在 `BLOCKED` 或 `FAILED`，给出原因，不能显示“接近完工但永远不结束”。

### 5.5 当前 `BuildTask` 与目标模型的差别

当前 `BuildTask` 是“按 4×4 区域和工序分片的步骤索引列表”，没有工作包游标、单格 operationId、目标锁和结算证据。迁移时不能靠给 `BuildTask` 无限加字段来冒充新模型；应由 `WorkPackage`/`BlockOperation` 承接，旧结构只作为旧存档读取和 LEGACY 路径。

---

## 6. 每 tick 固定顺序

服务端主线程每 tick 按以下顺序推进。异步计算只返回带版本的建议，不得直接改权威状态。

1. **调度器阶段**：处理实体加载/卸载/死亡/移除事件、租约过期、依赖唤醒，并在预算内发布新任务。租约过期必须先于市民动作校验。
2. **市民校验**：校验 `LifecycleState`、`claimEpoch`、`taskRevision`、`leaseExpireTick`；失效则停止旧动作，登记退料/托管义务，不继续执行旧回调。
3. **需求阶段**：先处理立即危险，再处理紧急生理需求；普通需求按 UUID 错峰评估，使用迟滞阈值，避免每 tick 抖动。
4. **活动栈阶段**：推进栈顶；若等待外部依赖超过短等待预算，安全交接并进入 `BLOCKED`，释放执行者。
5. **导航/动作阶段**：只推进唯一导航请求，或结算一次动作；同一 tick 不重复提交同一操作。更换目标前先停止旧路径。
6. **空闲市民阶段**：优先完成必要退料/归库，再领取 `OPEN` 任务；不得在移动途中无故重新选任务。
7. **展示阶段**：从权威状态生成 GUI、头顶文字和调试信息；展示层不回写决策状态。

补充约束：

- 固定顺序是“阶段顺序”，不是“所有任务每 tick 都跑一遍”；预算和分片由调度器控制。
- 任何世界修改、库存转移、方块放置/破坏都必须在主线程的安全边界执行。
- 旧回调必须验证租约和动作序号；失败返回 `STALE_TOKEN`，不得“尽力继续”。
- `WAITING`、`SUSPENDED` 的计时使用服务器统一 tick，不使用客户端 tick。
- 同一实体每 tick 最多一个 MOVE/LOOK/JUMP 所有权；FloatGoal、OpenDoorGoal 等不得绕过仲裁。

---

## 7. 依赖图、需求聚合与阻塞释放

### 7.1 `TaskDependencyManager`

- 维护有向无环依赖图；边表示“消费者任务依赖供给/前置任务”。
- 支持共享依赖与多消费者；依赖节点记录消费者引用计数。
- 新增依赖前检测环路，限制依赖深度和重规划次数；不可解时报告缺失的基础资源/永久循环原因。
- 主任务 `BLOCKED` 时释放执行者，不要求 NPC 原地等待。
- 共享供料任务只在最后一个消费者撤销且无独立需求时取消；不得因为一个消费者取消就误删其他消费者的供给。
- 无人认领的简单子任务可原子撤销后内联执行，但不得绕过依赖检测或产生第二个生产租约。
- `BLOCKED` 的原因应可解释：缺材料、缺工具、缺工作站、通道未完成、区块未加载、依赖循环、目标失效等。

### 7.2 `DemandAggregator`

- 需求键至少包含：城镇、物品/组件、目的地、需求优先级。
- 汇总毛需求，扣除可分配库存、已承诺且未重复计入的在途产出、任务预留。
- 同一需求键只产生一个有效供给任务；禁止每个建筑工重复发布相同生产需求。
- 需求聚合不直接移动市民，也不直接改任务目标；只输出需求/候选任务给调度器。
- 在途产出不能被多个消费者重复计入；玩家取走预留后要干净地重算或等待供料。

### 7.3 `ProductionPlanner`

- 展开配方、工具、工作站、燃料、余物依赖；缺可用配方或资源来源时报告阻塞。
- 合成/熔炼必须能解释输入、输出、余物、燃料和容量。
- 计划是建议，不是世界操作；实际扣料必须走 `WorldTransactionService`。

### 7.4 阻塞时的释放

进入 `BLOCKED` 前必须完成安全交接：

1. 停止导航/攀爬，作废该任务动作令牌。
2. 释放站位、通道入口、工作站、箱内预留等不再需要的锁。
3. 背包中已领取材料保留并登记归属；需要归库的生成 `DEPOSIT_ITEM` 义务，未完成前不得视为可用库存。
4. 清除该市民的生产租约和双向索引。
5. 保留任务、依赖边、失败原因和重试预算。
6. 唤醒调度器，让该市民可以领取其他可执行任务（但不得同时持有第二个生产租约）。

禁止把“市民站着不动”当作阻塞实现。

---

## 8. 认领租约

### 8.1 `ClaimManager` 记录

每条有效认领至少包含：

- `taskId`、`citizenId`；
- `claimEpoch`、`taskRevision`；
- `leaseExpireTick`；
- `ownerSystem`（`LEGACY`/`NEW`）；
- 任务类型、目标键、优先级、创建/更新时间（供索引和调试）。

同时维护：

- `byCitizen`：一个市民最多一个有效生产租约；
- `byTask`：一个任务最多一个认领人；
- `byTargetKey`：一个建造/拆除/玩家目标最多一个有效写锁。

### 8.2 申领流程

1. 调度器筛出 `OPEN`、依赖可满足、冷却已过、目标仍有效的任务。
2. 按城镇、职业、类型、区域索引取候选，评分综合职业匹配、距离、优先级、等待年龄、空间冲突。
3. 主线程原子检查“任务无认领 + 市民无生产租约 + 目标锁可用 + 预留/站位预检”。
4. 成功：`claimEpoch++`、写 `assigneeId`、`leaseExpireTick`、更新双向索引、目标锁/预留。
5. 失败：不改变任务/市民状态，记录拒绝原因，继续下一个候选；不得先占后查。
6. 采用分片轮询和全局预算，避免同一 tick 扫描全部任务/全部市民。

### 8.3 租约与续期

- 普通租约初始值建议 400 tick（与 V2 的卸载宽限一致），作为可配置常量；最终由测试调整。
- 只有当前 `ownerSystem` 的 `ClaimManager` 能在主线程续期；异步任务不能续租。
- 续期保持同一 `claimEpoch`，但必须重新确认任务仍属于该市民、目标未变、没有进入终态。
- `leaseExpireTick` 到期：作废旧令牌、停止动作、释放空间/容器预留、登记退料义务、清双向索引，任务转 `OPEN` 或 `BLOCKED`。
- 过期认领不能被“迟到的回调”复活；迟到回调只能记录 `STALE_TOKEN`。
- `SUSPENDED` 租约必须有上限；超时按 `BLOCKED` 安全交接，不能无限续租。

### 8.4 改派与版本

- 每次改派（包括玩家接手、控制权切换、任务重新分配）递增 `claimEpoch`。
- 目标/阶段/依赖/预留变化递增 `taskRevision`。
- 任何导航、空间预留、容器预留、结算都必须校验令牌；旧 epoch/revision 的请求全部拒绝。
- 改派前必须先撤销旧租约，不能先给新市民再通知旧市民。

### 8.5 一名市民一个生产租约

- `byCitizen` 是硬约束，不是提示。
- 生产任务包括施工、采集、合成、熔炼、搬运、取料、存放、砍树等。
- `EAT/SLEEP/SHELTER` 可以挂起主任务，但不占用第二个生产名额；栈恢复时仍使用原租约或安全重领。
- 玩家不是 NPC 认领人，但玩家接手的目标使用同一 `byTargetKey` 写锁，NPC 不得同时执行。

### 8.6 释放

释放必须由 `ClaimManager.release(taskId, citizenId, epoch, reason)` 完成，不能直接清字段。释放失败（索引不一致）应进入一致性修复队列并告警，而不是静默继续。

---

## 9. `NavigationAdapter` 唯一入口与 `ClimbController`

### 9.1 唯一入口

- 只有 `NavigationAdapter` 可以发起市民寻路、停止路径、直驱移动、跳跃和攀爬直驱。
- `CitizenGoal` 只作为原版 Goal 接入层，不直接调用 `getNavigation().moveTo`、`getMoveControl().setWantedPosition`、`getJumpControl().jump` 或 `createPath`。
- 所有 MOVE、LOOK、JUMP 控制权必须有明确仲裁；FloatGoal、OpenDoorGoal 等不得绕过移动所有权。
- 更换目标前先停止旧路径；同一目标已有有效路径且仍在前进时，不重新计算路径。

### 9.2 移动请求

请求至少包含：

- `taskId`、`claimEpoch`、`taskRevision`；
- `targetStand`（执行器选出的站位，不是“目标方块坐标”）；
- 速度档、到达条件、允许的误差；
- `accessRef`（若需要临时通道）；
- 请求序号/超时。

`taskId` 必须等于该市民当前主任务或当前辅助动作所属编号，否则拒绝。旧请求不得覆盖新请求；请求取消必须幂等。

### 9.3 `ClimbController`

- 显式规划入口、对齐、上行/下行、出口和交互站位，不依赖原版路径恰好包含攀爬节点。
- 直驱参数只能作为原型候选；必须验证碰撞、控制权、通道状态（`AVAILABLE`）、上下行方向、占用和失效。
- 失败时安全退出，回到最近安全站位，有限恢复；不能把市民卡在梯子/脚手架中。
- 必须支持双向攀爬、多人共享通道、玩家中途拆通道、通道失效通知。
- 同一条通道可由多个任务共享；`ClimbController` 只借用入口/出口，不拥有通道。

### 9.4 到达判定

到达不是“离目标足够近”，必须同时满足：

1. 市民站在为这次交互选出的站位上，或在该站位允许的误差内；
2. 从这个位置能够与目标交互（距离、朝向、可见面）；
3. 若任务要求视线，视线不能被不可清理的方块挡住。

只靠近但够不到，不算到达；应更换站位，不能重复播放“走到方块跟前”。

### 9.5 站位选择

由执行器选择站位，导航只负责走到站位。顺序为：

1. 当前站位已能交互，且不在其他活跃 `BUILD_BLOCK.targetPos` 内；
2. 目标周围可站立、路径可达、交互成立，且不占用其他活跃建造目标格；
3. 需要登高时，先发 `PREPARE_ACCESS`，通道可用后再选高处站位；
4. 所有站位失败，记录不可达并冷却该目标，主任务换格或失败。

补充：

- 站位同时受 `SpatialReservationManager` 管理：床、工作站、箱子交互点、通道入口都按统一顺序申请短期锁。
- 申请失败要释放已持有的锁再重试，禁止持锁等待。
- 另一名市民正在待建的格不能作为站位；这是“队友站在目标格里卡死施工”的直接防线。

### 9.6 停滞与恢复

用时间窗口判断是否真的在靠近，不能单 tick 没移动就重算。采样可使用 20 tick 窗口；判定需同时看位移、净接近距离和路径状态。

恢复顺序固定：

1. 重新选择站位；
2. 有限次侧移；针对 1 格宽走廊内同镇市民对顶，**禁止动态开关实体物理碰撞箱**，改为跳过同类排斥推力或让低优先级一方通过 `NavigationAdapter` 请求有限退让；
3. 清理可清理的软阻挡；
4. 判定该站位失败。

超过上限进入任务失败流程，不无限重试。`STUCK` 不再作为长期市民状态。

### 9.7 失败冷却

- 同一目标、同一失败原因进入冷却；冷却期间任务板不再把该目标派给任何人。
- 冷却结束前若世界发生变化（阻挡清除、通道可用、玩家修改），可以提前解除。
- 冷却键至少包含 `targetKey + reason + worldVersion`；冷却有上限和可解释原因。

---

## 10. 登高顺序

用户规则：NPC 不再搭施工楼梯。登高使用脚手架或梯子，优先脚手架。

### 10.1 选择顺序

当目标在地面站位够不到时，发布 `PREPARE_ACCESS`，严格按以下顺序：

1. 已有可用且已登记的临时通道（共享资源）；
2. 原版脚手架（自下而上搭建）；
3. 脚手架无法取得或无法放置时，使用梯子；
4. 两者都失败时，才允许泥土或圆石垫块作为最后兜底；
5. **不规划、不延长、不修复木板施工楼梯。**

### 10.2 禁止事项

- 不新建木板施工楼梯，不用木板楼梯作为“临时通道”。
- 不把蓝图里的楼梯、梯子、脚手架当作临时通道回收。
- 不拆玩家自己放的方块。
- 不把“沿着施工楼梯”作为工作状态文案；登高时显示“沿脚手架上行”“沿梯子上行”等真实通道类型。
- 市民在通道旁跳跃而没有上升，按站位/到达失败处理，不重新启用木板楼梯。

### 10.3 材料与阻塞

- 脚手架/梯子/兜底材料必须从真实库存、工地箱或生产获得；不得凭空补。
- 无法取得或无法安全放置时，相关任务保持 `BLOCKED`，不换另一种冲突通道硬顶。
- 不为了完成登高而消耗蓝图保留材料或玩家命名物品。
- 兜底泥土/圆石只用于最后手段，必须登记为临时通道，使用后回收。

### 10.4 旧 `WorkRamp`

- 旧存档中已存在的 `WorkRamp` 只允许进入 `DRAINING`/回收流程，不再延长。
- 旧 `WorkRamp` 的 `oak_planks` 放置分支只能用于 LEGACY 兼容或故障回收，不得作为 NEW 的新建路径。
- 任何新系统接管后，`WorkRamp` 不再是可规划通道；只保留读取、迁移和自上而下拆除。

---

## 11. 临时通道生命周期与回收

### 11.1 通道属于工地

临时通道是工地共享资源，不属于某一个市民的临时状态。

登记内容至少包括：

- 所属建筑/工地、方块坐标、方块种类；
- 放置者、是否临时、创建 tick；
- 当前引用它的任务集合/引用计数；
- 预期 `BlockState`、所有权版本；
- 入口/出口/交互站位；
- 当前生命周期状态。

### 11.2 生命周期

| 状态 | 含义 | 允许转换 |
|---|---|---|
| `PLANNED` | 已登记但未开始搭建 | `BUILDING`、`REMOVED` |
| `BUILDING` | 正在自下而上搭建 | `AVAILABLE`、`INVALID`、`DISMANTLING` |
| `AVAILABLE` | 可被任务共享使用 | `DRAINING`、`INVALID` |
| `DRAINING` | 禁止新进入，等待占用/路径/离线占用解除 | `DISMANTLING`、`INVALID` |
| `DISMANTLING` | 自上而下拆除中 | `REMOVED`、`INVALID` |
| `INVALID` | 损坏/被玩家修改/归属不明 | `DISMANTLING`、`REMOVED` |
| `REMOVED` | 已回收并记账 | 无 |

### 11.3 共享与引用

- 多名市民可以共用同一条已登记通道；通道未完成时，需要它的任务保持 `BLOCKED`，不改去搭建另一种互相冲突的通道。
- 任务只持有通道引用，不拥有通道；任务结束只减引用，不直接拆格。
- 只有引用计数归零且无独立需求时，才发布 `CLEAR_ACCESS`。
- 若临时通道占据后续 `BUILD_BLOCK.targetPos`，施工方在确认无其他任务引用（或已迁移站位）后，先拆除临时格再放置蓝图方块，避免自我占位死锁。
- 玩家拆除临时通道时登记 `INVALID` 并通知使用者；不要自动重建同一位置的木板梯。

### 11.4 回收规则

1. 必须**自上而下**拆除；拆除前检查没有市民正站立或通行于该通道坐标/入口/出口，避免底部敲掉导致整柱脚手架垮塌或市民坠落。
2. 只拆登记为临时通道的格子。
3. 不拆蓝图里的楼梯、梯子、脚手架。
4. 不拆玩家自己放的方块。
5. 回收物品回到背包或工地箱，并记账；拆除产生的掉落不得再额外把同一份材料加入库存。
6. 无法确认归属时不拆；标记 `INVALID` 并保留记录。
7. 区块未加载时不强拆，延迟到加载事件或安全回收阶段。
8. 主任务完成/取消后，若没有其他引用，才允许回收；不得提前拆掉别人正在用的通道。

### 11.5 空间预留

`SpatialReservationManager` 统一管理：

- 站位、床、工作站、箱子交互点；
- 通道入口、出口、攀爬路径占用；
- 施工目标格本身（不得被站位占用）。

按统一顺序申请短期锁；失败时释放已持有锁再重试；禁止持锁等待。

### 11.6 显示与存档

- 显示真实通道类型（脚手架/梯子/兜底垫块），不显示“施工楼梯”。
- 保存通道类型、坐标、所属工地、引用、状态、预期 BlockState、所有权版本、失效/玩家修改标记。
- 读档后先恢复登记记录，再校验已加载世界的方块；不匹配转 `INVALID`，不静默删除。

---

## 12. `WorldTransactionService` 与账本

### 12.1 唯一结算入口

所有世界修改、库存转移、方块放置/破坏、合成/熔炼产出、临时通道材料回收，都必须经过 `WorldTransactionService`。任务执行器只能提交操作意图，不能直接改世界/容器。

### 12.2 执行阶段

| 阶段 | 要求 |
|---|---|
| `VALIDATE` | 校验任务/租约/版本/维度/区块加载/权限/目标状态/库存/容量/预留 |
| `PREPARE` | 申请容器/空间预留，计算预期世界与库存变化，写未结算意图（含 operationId） |
| `COMMIT` | 在主线程执行一次原子或可恢复的世界/库存修改 |
| `VERIFY` | 读回方块状态、容器内容、背包数量，确认提交结果 |
| `SETTLE` | 释放预留、写账本、清除未结算意图、更新任务进度 |
| `RECOVER` | 部分失败时按意图和实际状态恢复；禁止盲目重放 |

每次操作必须有唯一 `operationId`、预期变化、实际结果、租约版本和恢复记录。已提交操作不得重复扣料；同一 operationId 重放只能返回既有结果。

### 12.3 账本

账本至少记录：

- 时间/tick、`taskId`、`operationId`、来源、去向；
- 物品/方块、数量、原因、结果；
- 任务预留、退料义务、托管记录；
- 失败/恢复/补偿记录。

内存中使用环形缓冲区保留调试与 UI 展示明细；存档只持久化活跃任务、预留、托管义务、未结算意图和容器实际状态，避免长期运行后 NBT 无限膨胀。

### 12.4 物品守恒规则

1. 市民破坏方块时，产物进入该市民背包；放不下先尝试任务指定容器；仍放不下才掉落，掉落保持可追踪，不能消失。
2. 合成和熔炼先试算；配方不成立不扣料；必须核对配方余物、燃料和实际产出。
3. 从箱子取物前，以容器实时库存核对任务、`reserved` 和数量；玩家取走导致预留失效时，转为重算/等待供料，不报错卡死。
4. 取出后必须进入背包、主手或目标容器之一。
5. 背包满时，不把成品或原料直接丢掉来腾位置；先发布 `DEPOSIT_ITEM`。
6. 命名物品不作为普通材料自动取用或消耗。
7. 放弃、死亡、卸载回收时，材料留在背包或通过 `DEPOSIT_ITEM` 回到工地箱；挂起时保留背包材料并释放箱内预留。
8. 工地箱满时，可以放置有归属的临时溢出箱；溢出箱属于该工地，不能被邻近工地自动接管。
9. 测试命令可以观察和驱动，但不能靠生成缺失材料来判定任务成功。
10. 自然完工必须由市民自己取得材料；不得为了让进度前进而凭空补材料/食物。

### 12.5 关于建城启动物资

`seedStarterStock` 是建城引导路径，不是运行时采集/生产路径。若产品上保留建城启动物资，只能由建城流程一次性写入，并标记为外部来源/建城拨付；不得伪装成采集、合成或任务产出，也不得在运行期反复补给。第 2 步不得把该路径作为新系统材料来源。

### 12.6 禁止的直接补给

以下现状路径在 NEW 控制权下必须禁止：

- `TownManager.ensureEmergencyFood` 凭空生成面包/箱子并掉落；
- `TownManager.ensureDecorSupplies` 凭空生成花盆/虞美人；
- `TownManager.freeSlotsForFood` 直接清除容器物品；
- `CitizenGoal.ensureClimbGear` 直接发放 8 个脚手架；
- `TownManager.playerWork` FARM 凭空产生小麦、SMELT 不核对燃料生成成品。

LEGACY 路径在切换前可以保留，但必须被明确标记为旧路径，不能被 NEW 复用或“顺手调用”。

---

## 13. 失败分类、冷却、保存/卸载/恢复

### 13.1 失败分类

| 原因 | 处理 |
|---|---|
| 缺材料、工具、工作站 | `BLOCKED`，登记依赖并释放执行者 |
| 短暂占位冲突 | `WAITING`，限时后重新选站位或释放 |
| 不可达 | 有限候选站位与恢复预算，耗尽后冷却 |
| 目标已完成 | 校验后 `SUCCESS`，不扣料 |
| 目标失效 | `CANCELLED`，安全交接并解除依赖 |
| 区块未加载 | 不强制加载；按租约宽限或 `BLOCKED` 处理 |
| 交互部分失败 | 进入结算 `RECOVER`，禁止盲目重放 |
| 循环依赖或阶段循环 | 记录依赖链，解除可释放锁，有限重规划；无法解决则 `FAILED` |
| 旧租约/旧回调 | `STALE_TOKEN`，拒绝执行，不作世界修改 |
| 玩家目标锁冲突 | NPC 让出/取消，玩家目标保留；不得双写 |
| 临时通道失效 | 通知使用者，任务 `BLOCKED`/换通道，旧通道进入 `INVALID` |
| 预算/时间耗尽 | 有限冷却后 `FAILED` 或重新入队，不能无限重试 |

### 13.2 冷却

- 按 `targetKey + reason + worldVersion` 索引。
- 失败次数递增冷却，设上限；世界变化可提前唤醒。
- 冷却期间任务板不把该目标派给任何人。
- 永久失败必须在 GUI 显示可解释原因；不得只显示“卡住”。

### 13.3 保存内容

保存至少包含：

- 全局/各段 `SchemaVersion`；
- 任务、状态、阶段、游标、优先级、父任务；
- 依赖图/消费者引用；
- `claimEpoch`、`taskRevision`、`leaseExpireTick`；
- 库存预留、托管义务、未结算结算意图/operationId；
- 临时通道及引用/占用；
- 冷却记录、世界版本；
- 活动恢复上下文/ActivityStack；
- 必要的容器实际状态（真实库存，不保存伪造的数值库存）。

普通账本用环形缓冲；关键未结算记录必须持久化。

### 13.4 卸载

- 以服务器统一游戏 tick 计时；实体卸载事件仅作为信号，区分死亡、维度切换和普通卸载。
- 初始宽限 400 tick；过期后撤销租约，停止旧动作，登记退料/托管。
- 未加载实体不推进动作；离线材料不可视为可用库存，也不得复制。
- 旧市民重载先核对材料归属并退料，不执行旧任务。
- 不强制加载区块；未加载任务/通道延迟到加载事件。

### 13.5 读档

1. 先恢复权威记录（任务、依赖、租约、预留、托管、未结算意图、通道）。
2. 对已加载区块校验世界、库存、操作意图和通道。
3. 未加载区块延迟到加载事件；不得仅凭旧阶段重放扣料或放置。
4. Schema 未知/过新时备份并隔离，不得静默覆盖。
5. 迁移旧存档前备份；旧字段可以读，不能直接作为新协议状态。

### 13.6 崩溃语义

Minecraft 跨区块与实体存档不具备数据库事务保证。异常崩溃后无法确定结果时：

- 隔离相关任务和 operationId；
- 报告实际可见状态和不确定范围；
- 不自动补发、不重复扣料；
- 能通过账本/意图安全恢复的才恢复，否则等待人工/管理命令。

不承诺绝对无损。

---

## 14. 新旧控制权功能开关

### 14.1 开关范围

功能开关至少能按以下粒度表达控制权：

- 城镇级：整镇走 LEGACY 或 NEW；
- 市民级：单个实体不得被两套系统同时驱动；
- 目标级：单个建筑/工作包/方块/车站只能有一个写锁所有者。

开关值必须持久化，并在日志中记录切换者、时间和原因。

### 14.2 三种模式

| 模式 | 行为 |
|---|---|
| `LEGACY` | 只允许旧路径执行世界动作；新系统不得认领、不得预留、不得写世界 |
| `SHADOW` | 新系统只做只读计算/建议/对比，不申领、不预留、不移动、不写世界 |
| `NEW` | 只允许新系统执行；旧路径不得认领、不得移动、不得改世界 |

不存在“同一实体既由 LEGACY 移动又由 NEW 结算”的允许组合。

### 14.3 单一所有者

- `ownerSystem` 随任务/目标/实体记录。
- 同一 `targetKey` 同时最多一个有效写锁，玩家接手也使用同一写锁。
- 同一市民同一 tick 只能有一个移动所有权来源；切换必须先停止旧移动。
- 旧 `WorkRamp`、旧 `BuildTask`、旧 `SupplyRequest` 在新系统接管后只能读取/迁移/回收，不能继续执行生产。

### 14.4 接管流程

1. 选择一个安全边界（市民空闲/WAITING/刚完成一次结算）。
2. 停止旧导航，作废旧动作令牌。
3. 释放旧认领/目标锁/空间预留；记录未完成材料归属。
4. 将任务/目标的所有者切换为 NEW，递增 `claimEpoch`；如重领任务，创建新租约。
5. 新系统重新校验任务、目标、库存、站位和通道，再开始动作。
6. 写审计日志；不得在切换中途让旧回调继续改世界。

### 14.5 回滚

- 从 NEW 回 LEGACY 时，先释放 NEW 的认领/预留/通道引用，登记未结算意图和退料义务。
- 旧系统只能在任务重新 `OPEN` 且冷却/一致性检查通过后认领；不能直接接管 NEW 正在执行的 operationId。
- 回滚不得删除新协议保存的数据；保留只读记录供诊断。

### 14.6 双重执行的典型禁止

- NPC 与玩家同时放置同一目标格；
- 两名建筑工同时认领同一工作包/格；
- 旧 `ConstructionManager` 与新 `WorkPackage` 同时推进同一建筑；
- 旧 `WorkRamp` 回收与新临时通道管理器同时拆同一格；
- 旧 `SupplyBoard` 与新 `DemandAggregator` 同时为同一物品发布供给；
- 需求系统直接改主任务目标，同时执行器仍在跑旧目标。

---

## 15. 与当前代码的对应关系

> 这是迁移映射，不是本步骤的实现。第 2 步不得删除旧类，也不得让新旧路径同时获得控制权。

| 当前类（行数） | 将来承接的层 | 接管方式 | 新系统接管前必须保留的旧路径 |
|---|---|---|---|
| `CitizenGoal`（5,828） | 原版 Goal 接入层 / ActivityStack 宿主 | 只保留一个 Goal 适配器；决策、导航、施工、采集、需求拆出 | 整个 LEGACY Goal 路径、`tick`/`chooseNext`/`arrive` 行为、Smoke 调试入口 |
| `TownManager`（3,097） | 城镇编排、持久化门面、经济/岗位/住房 | 逐步移出施工决策、材料统计旁路、紧急补给；保留城镇生命周期 | `tickTown`、岗位/住房、工资、提案、玩家工作、`missingMaterials` 读取、GUI 快照 |
| `ConstructionManager`（769） | 施工域 → `ConstructionJob`/`WorkPackage` 生产者 | 保留只读目标/材料查询；新系统接手认领和推进 | 旧 `ensureTasks`/`claim`/`release`/`nextOpen`/`noteUnreachable`/`completeAt` |
| `BuildTask`（53） | 旧施工切片 DTO / 旧存档读取 | 不扩展成新任务模型；新模型另建 | 旧 NBT 读取、LEGACY 切片认领、调试/回归测试 |
| `SiteBoard`（83） | 工地共享短锁 → `ClaimManager`/`SpatialReservationManager` | 新系统接管共享站点锁；旧锁只读/迁移 | `claim`、`countTables`、`held`、旧存档 `taskOwner/taskUntil` |
| `SupplyBoard`（256） | 供给请求 → `DemandAggregator`/`ProductionPlanner` | 新需求系统接管发布/合并；旧请求作为迁移来源 | `requestIfSpecialist`、`claimNext`、`findClaimed`、`nextHaul*`、`pruneDone` |
| `MaterialGatherer`（946） | 配方/材料谱系顾问 + 采集计划 | 只保留推演/查询；实际背包修改改走事务 | `resolve`、`craftIngredients`、`planSupply`、`findTarget`、LEGACY 现场合成/熔炼 |
| `WorkRamp`（407） | 旧木板通道 → 临时通道管理器 | 只允许读取/迁移/自上而下回收；不再新建 | `plan`/`extend` 的旧存档能力、`save/load`、回收路径、Smoke 覆盖 |
| `TownStorage`（522） | 真实容器适配器 | 新事务服务的底层容器端口；保留真实库存语义 | `containerAt`、`insert`、`extract`、`fetchFrom`、仓库/工地箱索引 |
| `TownSavedData`（123） | 世界级存档根 | 增加任务/依赖/通道/账本 Schema 段；继续承载 Town | `get/load/save`、`civitas_towns`、所有旧 Town 字段 |
| `CitizenBlocks`（311） | 方块可达/视线/破坏/放置底层适配器 | 保留几何校验；世界修改由事务服务编排 | `inReach`、`clearSight`、`destroy`、`place`、`claimBreak` |
| `TravelProgress`（37） | 停滞检测器 | 并入 `NavigationAdapter` 的 stall detector | 20 tick 采样、侧移/重算/换目标旧行为 |
| `CitizenEntity`（542） | 实体生命周期/身份/持久化宿主 | 不直接执行任务；提供位置/背包/控制权端口 | 实体加载/卸载/死亡事件、背包、现有寻路调用入口 |
| `BuildingInstance`（361） | 建筑/工地数据宿主 | 保留序列化字段；新模型增加工作包/通道引用 | `buildTasks`、`taskOwner/taskUntil`、`ramp`、`workClaimCitizen`、`stationLock`、旧 NBT |
| `FetchPlanner`（76） | 取料候选规划器 | 新物流任务可复用/替换；旧路径保留 | `choose`、`defer`、`stillNeeded` 与 LEGACY 施工取料 |
| `Town`（660） | 城镇根数据 | 保留 `supplyRequests` 等旧数组读取；新任务图独立保存 | `save/load`、旧字段、迁移输入 |
| `SupplyRequest`（154） | 旧专岗请求 | 不升级为通用任务；作为迁移输入 | 旧 `Status/Kind`、NBT 解析、LEGACY 专岗 |

### 15.1 接管前必须保留的旧路径

在新系统通过阶段门禁前，以下旧路径必须保持可回退：

- `TownManager.tickTown` 的城镇生命周期、岗位/住房、工资、提案、GUI 快照；
- `ConstructionManager` 的旧切片认领/推进、旧存档读取；
- `CitizenGoal` 的 LEGACY 决策/移动/需求/施工行为；
- `FetchPlanner` 的取料路线、`SupplyBoard` 的专岗请求、`TownStorage` 的真实容器读写；
- `WorkRamp` 的旧存档读取和回收；
- 玩家工作、Smoke/回归测试的现有入口。

但以下路径只能保留在 LEGACY 模式，NEW 模式必须禁止：紧急面包/装饰补给、清理容器物品腾位、直接发放脚手架、无燃料熔炼、凭空农作物。它们不是“必须保留的旧路径”，而是“只能留在旧控制权下的历史兼容”。

---

## 16. 现状差异专节

> 本节只登记“当前代码与 V2 的差异”。**不在这里修改方案，也不在这里修改代码。**  
> 结论：V2 仍是目标协议；现状差异是迁移输入，不是降低验收标准的理由。

| 编号 | V2 要求 | 当前代码证据 | 差异性质 |
|---|---|---|---|
| D01 | 市民三轴正交（ActivityMode/ActionState/LifecycleState） | `CitizenGoal.State` 单一混合枚举 27 个值（第 5781 行）；`isMoving` 用 ordinal switch（第 311 行）；`activity` 是展示字符串 | **冲突/缺口** |
| D02 | 任务有 `OPEN/CLAIMED/RUNNING/WAITING/BLOCKED/SUSPENDED/终态` | `BuildTask` 只有 `phase/steps/claim/claimUntil/retryAfter/done`（第 12～18 行） | **冲突/缺口** |
| D03 | 所有转换经 `TaskStateMachine`，终态释放 | 无状态机；`release/advance/noteUnreachable` 各自改字段 | **冲突/缺口** |
| D04 | 一个市民最多一个生产租约、双向索引 | 三套主要认领 + `WorkRamp` 180 tick、`SitePlots.stationLock` 60 tick、`CitizenBlocks.BREAKING` 等微锁；无全局双向索引 | **冲突/缺口** |
| D05 | `claimEpoch/taskRevision/leaseExpireTick` 令牌 | `BuildTask` 只有 `claimUntil`；`SiteBoard` 只有 key TTL；`SupplyRequest` 无到期；没有 epoch/revision | **冲突/缺口** |
| D06 | 租约过期/改派统一处理 | `ConstructionManager.claim` 400 tick（第 397 行）、`WorkRamp.acquire` 180 tick（第 80 行）、`SiteBoard` 自过期；`SupplyBoard` 仅按市民存活改派 | **冲突/缺口** |
| D07 | 依赖图/共享依赖/环检测 | 无 `TaskDependencyManager`；`SupplyBoard` 只做同物品简易去重；`MaterialGatherer.planSupply` 仅局部 visiting 深度 8 | **缺口** |
| D08 | 需求聚合/生产规划/扣除在途 | 无 `DemandAggregator/ProductionPlanner`；`TownManager.missingMaterials` 只扣实时库存（第 2435 行）；`missingMaterials` 不扣预留/在途 | **缺口** |
| D09 | 主任务 BLOCKED 释放执行者 | 缺料时 `chooseBuildStep` 返回 false，但没有统一任务 `BLOCKED`/租约释放协议；`noteUnreachable` 只清切片认领并轮转 | **缺口** |
| D10 | `NavigationAdapter` 唯一移动入口 | `CitizenGoal` 直接调用 `getNavigation().moveTo/stop/createPath`、`getMoveControl()`、`getJumpControl()`（多处，见第 2.2 节） | **冲突** |
| D11 | 到达 = 站位 + 可交互 + 视线 | 多数移动只判距离 `<= 9` 或 `CitizenBlocks.inReach`（第 2693、2695 行）；不检查“站位是否为其他活跃建造目标格” | **缺口** |
| D12 | `ClimbController` 显式控制上下行 | 无 `ClimbController`；`walkRamp` 直接 `JumpControl.jump` + `MoveControl`（第 929～931 行）；`prepareHighAccess` 直接放垫块 | **缺口** |
| D13 | 禁止新建木板施工楼梯 | 标准 live 路径先 `retire`（第 857、1082 行），但 `WorkRamp` 仍有非 retiring 的 `OAK_PLANKS` 放置/延长分支（第 992～1068 行），`approachPoint` 仍用 `ramp.waypoint`（第 2560 行） | **部分对齐 + 旧路径残留** |
| D14 | 临时通道是工地共享资源 | `climbPads/padMaterials/padSites` 是每个市民私有字段（第 141～143 行）；无通道引用计数/共享账本 | **冲突** |
| D15 | 通道生命周期 `PLANNED→...→REMOVED` | 只有 `climbPads` 列表 + `WorkRamp.active/retiring`；没有 `DRAINING/DISMANTLING/INVALID` 状态 | **缺口** |
| D16 | 所有物品变化走事务 + 账本 | `TownStorage` 直接 insert/extract；`CitizenBlocks.destroy` 自行取 drops；无 operationId、状态机、环形账本 | **冲突** |
| D17 | 禁止凭空补材料/食物 | `ensureEmergencyFood` 生成 16 面包/箱子/4 面包（第 2302 行）；`ensureDecorSupplies` 生成花盆/虞美人（第 2366 行）；`freeSlotsForFood` 直接清物品（第 2398 行）；`ensureClimbGear` 发 8 脚手架（第 5302 行）；`playerWork` FARM 产 2 小麦（第 1916 行）、SMELT 无燃料产成品（第 2047 行） | **冲突（严重）** |
| D18 | 玩家接手使用同一目标锁，NPC 停止认领 | `playerWork BUILD` 直接取 `TownStructures.currentBuildTarget`（第 1936 行），不校验 `BuildTask.claim`/`workClaimCitizen`；NPC 可能同时推进同一目标 | **冲突** |
| D19 | 每 tick 固定顺序、统一预算 | `TownManager.tick` 按 `20/DEV_SPEED` 取模（第 1073 行）；`CitizenGoal` 自行 `chooseNext`；没有统一调度阶段 | **缺口** |
| D20 | 存档含 SchemaVersion、任务图、游标、预留、未结算意图、通道 | `TownSavedData` 只汇总 Town（第 32/42 行）；`BuildTask` NBT 只有 6 类字段；`WorkRamp.save` 只存格子/入口/landing/built/retire；无全局 SchemaVersion | **缺口** |
| D21 | 新旧控制权开关，同一实体/目标不得双执行 | 没有 `FeatureFlag/ownerSystem`；旧路径与新路径没有互斥登记 | **缺口** |
| D22 | 工作包 8～32 个相邻且工序兼容的格 | `ConstructionManager.ensureTasks` 按 `phase + 4×4 区域` 分片（第 124～132 行），片大小不固定；无 `workPackageCursor` | **部分对齐/模型差异** |
| D23 | 单格 CHECK→...→SETTLE、独立 operationId | `ConstructionManager` 只有步骤索引/`nextOpen`；`CitizenBlocks` 直接 place/destroy；没有单格操作记录 | **缺口** |
| D24 | 任务释放同时覆盖施工/站点/供给 | `CitizenGoal.releaseClaims` 只释放 `ConstructionManager`（第 1294～1300 行）；`SiteBoard` 无 release；`SupplyBoard` 只 prune `DONE` | **冲突/缺口** |
| D25 | 停滞有令牌、有窗口、有冷却 | `TravelProgress` 37 行，20 tick 采样、40/80/100 tick 动作（第 16～35 行）；无 `taskId/epoch/revision`，无目标占用检查 | **部分对齐** |
| D26 | 统计以当前文件为准 | V2 开头写“约 5829 / 约 3061 / 约 770”；本次实际为 5,828 / 3,097 / 769 | **统计说明，不是代码缺陷** |

### 16.1 现状差异的解读

- D01～D06、D10、D14、D16～D18、D21、D24 是**协议级冲突**：不解决就不能声称满足 V2 的核心约束。
- D07～D09、D12、D15、D19～D20、D23 是**实现缺口**：可以在迁移中补齐，但第 2 步的测试必须按 V2 语义，不按现状接口。
- D13、D22、D25 是**部分对齐**：已有方向正确的局部代码，但不足以替代目标模型。
- D26 是文档统计差异：本文件已按当前工作树重新统计；不代表 V2 的方案结论有误。

### 16.2 不得用现状差异反向修改方案

- 不能因为 `CitizenGoal` 已有 27 个状态，就把三轴合并回一个枚举。
- 不能因为 `BuildTask` 已被存档，就把 `WorkPackage` 降级成给 `BuildTask` 加字段。
- 不能因为 `WorkRamp` 仍能工作，就保留木板施工楼梯作为新路径。
- 不能因为现有紧急补给让测试更快通过，就在 NEW 模式继续凭空补料。
- 不能因为旧 `TownManager.tick` 能跑，就跳过每 tick 固定顺序和令牌校验。

---

## 17. 第 1 步完成判定与进入第 2 步的前提

### 17.1 第 1 步完成判定

第 1 步是文档冻结，不是代码迁移。满足以下条件即视为完成：

- [x] 已完整阅读 V2，重点章节（5、6、7、8、9、11、12、14、15、18、19、20）已纳入本文件。
- [x] 已重新打开 12 个指定文件并按当前工作树统计真实行数；未沿用旧约数。
- [x] 已记录真实包路径、关键入口、State 枚举、claim/release、startTravel/beginMove、WorkRamp 木板路径等现状。
- [x] 第 3～14 节已冻结任务生命周期、三轴、施工对象模型、tick 顺序、依赖/需求、租约、导航/攀爬、通道、事务/账本、失败/存档、新旧控制权。
- [x] 第 15 节已给出当前类到未来层的承接关系，以及接管前必须保留的旧路径。
- [x] 第 16 节已单独登记现状差异，未修改 V2 方案，也未修改任何代码。
- [x] 未修改任何 `.java`、资源、构建脚本、测试代码；未覆盖 `DSH_TASK_NEXT.md`、`DSH_CONTINUE.md`、`DSH_TASK.md`。
- [x] 现有未提交源码改动仍在；本步骤未执行 `git reset`、`git checkout`、`stash drop`，未 push。
- [x] 未启动游戏客户端，未进入第 2 步实现，未使用 Grok Build。
- [x] 已生成 `DSH_REPORT_FREEZE.md` 短报告。
- [ ] 仓库提交由协调者完成；本步骤按任务要求不自行 commit。此未勾选项不构成第 1 步文档交付的失败。

### 17.2 进入第 2 步的前提

第 2 步是“纯逻辑任务核心及单元测试”。必须同时满足：

1. **协调者接受本冻结文档**：确认第 3～14 节可作为测试契约，第 16 节差异只作为迁移输入，不要求第 2 步修复运行时。
2. **协议无待定冲突**：不得存在“到底用单一 State 还是三轴”“到底谁拥有移动权”“到底是否允许木板楼梯”“到底是否允许凭空补料”这类未决项；本文件已按 V2 给出唯一答案。
3. **纯逻辑边界明确**：第 2 步核心不得依赖 Minecraft 世界类；至少用纯数据/端口表达 `TaskRecord`、`TaskStateMachine`、`ClaimTable`、`DependencyGraph`、`DemandKey`、`WorkPackage`、`BlockOperation`、`LedgerEntry`、`FakeClock`。
4. **测试矩阵就绪**：
   - 全部合法/非法状态转换；
   - `claimEpoch/taskRevision` 旧令牌拒绝；
   - 一人一生产租约；
   - 租约到期/改派/终态释放；
   - `BLOCKED` 释放执行者；
   - 依赖环、共享依赖、最后消费者取消；
   - 需求聚合去重、在途扣除；
   - 工作包游标/单格失败不回退已完成格；
   - 账本/operationId 幂等；
   - SchemaVersion 读写往返与未知版本拒绝。
5. **默认控制权仍为 LEGACY**：第 2 步不接世界、不移动实体、不认领真实任务、不修改存档；所有新核心只在单元测试和内存中运行。
6. **保留现状**：不删除 `TEST`、`CivitasTest`、`CivitasWarm`、`HallFix`；不覆盖现有未提交改动；不写入 Desktop\Minecraft 或 PCL。
7. **阶段门禁**：导航/攀爬原型未通过独立验证（V2 第 19 节第 3 步）前，不得接入施工；库存结算/存档恢复未通过（第 4 步）前，不得接管真实物品；旧路径删除只能在多 NPC 压力测试通过后（第 8 步）。
8. **不启动客户端**：第 2 步以纯单元测试为主；若以后需要集成测试，按 V2 阶段门禁另行批准，不在本步骤擅自扩大范围。

### 17.3 第 2 步的“不要做”

- 不要把 `CitizenGoal` 直接改成新状态机后继续在游戏里跑。
- 不要给 `BuildTask` 继续加字段来冒充 `WorkPackage`。
- 不要在没有 `WorldTransactionService` 的情况下接管真实容器。
- 不要在没有 `NavigationAdapter` 的情况下测试新任务执行器。
- 不要删除旧 `WorkRamp` 或旧存档读取。
- 不要为了单元测试通过而在核心中生成缺失材料/食物。
- 不要切换任何城镇到 NEW。

---

## 附录 A：冻结不变量速查

以下 13 条来自 V2 第 18 节，是第 2 步测试和后续迁移的硬约束：

1. 一个市民在任务板上最多一个主任务 `assigneeId`。
2. 一个任务最多一个认领人。
3. 一个施工格最多一个有效建造任务。
4. 只有 `NavigationAdapter` 可以发起市民寻路与攀爬直驱。
5. 只有任务执行器可以推进该任务的阶段。
6. 需求和日程只能挂起，不能直接改主任务目标。
7. 任何物品增减都能在账本中对上。
8. 不新建木板施工楼梯。
9. 临时通道只回收登记过的临时格子，且自上而下安全拆除。
10. 失败必须有上限。
11. 挂起时释放箱内预留锁；主任务取消时解除依赖，仅取消无其他消费者的子任务。
12. 读档与卸载由主世界统一计时回收，不能留下无人负责却不能再被领取的任务，也不遗留黑户材料。
13. 建筑生命周期的后续改造，不回头修改这套认领和移动规则。

---

## 附录 B：本文件的变更控制

- 本文件为第 1 步冻结版本；后续如需修改，必须新建版本号并说明差异。
- 任何修改不得静默改变 V2 的结论；与 V2 冲突的修改无效。
- 第 2 步的实现细节可以补充，但不能削弱第 3～14 节的约束。
- 协调者提交时，建议同时提交本文件、V2 和 `DSH_REPORT_FREEZE.md`，并在提交信息中注明“step 1 freeze, docs only”。

---

**冻结结论：** 当前代码仍是旧状态机与多套局部锁并存的结构，尚未满足 V2。第 1 步只把 V2 的目标协议冻结为可测试契约；第 2 步必须从纯逻辑任务核心开始，不能以现状代码为协议，也不能在未通过门禁时接管真实世界。
