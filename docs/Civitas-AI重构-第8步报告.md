# Civitas AI 重构第 8 步报告：多 NPC 长期压力测试（纯逻辑集成压测与基线）

- 步骤：第 8 步，10/50/100 NPC 长周期纯逻辑压测与基线采集。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 模型：OpenCode Go `deepseek-v4.1-flash`（`dsh-opencode-go.patch.yml`）；未读取或写出任何 API key。
- 结论：`stressTest` 全绿，三档 NPC 规模均打印实测基线；既有 6 组逻辑测试与 `regression` 仍全绿。**本报告的所有耗时都是纯 JDK 内存仿真耗时，不是真实 Minecraft MSPT/TPS。没有启动游戏客户端，没有接真实世界、真实导航、真实容器、真实存档、真实服务端 tick 或真实 NPC。**
- 边界：默认控制权仍为 `LEGACY`；仅测试中的内存实体显式切到 `NEW`。没有接管 `CitizenGoal`、`TownManager`、旧 `SupplyBoard`、旧 `ConstructionManager` 或 `WorkRamp`；没有删除任何旧路径。未 push、未 commit、未执行 `git reset/checkout/stash`。

---

## 1. 权威依据与复用范围

- `docs/Civitas-重构后AI状态机逻辑-V2.md` 第 19 节第 8 步、第 20 / 20.1 节（10/50/100 NPC 分级、性能指标）。
- `docs/Civitas-AI重构-协议冻结.md`：单任务单认领、单施工格单任务、租约/失败上限、结算可追溯、挂起释放预留、卸载/重载回收等不变量。
- 复用包：`com.civitas.ai.core`、`nav`、`settle`、`supply`、`build`、`need`。
- 新增纯 JDK 代码：
  - 主测试入口：`src/logic/java/com/civitas/ai/stress/StressTests.java`。
  - 仿真与基线采集：`src/main/java/com/civitas/ai/stress/StressSimulation.java`。
  - 配置与结果：`StressConfig.java`、`StressTierResult.java`。
  - 没有新增任何 `net.minecraft.*` / `net.neoforged.*` 引用。

---

## 2. 压测设计

### 2.1 长周期 tick 仿真

每档使用固定 `FakeClock`、固定随机种子和固定 tick 数，按 tick 推进：

1. 创建/排队市民任务，按预算分派，记录从 `OPEN` 到首次认领的等待 tick。
2. 通过 `NavigationAdapter` 发起一次纯逻辑寻路请求，按固定旅行 tick 推进。
3. 执行真实纯逻辑处理器：搬运、取料、存放、合成；结算全部走 `WorldTransactionService`。
4. 按确定性规则触发需求打断：`InterruptCoordinator` + `ActivityStack`，部分恢复、部分挂起超时。
5. 按确定性规则触发玩家接手：`PlayerParticipation` 撤销 NPC 认领、玩家贡献只记一次、释放目标锁。
6. 按确定性规则触发卸载/重载：`WorldTransactionService.unloadCitizen` / `reloadCitizen`，不越过宽限。
7. 周期性创建真实 `ConstructionJob` + 单工作包，使用 `ConstructionPipeline` 认领、执行、验证；部分工作包含高处临时通道。
8. 周期性采样 `PersistStore` 字节数、`Runtime` 已用堆、结算账本环形缓冲长度。
9. 结束后做挂起/活动任务排空、锁与租约核对、材料账本对账。

### 2.2 覆盖矩阵

| 要求覆盖项 | 本次做法 |
|---|---|
| 搬运 | 任务板 `HAUL_LOG` / `HAUL_STONE`，真实 `SettlementIntent.Transfer` |
| 取料 | `FETCH_PLANKS`，从工地容器到市民背包 |
| 合成 | `CRAFT_PLANKS`，注册 `stress:planks` 配方，输入 `oak_log` 产出 `oak_planks` |
| 存放 | `DEPOSIT_PLANKS` / `DEPOSIT_STONE` / `DEPOSIT_LOG` |
| 施工工作包 | 每档构造真实 `ConstructionJob` 与单工作包，`ConstructionPipeline` 执行到 `JOB_COMPLETE` |
| 临时通道共享与拆除 | 独立 `SiteAccessManager` 场景：两个引用共享走廊，最后一个引用释放后自上而下拆除；另有施工高处工作包的真实通道生命周期 |
| 需求打断与挂起超时 | 每档触发数千次 EAT 打断；约 2/3 恢复、1/3 走挂起超时安全交接 |
| 玩家介入 | 玩家接手、贡献只记一次、释放目标锁；另有玩家真实供料解除缺料阻塞的独立场景 |
| 卸载/重载 | 市民在租约内卸载，3 tick 后重载；每档数百次 |
| 故障注入 | 一次部分提交 `RECOVER` 补偿；一次模拟崩溃 `INDETERMINATE` 隔离、不重放 |
| 默认 LEGACY | 每档在切换 NEW 前先验证 supply 与 construction 的 NEW 认领都被默认 LEGACY 拒绝 |

### 2.3 固定随机种子

| 档位 | tick 数 | 种子 |
|---|---:|---:|
| 10 NPC | 40,000 | `0x5EED_0010` = 1592590352 |
| 50 NPC | 30,000 | `0x5EED_0032` = 1592590386 |
| 100 NPC | 24,000 | `0x5EED_0064` = 1592590436 |
| 复现检查（10 NPC） | 2,000 ×2 | `0x5EED_0F11` = 1592594193 |
| 100 NPC 全量复现 | 24,000 | 与 100 NPC 档相同 |

固定种子用于旅行 tick、市民间歇和选择分支；所有集合使用确定性顺序。第 4 组测试还完整重跑了 100 NPC 档，并比较确定性签名。

---

## 3. 10/50/100 NPC 实测基线

### 3.1 环境

- 机器：Windows_NT x64，Intel64 Family 6 Model 183 Stepping 1，24 个逻辑处理器。
- JDK：Java HotSpot(TM) 64-Bit Server VM 21.0.9；JVM 最大堆 4,040 MiB。
- 构建：Gradle 9.3.1，`--offline`，`enableAssertions=true`。
- 运行方式：`stressTest` JavaExec，`logic` classpath。
- 实际总耗时：`stressTest` 单任务约 **10.5 秒**；指定的 8 任务完整命令约 **25.2 秒**（含 Gradle 配置、既有测试与 `regression`）。
- **重要：下表是纯逻辑内存仿真，不是真实 Minecraft MSPT/TPS，也不是真实服务端 tick 延迟。**

### 3.2 基线数据表

| NPC | tick 数 | 单 tick 平均 (µs) | 单 tick p95 (µs) | 单 tick 最大 (µs) | 寻路请求数 | 任务等待平均 (tick) | 任务等待最大 (tick) | 堆 before/peak/after (MiB) | 持久化快照 first/last/max (B) | 主账本环 |
|---:|---:|---:|---:|---:|---:|---:|---:|---|---|---:|
| 10 | 40,000 | 59.146 | 178.800 | 36,089.600 | 39,954 | 3.02 | 9 | 2.6 / 99.1 / 29.0 | 132,696 / 143,688 / 143,688 | 256/256 |
| 50 | 30,000 | 37.875 | 80.100 | 19,867.800 | 60,012 | 18.00 | 43 | 2.4 / 162.6 / 43.0 | 149,832 / 163,016 / 165,388 | 256/256 |
| 100 | 24,000 | 71.436 | 119.900 | 26,153.100 | 120,012 | 12.99 | 75 | 2.4 / 237.7 / 87.0 | 171,000 / 182,804 / 183,600 | 256/256 |

说明：

- 单 tick 时间只统计仿真 tick 主体；持久化采样、堆采样等测试仪表成本在计时之外。但最大 tick 仍会包含 JIT 编译、GC 等运行时偶发停顿，因此最大值的参考价值低于 p95；p95 是更稳定的基线。
- “寻路请求数”是 `NavigationAdapter.requestPath` 的实际调用次数；本次每请求都产生一次路径计算，故 `pathComputations` 与请求数相同。
- “任务等待”定义为任务从 `OPEN`（任务板可见）到首次被认领的 tick 数，不包含执行耗时。
- 堆的 before/after 在强制 GC 后采样；peak 是压测过程中定期采样的 `Runtime.totalMemory - freeMemory` 峰值，不是真实服务端堆。
- 持久化快照字节数是 `PersistStore.save` 对主结算服务和施工结算服务两份文本快照的 UTF-8 字节数之和；采样 8 次，覆盖约 tick 35% 到 100%。它是内存快照格式，不是真实 NBT/SavedData。
- 主账本环容量 256，压测中会填满但不会超过；施工账本环容量 4096，本次最多约 46 条，远未填满。
- 快照随 tick 的增长率分别为 1.08×、1.09×、1.07×；没有随 tick 线性无限增长。

### 3.3 每档工作量

| 指标 | 10 NPC | 50 NPC | 100 NPC |
|---|---:|---:|---:|
| 主循环完成任务 | 37,107 | 55,720 | 111,427 |
| 主循环结算次数 | 37,107 | 55,720 | 111,427 |
| 需求打断次数 | 5,707 | 8,572 | 17,151 |
| 需求恢复次数 | 3,807 | 5,717 | 11,435 |
| 挂起超时安全交接 | 1,900 | 2,855 | 5,716 |
| 玩家接手完成 | 935 | 1,425 | 2,857 |
| 卸载/重载 | 562 / 562 | 820 / 820 | 1,653 / 1,653 |
| 施工工作包任务 | 12 | 12 | 12 |
| 施工波次格数 | 36 | 36 | 36 |
| 施工场景格数 | 5 | 5 | 5 |
| 共享通道引用/拆除 | 2 / 3 | 2 / 3 | 2 / 3 |
| 故障注入 | 1 RECOVER + 1 crash | 1 RECOVER + 1 crash | 1 RECOVER + 1 crash |

> 注：施工工作包固定约每档 12 个波次；每档另有 2 个施工场景作业（地面 4 格 + 高处 1 格带临时通道）。这是刻意的有限真实协议覆盖，不与长 tick 数线性扩张，以免无意义地堆积施工任务。

---

## 4. 不变量验证结果

三档全部 PASS，且第 4 组重复跑 100 NPC 全量档签名一致。

| 不变量 | 验证方法 | 结果 |
|---|---|---|
| 无双重执行 | 每档维护活动 `taskId -> owner`、`targetKey -> owner`、`citizen -> busy` 映射；认领前断言不重复；结束断言全空。同时 `ClaimTable` 的 `byCitizen` / `byTargetKey` 作为第二道互斥。 | PASS |
| 无租约泄漏 | 结束断言：主/施工 `ClaimTable` 为空；`OwnerRegistry` 为空；主/施工 `activeLeases` 为空；主/施工 `activeTask` 对应关系归零。 | PASS |
| 无空间/目标锁泄漏 | 结束断言：主仿真 `SpatialReservationManager.totalHeld()==0`；施工 `reservations.totalHeld()==0`；主/施工 `TargetKeyLockTable.lockedCount()==0`；盒内预留 `totalHolds()==0`；共享通道 `referenceCount()==0` 且状态 `REMOVED`。 | PASS |
| 挂起/打断一致性 | 每档数千次 EAT 打断；断言 SUSPENDED 时租约保留、盒/空间锁释放、旧导航意图停止、背包不动；恢复走 `RestoreCheck`；超时走 `SUSPENDED -> BLOCKED` 并释放执行者与活动栈。 | PASS |
| 无凭空造物 | 主世界和施工世界分别维护“期初库存 + 全部账本分录 = 期末库存”的逐物品、逐库存对账；所有 CREDIT 只允许 `recipe:` / `source:` / `player:` 合法来源；施工账本只允许 DEBIT。食物单独校验 `期末 = 期初 - 实际进食次数`。 | PASS |
| 账本环形缓冲有界 | 8 次采样均断言主/施工账本长度不超过各自容量；主环达到 256/256 后不再增长。 | PASS |
| 持久化快照有界 | 8 次采样；断言首样本非空、最大值不超前样本 32 KiB 以上、末样本不超首样本 32 KiB 以上、最大最小差 ≤ 32 KiB；实测增长 1.07–1.09×。 | PASS |
| 默认 LEGACY 仍拒绝 NEW | 每档切换 NEW 前，分别对 supply 和 construction 发起 NEW 认领；断言 `OwnershipDeniedException.current()==LEGACY`，且没有租约、owner、账本或目标锁残留。切换后断言 `router.defaultMode()` 仍是 LEGACY。 | PASS |
| 故障隔离/补偿 | 部分提交注入 `failCommitAfter(1)`：断言 `RECOVER`、补偿账本、库存不变；崩溃注入 `crashCommitAfter(0)`：断言 `INDETERMINATE`、无账本行、库存不变、任务隔离、`recoverFromCrash` 不重放。 | PASS |
| 固定种子可复现 | 第 4 组用固定种子跑两次 10 NPC 小档，再完整重跑一次 100 NPC 大档；比较导航计数、等待统计、快照序列、工作量与材料总量签名。 | PASS |

另外每档均断言：

- `PlayerParticipation.activeClaims()` 为空；玩家贡献第一次成功、第二次被拒绝。
- `InterruptCoordinator.suspendedLeaseCount()==0`，`supplyWaits` 为空。
- 每个 `NavigationAdapter.activeRequest()==null`，`ControlArbiter.activeChannels()==0`。
- 每档 `FakeClock` 只前进，不后退；`sleep`/`await` 不参与仿真。
- 每档结束时 `mainWorld.unsettledIntents().size() <= 1`（仅保留刻意注入的崩溃探针）。

---

## 5. 构建与运行结果

指定命令（实际执行）：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore navClimb settlement supplyChain constructionProto needActivity stressTest regression
```

结果：

| 任务 | 结果 |
|---|---|
| `logicCore` | 10/10 组，433 断言，PASS |
| `navClimb` | 10/10 组，207 断言，PASS |
| `settlement` | 14/14 组，240 断言，PASS |
| `supplyChain` | 10/10 组，137 断言，PASS |
| `constructionProto` | 10/10 组，156 断言，PASS |
| `needActivity` | 10/10 组，135 断言，PASS |
| `stressTest` | 4/4 组，3,780,113 断言，PASS |
| `regression` | PASS：`travel, crafting, smelting, skins, construction, storage, ramps, cadence` |
| 整体 | `BUILD SUCCESSFUL`，约 25.2 秒 |

`stressTest` 的 4 组为：

1. 10 NPC / 40,000 tick。
2. 50 NPC / 30,000 tick。
3. 100 NPC / 24,000 tick。
4. 固定种子复现（10 NPC 小档两次 + 100 NPC 全量档一次）。

`build.gradle` 新增：

```groovy
tasks.register('stressTest', JavaExec) {
    group = 'verification'
    description = 'Run the pure-logic 10/50/100 NPC long-run stress baseline (not Minecraft MSPT/TPS).'
    dependsOn tasks.named('logicClasses')
    classpath = sourceSets.logic.runtimeClasspath
    mainClass = 'com.civitas.ai.stress.StressTests'
    workingDir = layout.buildDirectory.get().asFile
    enableAssertions = true
}
tasks.named('check') { dependsOn 'stressTest' }
```

没有改动 `logicCore`、`navClimb`、`settlement`、`supplyChain`、`constructionProto`、`needActivity`、`regression` 的实现或测试。

---

## 6. 为什么仍然没有删除旧路径

V2 第 19 节第 8 步的原话是“多 NPC 长期压力测试，确认新系统接管后删除旧路径”。本次只完成了前半句的**纯逻辑压测**，没有完成“新系统接管真实世界”的确认，因此不能删除旧路径：

1. **默认仍是 LEGACY**：真实 `CitizenGoal` / `TownManager` / 旧 `SupplyBoard` / 旧 `ConstructionManager` / `WorkRamp` 仍拥有真实市民与真实建筑控制权；NEW 只在测试内存实体上开启。
2. **没有真实接管验证**：没有接真实导航、真实攀爬、真实容器/NBT、真实方块、真实需求/饥饿/天气/床、真实施工进度、真实服务端 tick 或真实存档。
3. **第 3～7 步的游戏内验证未执行**：真实攀爬碰撞、真实容器/存档 NBT、真实配方/燃料/余物、真实施工与权限、真实需求与玩家接管、真实服务端 TPS 都仍是未验证状态。按 V2 门禁，未通过游戏验证不得扩大迁移，更不得删除旧路径。
4. **纯逻辑压测不能替代真实并发/主线程验证**：本压测证明的是内存协议、账本、锁、租约、活动栈、故障隔离和确定性基线；它不能证明真实 Minecraft 主线程、区块加载、实体卸载、容器事件或玩家并发下的行为。
5. **保留回滚与对比能力**：旧路径是当前唯一可回滚的真实执行路径；在真实接管未确认前删除会破坏 LEGACY 回滚门禁，也违反“严禁删除旧路径”的硬限制。
6. **默认 NEW 未切换**：没有任何真实对象被切到 NEW，删除旧路径会让真实世界直接失去执行者。

结论：**第 8 步的逻辑压测门禁通过；真实接管门禁未通过，旧路径必须保留。**

---

## 7. 游戏内验收清单（第 3～8 步汇总）

> 当前状态：**全部未执行 / 待验收**。本清单把第 3～7 步报告中的“必须进游戏才能验证项”与第 8 步的真实服务端性能项合并，供回到电脑后逐项打勾。任何一项未做，都不得宣称真实接管完成，也不得据此删除旧路径。

| 编号 | 验收步骤 | 预期 | 通过标准 | 关联步骤 |
|---|---|---|---|---|
| G01 | 在真实世界放置 2 格高梯子/脚手架，让 1 名市民上下各 10 次 | 原版 `PathNavigation` 能生成可走路径，进入直驱/攀爬，不反复跳 | 10 次上行 + 10 次下行均到达；无卡墙、无坠落伤害、无长时间停滞；记录实际路径/直驱切换次数 | 3 |
| G02 | 1 格宽通道内让 2 名市民相向通过 | 能识别占用、让行或侧移，不互相挤压/重叠 | 双方均通过；无窒息/推入方块；任务不因对顶永久卡死 | 3 |
| G03 | 市民攀爬时玩家从底部拆掉 1～2 格通道 | 市民安全退出或落到可站立面，不继续沿已拆通道直驱 | 无卡在空中/方块内；任务安全挂起或重新规划；实际掉落物可追踪 | 3 |
| G04 | 市民寻路/攀爬时卸载并重载区块 | 旧路径失效并重新计算，不出现幽灵路径 | 任务继续或安全重开；无跨区块 stale callback；无主线程长时间卡顿 | 3 |
| G05 | 市民站在“靠近但够不到”的位置尝试施工 | `ArrivalEvaluator` 不误判到达，不产生放置 | 视线/交互距离检查生效；市民换站位或准备通道；目标格不被远程放置 | 3 |
| G06 | 真实服务端 tick 下触发寻路超时、跳跃请求和控制冲突 | 超时安全停止，跳跃不与移动抢占，冲突有明确拒绝 | 无同一实体双控制；无无限重试；日志能解释失败原因 | 3 |
| G07 | 真实箱子放入预留库存后，玩家取走预留物品 | 预留失效、任务进入等待供料/重规划，不重复扣料 | 账本只有一次真实移动；玩家取走量与库存差一致；任务不静默完成 | 4 |
| G08 | 市民真实背包满时执行取料/存放 | 不丢材料，生成 DEPOSIT_ITEM/托管义务 | 背包+容器+托管总量守恒；玩家可见“背包满/待存放”原因 | 4 |
| G09 | 活动任务/租约/预留/托管义务写入真实 NBT/SavedData 后退出重进 | 读档恢复任务、租约、预留与义务，不产生不可领取任务 | 读档后任务能继续或重新开放；无黑户材料；读档不长时间卡主线程 | 4 |
| G10 | 市民在 400 tick 卸载宽限内重载，以及超过宽限后重载 | 宽限内继续；超时后背包材料进托管并生成义务 | 两种时序都无材料丢失/复制；跨重启计时一致 | 4 |
| G11 | 用真实工作台/熔炉执行合成/熔炼，包含缺工具、缺燃料、余物 | 缺料/缺工具/缺燃料在预检阻塞；成功时输入/燃料/输出/余物精确 | 物品逐项对账；失败的合成不消耗输入/燃料；命名物品不被当普通材料 | 4 / 5 |
| G12 | 真实死亡/掉落/熔岩/爆炸/玩家拾取场景 | 掉落被追踪，恢复不自动重放未知结果 | 无重复扣料/重复补料；恢复记录可见；任务可解释地失败或重开 | 4 |
| G13 | 服务端在结算 COMMIT 中途崩溃并重启 | 未决 intent 被隔离，不自动重发 | 无双重扣料；库存与账本一致；恢复记录明确“outcome unknown” | 4 / 8 |
| G14 | 真实容器/ItemStack/组件参与 HAUL/FETCH/DEPOSIT | 数量、槽位、堆叠上限、预留与转移一致 | 玩家取走与 NPC 搬运并发时无负库存/复制；账本逐条可追溯 | 5 |
| G15 | 真实树木砍伐/树叶遮挡/掉落物 + 来源记录 | 树叶未清时不产原木；原木来源可追踪 | 无凭空原木；`Provenance` 指向真实采集/掉落；清理依赖可解除 | 5 |
| G16 | 真实控制开关/NBT 持久化后重载 LEGACY/NEW/SHADOW | 默认仍 LEGACY；切 NEW 不产生双所有者 | 真实 LEGACY 市民主动登记 owner；同一市民/目标同一时刻只有一个所有者 | 5 |
| G17 | 真实方块放置/拆除、权限检查、区块边界、方块实体 | 只允许合法施工格；失败有原因 | 世界方块变化与账本一致；不越权、不跨未加载区块、不破坏方块实体 | 6 |
| G18 | 施工时玩家方块、蓝图楼梯/梯子/脚手架与临时通道相邻 | 只回收登记过的临时格，玩家/蓝图方块不被拆 | 拆除自上而下；玩家/蓝图方块原样保留；无木板施工楼梯 | 6 |
| G19 | 高处目标由真实临时通道到达，并让 2 名市民共享同一通道 | 共享引用计数正确，最后一个引用释放后才拆除 | 无人时才能 CLEAR；拆除顺序自上而下；中途有人占用时等待 | 6 |
| G20 | 2 名建筑工同时认领相邻/同一施工格，站位落在队友待建格 | 同一施工格最多一个有效任务；站位不占活动 BUILD_BLOCK 目标 | 无双重认领；无人站在待建格卡死；工作包 cursor 不回退、不假完成 | 6 |
| G21 | 跨 phase 的真实施工推进与缺料重规划 | phase 门禁生效；缺料 BLOCKED 并释放执行者 | 前序 phase 未验证不得开后续；重规划不重复扣料；完成判定经过逐格验证 | 6 |
| G22 | 将 `CitizenGoal` / `TownManager` / 旧 `ConstructionManager` / `SupplyBoard` / `WorkRamp` 接入真实世界（先 SHADOW/LEGACY 对照） | 同一实体/目标不被新旧双执行；旧路径可回滚 | 默认 LEGACY 下 NEW 零写入；切换 NEW 后旧路径不再执行；有明确开关审计 | 5 / 6 / 8 |
| G23 | 真实饥饿、睡眠、雨雪、床、食物容器触发需求打断 | EAT/SLEEP/SHELTER 按冻结优先级挂起；超时安全交接 | 背包材料保留；箱内预留释放；短期保留认领；超时后 BLOCKED 且执行者释放 | 7 |
| G24 | 需求打断时真实导航、真实空间锁、真实工地箱预留 | 打断安全边界只停止旧意图，不发起新寻路 | 旧路径停止；空间锁释放；箱内预留释放；任务恢复前重新验证需求/库存/站位/目标 | 7 |
| G25 | 玩家在游戏内接手 NPC 任务、放置方块、贡献材料、释放目标 | 玩家/NPC 不双写；贡献只记一次；目标锁正确释放 | 任务版本变化时贡献被拒；NPC 不能在玩家持有目标时认领；释放后 NPC 可重新认领 | 7 |
| G26 | 需求活动栈、挂起租约、玩家目标锁、贡献板、控制开关写入真实存档后重载 | 读档不产生重复认领/重复贡献/悬挂租约 | 活动栈与租约一致；超时任务可安全回收；GUI 能显示挂起原因 | 7 |
| G27 | 真实服务端上运行 10/50/100 NPC 长周期场景（建议至少 30 分钟） | 记录真实 MSPT/TPS、寻路次数、任务等待、堆、存档增长 | 阈值由本次真机基线确定；无持续 MSPT 恶化、无内存/存档线性增长、无锁泄漏 | 8 |
| G28 | 真实服务端上重复卸载/重载、区块卸载、崩溃恢复与故障注入 | 任务继续/重开/隔离均有明确原因，不双执行 | 无黑户任务、无幽灵租约、无材料复制/丢失；恢复记录可审计 | 8 |
| G29 | 真实服务端上让多个市民共享/拆除临时通道并卸载通道所在区块 | 共享引用、DRAINING、自上而下拆除在真实区块下仍正确 | 玩家/蓝图方块不被拆；通道未加载时有明确等待/恢复路径 | 6 / 8 |
| G30 | 真实世界确认旧路径删除门禁 | 新系统接管后旧路径删除；默认 NEW 才允许删除 | `CitizenGoal`/`TownManager`/旧 Supply/Construction/WorkRamp 均不再执行；回滚开关与审计齐全；无默认 LEGACY 依赖 | 8 |

### 7.1 真机验收记录模板

每项至少记录：

- 游戏版本、NeoForge 版本、存档名、维度、坐标、区块加载状态。
- NPC 数量、任务 ID、目标 `targetKey`、控制开关（LEGACY/NEW）。
- 复现步骤、预期、实际、截图/日志、MSPT/TPS 采样（若适用）。
- 结果：`PASS` / `FAIL` / `BLOCKED`，以及失败原因和关联日志行。

未记录环境与实际结果的项，不得标记通过。

---

## 8. 未验证项与不得宣称

1. 本报告没有真实 Minecraft MSPT/TPS；不能把 59–71 µs 的纯逻辑单 tick 均值等同于真实服务端 tick。
2. 没有真实 `PathNavigation`、碰撞箱、实体物理、多人攀爬或真实区块行为。
3. 没有真实 `Container`/`ItemStack`/NBT/SavedData；`PersistStore` 只是内存文本快照。
4. 没有真实 `CitizenGoal`/`TownManager`/`SupplyBoard`/`ConstructionManager`/`WorkRamp` 接线。
5. 没有真实 GUI、头顶文字、审批/自动审批。
6. 没有真实主线程并发、玩家并发、区块卸载事件或服务端崩溃恢复。
7. 没有删除旧路径，没有切换默认 NEW，没有接管真实世界。
8. 本压测的“无双重执行/无锁泄漏/无造物”只在纯逻辑内存协议与测试夹具范围内成立；真实世界仍需按第 7 节逐项验收。

---

## 9. 保护文件与边界复核

- 未修改/删除：`DevBridge.java`、`CitizenGoal.java`、`MaterialGatherer.java`、`TownManager.java`、`WorkRamp.java`、`RampSmoke.java`、`make-civitas-warm.py`。SHA-256 与本步开始时逐文件一致。
- 未修改 `AGENTS.md`、`designs/`、任何 `*_station.json`。
- 未删除 `WorkRamp`、`CitizenGoal` 旧逻辑、`ConstructionManager`、`SupplyBoard` 等旧路径。
- 默认控制权仍为 LEGACY；没有真实 NEW 切换。
- 未启动游戏客户端；未 push；未 commit；未执行 `git reset/checkout/stash`。
- 新增代码不含 `net.minecraft.*` / `net.neoforged.*` import；压测材料来自显式初始库存、注册配方、真实 `WorldResourcePort` 采集和真实玩家供料，不凭空生成。

---

## 10. 完成判定

- [x] `stressTest` 全绿，10/50/100 三档数据打印。
- [x] 固定随机种子；10 NPC 双跑与 100 NPC 全量复跑签名一致。
- [x] 无双重执行、无租约/锁泄漏、无凭空造物、账本/快照有界、默认 LEGACY 拒绝 NEW，五类不变量每档断言。
- [x] 既有 6 组逻辑测试与 `regression` 仍绿。
- [x] 旧路径未删除；默认 LEGACY；未接管真实世界。
- [x] 受保护源码与他人文件未改；未开客户端；未 commit。
- [ ] 真实游戏内验收清单（第 7 节 G01–G30）：**未执行，待用户回到电脑后逐项验收**。
- [ ] 真实接管确认与旧路径删除：**未做，不在本步宣称范围**。
