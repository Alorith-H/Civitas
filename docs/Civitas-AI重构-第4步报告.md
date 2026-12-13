# Civitas AI 重构第 4 步报告

- 步骤：第 4 步，库存结算、存档恢复与故障注入（纯逻辑）。
- 日期：2026-12-13。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 结论：纯 JDK 的结算/存档/故障注入原型已就位。`settlement` 14/14 组、240 条断言通过；`logicCore` 10/10 组、433 条断言通过；`navClimb` 10/10 组、207 条断言通过；`regression` 通过；完整 `check` 退出码 0。**没有启动游戏客户端，没有接真实世界/容器/存档 NBT，没有接 `CitizenGoal`、施工或供应链，没有进入第 5 步。** 因此只能写“逻辑门禁通过 / 游戏与真实存档验证未做”，不得宣称可接管真实物品。

## 1. 实现范围

新增纯 JDK 包 `com.civitas.ai.settle`，源码位于 `src/main/java/com/civitas/ai/settle/`；测试位于 `src/logic/java/com/civitas/ai/settle/SettlementPrototypeTests.java`。已用 grep 检查，新包没有任何 `net.minecraft.*` / `net.neoforged.*` import，仅依赖 JDK 与 `com.civitas.ai.core` 的既有类型。

| 文件 | 作用 |
|---|---|
| `WorldTransactionService` | 唯一结算入口；VALIDATE → PREPARE → COMMIT → VERIFY → SETTLE；部分失败进入 RECOVER；崩溃进入 INDETERMINATE；预留/托管/卸载/死亡/冷却/持久化钩子。 |
| `SettlementIntent` | 任务执行器只提交的意图：TRANSFER、RESERVE、RELEASE_RESERVE、DEBIT、CREDIT、CRAFT、DEPOSIT。 |
| `TransactionResult` / `OperationRecord` | 终态结果与逐阶段历史；同一 operationId 重放返回缓存结果。 |
| `TransactionPhase` | 冻结阶段枚举。 |
| `PortRef` | CONTAINER / BACKPACK / CUSTODY 端口引用。 |
| `ContainerPort` | 纯内存容器；实时库存、reserved、available、loaded、玩家取走模拟。 |
| `BackpackPort` | 纯内存背包；总容量、剩余空间、容量预检。 |
| `DropTracker` | 掉落登记；不静默消失，可标记回收。 |
| `Reservation` / `DepositObligation` | 箱内预留与 `DEPOSIT_ITEM` 托管义务。 |
| `UnsettledIntent` | PREPARE 写入、SETTLE 清除的未结算意图。 |
| `RecoveryRecord` | RECOVER / INDETERMINATE 的原因、补偿、隔离与不确定范围。 |
| `Provenance` / `Recipe` | CREDIT 的合法来源记录；测试配方表（输入、燃料、输出、余物）。 |
| `FaultInjector` | 一次性注入部分 COMMIT 失败或崩溃。 |
| `SettlementLedger` | 复用 core `Ledger` 做已应用移动的幂等记录；对外账本使用有界环形缓冲。 |
| `PersistStore` | `SchemaVersion` + `VersionedDocument` 文本快照；未知版本拒绝；有界恢复。 |
| `TaskSummary` / `FailureCooldownRecord` | 活跃任务摘要与冷却摘要。 |

复用关系：`Ledger`、`LedgerEntry`、`ItemInventory`、`SchemaVersion`、`VersionedDocument`、`FakeClock`、`ClaimToken`、`ControlMode` 均来自 `com.civitas.ai.core`；未修改这些核心类，`logicCore` / `navClimb` 既有断言全部保持通过。

## 2. 关键语义

### 2.1 结算阶段与幂等

- 每次操作有唯一 `operationId`，并携带 `ClaimToken` 的 `claimEpoch`、`taskRevision`、`leaseExpireTick`。
- 固定阶段：`VALIDATE → PREPARE → COMMIT → VERIFY → SETTLE`。
- PREPARE 写入未结算意图（含类型、来源、去向、物品、数量、tick、原因、预期变化）；SETTLE 清除。
- 终态结果缓存：同一 `operationId` 再次提交直接返回既有 `TransactionResult`，不进入 VALIDATE/COMMIT，不重复扣料，也不追加账本行。
- 已提交操作不会因重放再次扣料；快照还会持久化有界“最近已结算结果 + 账本行”墓碑环（最多 `max(8, ledgerCapacity)` 条），使读档后的同一 `operationId` 重放仍返回既有结果、不重复扣料。
- COMMIT 中任何部分失败都进入 RECOVER；补偿使用逆向 DEBIT/CREDIT/TRANSFER 并写补偿账本行，结果状态为 `RECOVER`，重放只返回该结果，不盲目重试。
- 崩溃（模拟）不补偿、不补发，状态 `INDETERMINATE`；隔离任务与 operationId，报告可见状态和不确定范围。

### 2.2 端口与物品守恒

- `ContainerPort` 以实时内容为准；`reserved` 是承诺，`available = quantity - reserved`。
- `BackpackPort` 有总容量；满背包不丢料，先转入 settlement custody 并登记 `DEPOSIT_ITEM` 义务。
- `PortRef.custody()` 是结算托管的隔离账户，不是可用库存；显式 TRANSFER/DEBIT/CREDIT/CRAFT 不能绕过 `DEPOSIT` 使用 custody（内部溢出转入除外）。
- `DropTracker` 登记掉落，死亡路径把背包材料登记为可追踪掉落，不静默删除。
- 账本记录 tick、taskId、operationId（多行时首行用规范 operationId，后续用 `operationId#n`）、动作、来源、去向、物品、数量、原因。普通诊断账本使用有界环形缓冲；快照不写 `LEDGER` 行。

### 2.3 预留、玩家取走、挂起、托管

- RESERVE 在容器 `reserved` 中登记承诺；RELEASE_RESERVE 释放。
- 玩家 `playerTake` 取走导致 `quantity < reserved` 时，相关 ACTIVE 预留标记 `INVALIDATED`，容器对应 reserved 桶清空，任务摘要改为 `WAITING_SUPPLY` 并加入 `needsReplan`；不抛错卡死，后续可用新 operationId 重新预留剩余库存。
- 挂起 `suspend`：保留背包材料，释放该任务所有箱内预留，任务标记 `SUSPENDED`；`resume` 显式恢复，不自动补发材料。
- 放弃 `abandon`：释放预留，背包材料转入 custody 并登记托管义务。
- 死亡 `recordDeathDrops`：释放预留，背包材料登记为 DropTracker 掉落，撤销租约；不自动补发、不复制。
- 卸载：先保留租约进入宽限；到期撤销租约、释放预留、把离线背包材料转入 custody 并登记 `DEPOSIT_ITEM`；离线材料不视为可用库存。

### 2.4 合成/熔炼试算

- 测试配方表包含输入、燃料、输出、余物；服务不内置任何“凭空产出”配方。
- 先试算：配方不存在、输入/燃料不足时返回 `REJECTED`，不扣任何材料、不写账本。
- 只有试算通过才 COMMIT：逐项扣输入/燃料，逐项产出输出/余物；输出放不下时转 custody 并登记 `DEPOSIT_ITEM`，不丢料。
- 成功后账本可追踪每条输入/输出/余物；`VERIFY` 用提交前快照逐项核对预期变化，不一致则 RECOVER。

### 2.5 CREDIT 的合法来源

- 外部 CREDIT 必须携带 `sourceRecordId`，并在服务中登记未消费的 `Provenance`；物品、数量、taskId 必须匹配。
- 无来源、来源已消费、数量不匹配的 CREDIT 一律 `REJECTED`，不改变库存、不写账本。
- 合成/熔炼内部产出的来源在账本中以 `recipe:<id>` 记录，配方必须由调用方显式注册。
- 原型只能验证“来源记录存在且未消费”，不能验证该记录在真实世界中确实来自采集/配方；真实接入时必须由采集/配方执行器写入来源，禁止测试命令伪造。

### 2.6 存档与恢复

`PersistStore` 使用 `VersionedDocument` 和现有 `SchemaVersion.CURRENT`（1.0）。快照内容：

- 世界版本、统一 tick、活跃任务摘要、活动租约、已加载市民；
- 预留、托管义务、未结算意图、冷却摘要、待处理卸载宽限；
- custody 实际内容；
- 有界最近已结算结果及其账本行（用于跨读档幂等）；
- 不写普通诊断账本环形缓冲，避免存档无限膨胀。

读档顺序：

1. 先 `VersionedDocument.read` 校验 SchemaVersion；未知/过新/过旧版本在触碰任何权威状态之前抛 `UnsupportedSchemaVersionException`，不静默覆盖。
2. 恢复权威记录（任务、租约、预留、托管、未结算意图、冷却、卸载、最近结果、custody）。
3. 对已注册且已加载的容器校验预留是否仍被真实库存覆盖；不足则 `INVALIDATED` + 重算/等待。
4. 未注册或未加载容器上的预留在读档时延迟；`onContainerLoaded` 加载事件再校验/应用；库存不足则干净失效。
5. 快照中残留的未结算意图一律 `INDETERMINATE` 隔离，绝不按旧阶段重放扣料；写入 recovery 记录并阻止同 operationId 重放。
6. 已结算结果墓碑使读档后的 replay 返回既有结果，不重复扣料；普通账本环不恢复。

## 3. 卸载宽限

- 默认宽限 400 tick，可通过构造器覆盖；使用 `FakeClock`。
- `unloadCitizen` 只发卸载信号并移出已加载集合；宽限内租约、预留保留，未加载实体不能执行动作（`BLOCKED`）。
- `processUnloadExpiry` 在 `now >= deadline` 时撤销租约、释放预留、把背包材料转入 custody 并登记托管；任务摘要改为 `UNLOADED`。
- 待处理卸载宽限会持久化，读档后继续计时，不因重启获得额外宽限。
- 重载 `reloadCitizen` 只恢复加载标志并返回 open 托管义务；不自动执行旧任务、不自动补发。

## 4. 构建集成

`build.gradle` 只新增 `settlement` JavaExec 任务，并让 `check` 依赖它：

- classpath 使用 `sourceSets.logic.runtimeClasspath`，即 main output + logic output；
- 不含 Minecraft/NeoForge jar；
- `enableAssertions = true`；
- 入口 `com.civitas.ai.settle.SettlementPrototypeTests`；
- 未改动 `logicCore`、`navClimb`、`regression` 既有任务。

## 5. 测试结果

统一先设置：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
```

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `.\gradlew.bat --offline logicCore` | 0 | 10/10 组，433 条断言通过。 |
| `.\gradlew.bat --offline navClimb` | 0 | 10/10 组，207 条断言通过。 |
| `.\gradlew.bat --offline settlement` | 0 | 14/14 组，240 条断言通过。 |
| `.\gradlew.bat --offline regression` | 0 | `Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence`。 |
| `.\gradlew.bat --offline check` | 0 | 包含 logicCore、navClimb、regression、settlement、jar、verifyReleaseJar，全部通过。 |

`settlement` 测试组与检查数：

| 组 | 覆盖 | 断言数 |
|---|---|---:|
| 1 | 部分 COMMIT 失败 → RECOVER、补偿、禁止盲目重放、重放不重复扣料 | 17 |
| 2 | 同一 operationId 重放幂等；完整阶段序列；同 id 不同载荷不生效 | 14 |
| 3 | 玩家取走预留 → 预留失效、任务等待重算；显式 RELEASE_RESERVE | 18 |
| 4 | 旧 epoch 与过期租约 STALE_TOKEN，库存/账本无变化 | 8 |
| 5 | 未知/过旧 SchemaVersion 拒绝，不覆盖既有状态 | 8 |
| 6 | 卸载宽限 400 tick；未加载不推进；到期释放租约、转 custody、登记托管 | 22 |
| 7 | 崩溃不确定 INDETERMINATE；隔离任务/operationId；不自动补发、不重复扣料 | 21 |
| 8 | 合成试算失败不扣料；成功才扣料/产出/余物，账本可追踪；独立 DEBIT | 23 |
| 9 | 背包满转 custody、产生 DEPOSIT 义务；满包 deposit 拒绝；入库后完成义务 | 18 |
| 10 | 环形账本容量有限；任务/租约/预留/托管/冷却/未结算意图/卸载宽限往返；跨读档幂等墓碑；未加载延迟 | 47 |
| 11 | 挂起保留背包材料、释放箱内预留；恢复后可继续结算 | 14 |
| 12 | 无来源 CREDIT、数量不匹配 CREDIT 拒绝；合法来源才生效 | 7 |
| 13 | 死亡材料登记可追踪掉落，不静默删除、不复制 | 9 |
| 14 | 未加载容器预留延迟到加载事件；库存不足时干净失效并等待重算 | 14 |

## 6. 必须进游戏/真实存档才能验证的未验证项

本步**没有启动客户端**，以下全部为“未验证”，不能算通过：

| 项目 | 状态 |
|---|---|
| 真实 `Container` / `RandomizableContainer` 库存读取、槽位上限、堆叠上限、NBT 物品组件 | 未在游戏中验证 |
| 真实玩家取走箱子物品的事件、预留失效时序与“玩家取走”归因 | 未在游戏中验证 |
| 真实背包（玩家/市民）容量、主手、掉落、拾取、`ItemStack` 合并 | 未在游戏中验证 |
| 真实存档 NBT/SavedData 读写、区块 unload/reload、维度切换、实体卸载事件 | 未在游戏中验证 |
| 真实服务器统一 tick 与 400 tick 宽限的时序、跨重启计时 | 未在游戏中验证 |
| 真实配方注册表、熔炼燃料消耗、余物（桶等）、配方输出数量 | 未在游戏中验证 |
| 真实方块放置/破坏与结算的原子性、主线程与区块边界 | 未在游戏中验证 |
| 真实掉落物实体追踪、消失/熔岩/爆炸/玩家拾取 | 未在游戏中验证 |
| 命名物品不得作为普通材料自动取用/消耗 | 本原型未建模物品 NBT/命名，未验证 |
| 来源记录的真实性（采集/配方/玩家存入） | 原型只验证记录存在且未消费；真实来源写入未接 |
| 并发玩家操作、容器事件与结算的无锁/单线程假设 | 未验证 |
| 冷却原因在 GUI 的可解释显示 | 未实现 GUI，未验证 |
| 长时间运行的存档增长、10/50/100 NPC 性能 | 未做游戏内/压力测试 |

上述项目未完成前，本报告不能作为“可接管真实物品”的依据。

## 7. 是否可进入第 5 步

- 纯逻辑门禁：**通过**。`settlement` 14/14、`logicCore` 10/10、`navClimb` 10/10、`regression` 与 `check` 均为退出码 0。
- 游戏/真实存档验证：**未做**。真实容器、背包、配方、掉落、区块与 NBT 均未验证。
- 真实世界/施工接入：**禁止**。本步未接 `CitizenGoal`、未接施工、未接真实容器、未改旧路径运行行为、未切换 NEW。
- 第 5 步：**未开始**。第 5 步仍不得接真实世界/施工；供应链迁移需另门禁。在游戏内真实容器/存档 NBT 未验证前，不得宣称可接管真实物品。
- 建议协调者：把本步定位为“逻辑结算/恢复原型通过”，而不是“第 4 步含游戏验证全部完成”。

## 8. 边界与未提交改动核对

- 未启动游戏客户端，未开第二个客户端，未使用 Grok Build，未 push。
- 未执行 `git commit`；提交留给协调者。
- 未执行 `git reset` / `git checkout` / `git stash`。
- 未覆盖 `DSH_TASK_NEXT.md`、`DSH_CONTINUE.md`、`DSH_TASK.md`、`DSH_TASK_FREEZE.md`、`DSH_TASK_STEP2.md`、`DSH_TASK_STEP3.md` 或既有 `DSH_REPORT*.md`；只新建 `DSH_REPORT_STEP4.md`。
- 未删除 `WorkRamp`；未改旧路径运行行为；未接管真实容器/CitizenGoal/施工；未切换 NEW。
- 未读写任何 API key。
- 未凭空生成材料/食物；测试夹具只预置初始库存，合成/产出必须由已注册配方和实际输入解释。
- 新增/修改仅限于：`src/main/java/com/civitas/ai/settle/`、`src/logic/java/com/civitas/ai/settle/`、`build.gradle`（仅追加 `settlement` 任务）、本报告、`DSH_REPORT_STEP4.md`。

本步开始与结束对受保护文件计算 SHA-256，结果一致：

```text
64A810D9F06C9327E56DA56D210970AAE6F533299CC91C9414E884D1562FB05C  src/dev/java/com/civitas/town/DevBridge.java
0AED34585E9F4DF82EF24CBEFFEA9A5E112B1600990BE7D53423BDAB3CCAD7EB  src/main/java/com/civitas/entity/CitizenGoal.java
6862BD6B583F1ACE4033821A2D2ABD429B563FB21FCA1099D086CB5F3800DDEF  src/main/java/com/civitas/entity/MaterialGatherer.java
093EFB9EF8EEBFD92D2E8F89B7997EA1B732CC92C05C2B6AA062D9525B3B1955  src/main/java/com/civitas/town/TownManager.java
1024A79F487D365A504B55818AE3FE52154943AD1F60FE5085C080EE91618B58  src/main/java/com/civitas/town/WorkRamp.java
BB28D99D61F343CB2B7604465A018F428EA1981FB1F76B8E3899BFDB2DD364B0  src/smoke/java/com/civitas/entity/RampSmoke.java
0D2EF07ED062C94C10F041C91F57B4A19DFDE0E3F6119154865BD1E3ADE7C3A4  make-civitas-warm.py
```

说明：`git status` 中上述受保护文件显示为 `M`，是本步开始前既有的未提交改动，不是本步引入；本步开始/结束哈希与第 3 步报告一致。本步没有修改它们。
