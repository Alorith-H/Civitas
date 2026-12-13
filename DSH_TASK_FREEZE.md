# Civitas AI 重构第 1 步：协议冻结文档（仅文档，不改代码）

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（项目 dsh-opencode-go.patch.yml 已配置，不要改密钥，不要读取或写出任何 API key）。

## 硬限制
- 只改/新增文档，禁止修改任何 .java、资源、构建脚本、测试代码。
- 禁止覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md。
- 禁止删除 TEST、CivitasTest、CivitasWarm、HallFix；不要写入 Desktop\Minecraft 或 PCL。
- 禁止 git reset / checkout / stash drop；必须保留现有未提交改动：
  - src/dev/java/com/civitas/town/DevBridge.java
  - src/main/java/com/civitas/entity/CitizenGoal.java
  - src/main/java/com/civitas/entity/MaterialGatherer.java
  - src/main/java/com/civitas/town/TownManager.java
  - src/main/java/com/civitas/town/WorkRamp.java
  - src/smoke/java/com/civitas/entity/RampSmoke.java
  - make-civitas-warm.py（未跟踪）
- 不要 push，不要启动游戏客户端，不要进入第 2 步实现。
- 不要使用 Grok Build。

## 权威方案
先完整阅读：docs\Civitas-重构后AI状态机逻辑-V2.md
重点：第 5、6、7、8、9、11、12、14、15、18、19、20 节。V2 是权威，不要擅自改方案结论。

## 你要产出的唯一新文件
写出中文冻结文档：docs\Civitas-AI重构-协议冻结.md

（docs\Civitas-重构后AI状态机逻辑-V2.md 已经存在，不要改写其正文。）

## 冻结文档必须包含
1. 文档元信息：步骤 1 / 只冻结协议 / 依据 V2 / 统计时刻说明
2. 当前代码真实现状（必须重新打开文件统计行数，不要沿用旧约数）：
   - CitizenGoal.java
   - TownManager.java
   - ConstructionManager.java（注意在 city 包，不是 town）
   - SiteBoard.java（city 包）
   - SupplyBoard.java
   - WorkRamp.java
   - MaterialGatherer.java
   - BuildTask.java、TownStorage.java、TownSavedData.java、CitizenBlocks.java、TravelProgress.java
   记录真实行数、包路径、关键入口（State 枚举、claim/release、startTravel/beginMove、WorkRamp 木板楼梯路径等）
3. 任务生命周期与允许转换（含 BLOCKED、租约、版本、终态释放）
4. 市民三轴：ActivityMode、ActionState、LifecycleState
5. ConstructionJob → WorkPackage → BlockOperation
6. 每 tick 固定顺序
7. 依赖图、需求聚合、阻塞时释放执行者
8. 认领租约：claimEpoch、taskRevision、leaseExpireTick；一人一个生产租约
9. NavigationAdapter 唯一入口 + ClimbController；到达判定；站位不得占用其他活跃建造目标格
10. 登高顺序：脚手架优先 → 梯子 → 泥土/圆石兜底；禁止木板施工楼梯
11. 临时通道生命周期与自上而下回收
12. WorldTransactionService 与账本；禁止凭空补材料/食物
13. 失败分类、冷却、保存/卸载/恢复
14. 新旧控制权功能开关；同一实体或目标不得双重执行
15. 与当前代码对应关系：哪些现有类将来承接哪一层；新系统接管前必须保留的旧路径
16. 「现状差异」专节：代码与 V2 冲突处只记录，不改方案、不改代码
17. 第 1 步完成判定，以及进入第 2 步（纯逻辑任务核心及单元测试）的前提

## 完成后
- 更新或新建一份短报告到 DSH_REPORT_FREEZE.md（不要覆盖 DSH_REPORT.md），说明写了哪些文件、未改代码、未提交源码改动仍在。
- 不要 git commit（提交由协调者处理）。
- 不要开始第 2 步。
