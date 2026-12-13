# Civitas AI 重构第 2 步报告

- 步骤：第 2 步，纯逻辑任务核心及单元测试。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 结论：纯逻辑核心已就位，`logicCore` 测试矩阵 10/10 通过；`regression` 与完整 `check` 离线通过；未接世界、未切换任何城镇到 `NEW`，默认控制权仍为 `LEGACY`。

## 1. 实现内容

包：`com.civitas.ai.core`，源码位于 `src/main/java/com/civitas/ai/core/`，仅使用 JDK（`java.*`）。已用 grep 检查，无 `net.minecraft.*` / `net.neoforged.*` 引用。

| 文件 / 类 | 语义 |
|---|---|
| `TaskStatus` | 冻结的 9 个生命周期状态；区分终态、持有租约、必须释放执行者。 |
| `TaskRecord` | 3.1 字段语义：身份、目标、调度、状态、依赖、租约/版本、资源、schema；状态字段只能由状态机写入。 |
| `TaskStateMachine` | 完整合法/非法转换表；SUCCESS 必须有校验证据；终态不可复活；进入 `OPEN`/`BLOCKED`/终态释放租约并清理操作/预留。 |
| `ClaimTable` / `ClaimToken` | `byTask`、`byCitizen`、`byTargetKey` 双向/目标索引；一人一生产租约；epoch/revision/expiry 校验；旧令牌 `STALE_TOKEN`；续租、改派、终态释放。 |
| `DependencyGraph` | 有向依赖、环检测、深度限制、共享依赖引用计数、最后消费者取消报告。 |
| `DemandKey` / `DemandAggregator` | 按城镇/物品/目的地/优先级聚合去重；扣除库存、唯一在途承诺、预留，不重复计入。 |
| `WorkPackage` / `BlockOperation` | 工作包游标；CHECK→…→SETTLE 单格阶段；失败格可跳过但不回退已完成格，不虚报完工。 |
| `LedgerEntry` / `Ledger` / `ItemInventory` | 简易内存账本；同一 `operationId` 先查重再改库存，重放返回原记录且不重复扣/记。 |
| `FakeClock` | 统一 tick，供租约到期测试。 |
| `SchemaVersion` / `VersionedDocument` | 版本 token 与文档读写往返；未知版本拒绝，不静默覆盖。 |
| `ControlMode` | `LEGACY`、`SHADOW`、`NEW`；默认 `LEGACY`，`SHADOW` 不可认领。 |
| `ActivityMode` / `ActionState` / `LifecycleState` | 三轴纯数据枚举，供后续接世界使用。 |

构建脚本：`build.gradle` 新增无 Minecraft/NeoForge classpath 的 `logic` sourceSet 和 `logicCore` JavaExec 任务（`enableAssertions=true`），并让 `check` 依赖 `logicCore`；原有 `dev`、`smoke`、`regression`、`verifyReleaseJar` 保持不变。

## 2. 测试命令与结果

统一设置：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
```

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `.\gradlew.bat --offline logicCore` | 0 | 10/10 测试组通过，433 条断言；覆盖全部 10 项矩阵。 |
| `.\gradlew.bat --offline regression` | 0 | `Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence` |
| `.\gradlew.bat --offline check` | 0 | 包含 `logicCore`、`regression`、`jar`、`verifyReleaseJar`，全部通过。 |

测试入口：`src/logic/java/com/civitas/ai/core/LogicCoreTests.java`，自带 `main` 和断言，失败时退出码非零。矩阵覆盖：状态转换全组合、旧令牌、一人一租约/目标锁、到期/改派/终态释放、BLOCKED 释放、依赖环/共享依赖/最后消费者、需求去重与在途扣除、工作包游标/失败格、账本幂等、Schema 往返与未知版本拒绝。

说明：实施过程中首次配置 `logicCore` 时把依赖任务误写为 `mainClasses`，Gradle 在配置阶段退出 1；修正为 `compileJava` 后完成上述最终测试。逻辑断言未出现失败。

## 3. 未做事项与边界

- 未开始第 3 步（导航与攀爬）；未新增 `NavigationAdapter`、`ClimbController` 或任何寻路逻辑。
- 未接 Minecraft/NeoForge 世界，未移动实体，未认领真实任务，未修改存档，未向任何城镇切换 `NEW`。
- 未删除或改写 `CitizenGoal`、`BuildTask`、`WorkRamp`；未给 `BuildTask` 加字段冒充 `WorkPackage`。
- 未生成任何缺失材料或食物；账本测试中的 `ItemInventory` 仅为纯内存测试数据。
- 未执行 `git commit`、`git push`，未启动游戏客户端，未使用 Grok Build，未读取/写出任何 API key 或令牌。
- 未覆盖 `DSH_TASK_NEXT.md`、`DSH_CONTINUE.md`、`DSH_TASK.md`、`DSH_TASK_FREEZE.md`、`DSH_REPORT.md`、`DSH_REPORT_FREEZE.md`。

## 4. 未提交旧改动

本步开始与结束时对以下文件计算 SHA-256，结果完全一致，内容未被修改：

- `src/dev/java/com/civitas/town/DevBridge.java`
- `src/main/java/com/civitas/entity/CitizenGoal.java`
- `src/main/java/com/civitas/entity/MaterialGatherer.java`
- `src/main/java/com/civitas/town/TownManager.java`
- `src/main/java/com/civitas/town/WorkRamp.java`
- `src/smoke/java/com/civitas/entity/RampSmoke.java`
- `make-civitas-warm.py`

这些原有未提交改动仍保留；本步只新增 `src/main/java/com/civitas/ai/core/`、`src/logic/java/com/civitas/ai/core/LogicCoreTests.java`、`build.gradle` 改动及本报告。
