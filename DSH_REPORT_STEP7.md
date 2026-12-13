# DSH_REPORT_STEP7

- 步骤：Civitas AI 重构第 7 步，需求活动栈与玩家参与（纯逻辑）。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 模型：OpenCode Go `deepseek-v4.1-flash`；未读取/写出 API key。
- 结论：`com.civitas.ai.need` 纯 JDK 原型已完成；默认 `LEGACY`，`NEW` 只在测试显式开启；`needActivity` 10/10 组 135 断言通过；既有五套 + `regression` 仍绿；未启动客户端；未 commit；未开始第 8 步。

## 新增/修改

- 新增 `src/main/java/com/civitas/ai/need/`：`ActivityStack`、`ActivityFrame`、`NeedPriority`、`NeedKind`、`NeedSignals`、`NeedDecision`、`NeedEvaluator`、`FoodStockPort`、`BoxReservationPort`、`NavigationIntentPort`、`InterruptPorts`、`InterruptCoordinator`、`RestoreCheck`、`PlayerWorkClaim`、`ContributionBoard`、`PlayerParticipation`。
- 新增 `src/logic/java/com/civitas/ai/need/NeedActivityPrototypeTests.java`。
- `build.gradle` 只追加 `needActivity` JavaExec 与 `check` 依赖，未改既有任务。
- 新增报告：`docs/Civitas-AI重构-第7步报告.md`、本文件。

## 验证结果

指定命令：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore navClimb settlement supplyChain constructionProto needActivity regression
```

| 套件 | 结果 |
|---|---|
| logicCore | 10/10 组，433 断言 |
| navClimb | 10/10 组，207 断言 |
| settlement | 14/14 组，240 断言 |
| supplyChain | 10/10 组，137 断言 |
| constructionProto | 10/10 组，156 断言 |
| needActivity | 10/10 组，135 断言 |
| regression | PASS |

`needActivity` 覆盖：LEGACY 拒绝、严格优先级打断、同级/更低拒绝、重复压栈拒绝、默认深度 3、打断释放箱内预留/空间锁并保留背包、挂起超时安全交接、恢复前版本/目标/需求验证、缺粮不造假、辅助需求不建第二租约、玩家接手撤销 NPC 认领/目标互斥（受保护 NPC 申领入口）/贡献一次、玩家真实库存供料解除缺料阻塞。

## 约束复核

- 未修改 `DevBridge.java`、`CitizenGoal.java`、`MaterialGatherer.java`、`TownManager.java`、`WorkRamp.java`、`RampSmoke.java`、`make-civitas-warm.py`、`AGENTS.md`、`*_station.json`、门牌相关他人文件；SHA-256 快照逐文件复核通过。
- 未删除 `WorkRamp`；未改旧路径运行行为；未接管真实世界/`CitizenGoal`；未切换 `NEW`；未改 GUI；未 push；未 `git reset/checkout/stash`；未 commit；未启动游戏客户端；未进入第 8 步。
- 新代码无 `net.minecraft.*` / `net.neoforged.*` import；无凭空食物/材料。

## 未验证项

- 未接真实 `CitizenGoal`/`TownManager` 的饥饿、睡眠、天气、床、食物容器、实体生命周期。
- 未接真实导航、世界、工地箱、`ContainerPort` 预留、`WorldTransactionService` 完整结算；`BoxReservationPort`/`NavigationIntentPort` 是纯端口。
- 未持久化 `ActivityStack`、挂起租约、玩家目标锁、贡献板、控制权开关；未验证读档恢复。
- 未接 GUI/头顶文字/审批；未做多 NPC 压力与性能测试（第 8 步范围）。
- 不得宣称本步可以接管真实市民需求或 GUI；严格优先级下 `SHELTER` 不能打断 `EAT`。
