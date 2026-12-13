# Civitas AI 重构第 2 步：纯逻辑任务核心及单元测试

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml 已配置）。不要读取或写出任何 API key / 令牌。

## 硬限制
- 只在本目录工作。不要用 Grok Build。不要 push。不要启动游戏客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_REPORT.md。
- 禁止 git reset / checkout / stash drop。必须保留这些未提交改动原样：
  - src/dev/java/com/civitas/town/DevBridge.java
  - src/main/java/com/civitas/entity/CitizenGoal.java
  - src/main/java/com/civitas/entity/MaterialGatherer.java
  - src/main/java/com/civitas/town/TownManager.java
  - src/main/java/com/civitas/town/WorkRamp.java
  - src/smoke/java/com/civitas/entity/RampSmoke.java
  - make-civitas-warm.py
- 不要删除 TEST、CivitasTest、CivitasWarm、HallFix；不要写入 Desktop\Minecraft 或 PCL。
- 不要改 CitizenGoal 去跑新状态机；不要给 BuildTask 加字段冒充 WorkPackage；不要删除 WorkRamp；不要生成缺失材料或食物。
- 默认控制权仍为 LEGACY。不接世界、不移动实体、不认领真实任务、不修改存档、不切换任何城镇到 NEW。
- 不要开始第 3 步（导航与攀爬）。
- 不要 git commit（提交由协调者处理）。
- PowerShell 5：命令用分号，不要用 &&。

## 权威依据（先完整阅读）
1. docs\Civitas-重构后AI状态机逻辑-V2.md（尤其第 5、6、7、8、12、18、19 节）
2. docs\Civitas-AI重构-协议冻结.md 第 3～8 节、第 12 节账本字段、第 14 节（新旧控制权概念，但本步不接世界）、第 17.2、17.3、附录 A。

## 要实现的纯逻辑核心
包名建议：`com.civitas.ai.core`，放在 `src/main/java/com/civitas/ai/core/`。
**禁止 import 任何 Minecraft / NeoForge 类**（不要 net.minecraft.*、net.neoforged.*）。只用 JDK。

至少实现（类名可微调，语义必须满足冻结文档）：
1. `TaskStatus` / `TaskRecord` — 冻结 3.1 字段语义（可按 Java 习惯命名，语义不得减少）
2. `TaskStateMachine` — 全部合法/非法转换守卫；终态不可复活；进入 BLOCKED/终态释放执行者
3. `ClaimTable`（ClaimManager）— byCitizen/byTask 双向索引；一人一生产租约；claimEpoch/taskRevision/leaseExpireTick；旧令牌 STALE_TOKEN
4. `DependencyGraph` — 有向依赖、环检测、共享依赖引用计数、最后消费者取消
5. `DemandKey` + 需求聚合 — 城镇/物品/目的地/优先级去重；扣除可分配库存与在途（不重复计入）
6. `WorkPackage` + `BlockOperation` — 游标；单格失败不回退已完成格；不虚报完工
7. `LedgerEntry` + 简易账本 — operationId 幂等（同一 operationId 不得重复扣/记）
8. `FakeClock` — 统一 tick，供租约到期测试
9. `SchemaVersion` 读写往返；未知版本必须拒绝（不得静默覆盖）
10. `ControlMode` 默认 `LEGACY`（枚举即可；本步不接世界）

可选但推荐：`ActivityMode`/`ActionState`/`LifecycleState` 三轴枚举（纯数据，便于后续）。

## 单元测试入口
项目目前没有标准 JUnit 源集；已有 regression 源集依赖 Minecraft Bootstrap。
请新增**不依赖 Minecraft 的**纯逻辑测试入口，例如：
- `src/logic/java/com/civitas/ai/core/LogicCoreTests.java`（自带 main + assert）
- 在 build.gradle 增加 `logic` sourceSet 与 `logicCore` JavaExec 任务（enableAssertions=true）
- logic 的 compile/runtime 只需能编译运行纯逻辑测试；不要破坏现有 `dev`/`smoke`/`regression`/`verifyReleaseJar`/`check`
- `check` 可额外 dependsOn `logicCore`，但必须保证现有 regression 仍可用

测试矩阵（冻结 17.2 第 4 条，必须全部覆盖并打印通过项）：
1. 全部合法/非法状态转换
2. claimEpoch/taskRevision 旧令牌拒绝
3. 一人一生产租约
4. 租约到期/改派/终态释放
5. BLOCKED 释放执行者
6. 依赖环、共享依赖、最后消费者取消
7. 需求聚合去重、在途扣除
8. 工作包游标/单格失败不回退已完成格
9. 账本/operationId 幂等
10. SchemaVersion 读写往返与未知版本拒绝

## 构建与测试命令（必须实际跑）
环境：
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
```
命令（PowerShell 用分号）：
1. `.\gradlew.bat --offline logicCore`（或你注册的任务名）
2. `.\gradlew.bat --offline regression`（确认未破坏）

记录：命令、退出码、通过/失败数量。没跑的不要写成通过。不要联网下载依赖。

## 报告
写中文短报告：`docs\Civitas-AI重构-第2步报告.md`
内容：实现了哪些类/文件、测试命令与结果、未做事项（明确未开始第 3 步）、未提交旧改动仍保留。

另写 `DSH_REPORT_STEP2.md` 短报告（不要覆盖 DSH_REPORT.md / DSH_REPORT_FREEZE.md）。

## 完成判定
- 纯逻辑核心就位且无 Minecraft 依赖
- logicCore 测试矩阵全绿
- regression --offline 仍通过（若失败，说明是否与本步无关；尽量不破坏）
- 未改那 6 个未提交源码文件的内容（git diff 它们应仍只是原有改动）
- 未 commit、未 push、未开客户端、未进第 3 步
