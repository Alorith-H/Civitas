# Civitas AI 重构第 6 步：纯逻辑施工协议层（工作包/单格/空间预留/临时通道）

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml）。不要读取或写出任何 API key。

## 硬限制
- 不用 Grok Build。不 push。不启动游戏客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_TASK_STEP2/3/4/5.md、DSH_REPORT*.md（可新建 DSH_REPORT_STEP6.md）。
- 禁止 git reset/checkout/stash。必须原样保留：
  DevBridge.java、CitizenGoal.java、MaterialGatherer.java、TownManager.java、WorkRamp.java、RampSmoke.java、make-civitas-warm.py
- **不要改、不要删 AGENTS.md**（未跟踪，非本重构产物）。
- 不要删除 WorkRamp；不要改旧路径运行行为；不要接管真实世界/CitizenGoal；**不要切换 NEW**。
- **不要开始第 7 步**。
- 不要 git commit（协调者提交）。
- PowerShell 用分号。不得凭空生成材料。禁止木板施工楼梯。

## 权威依据
1. docs\Civitas-重构后AI状态机逻辑-V2.md 第 13 节、第 19 节第 6 步、第 10/11 登高与通道
2. docs\Civitas-AI重构-协议冻结.md 第 5、9.5、10、11 节（ConstructionJob→WorkPackage→BlockOperation、站位、登高、临时通道）
3. 复用：
   - com.civitas.ai.core：WorkPackage、BlockOperation、TargetKey、TaskStateMachine、ClaimTable、ControlMode…
   - com.civitas.ai.nav：TemporaryAccess、AccessPlanner、AccessRegistry、SpatialReservationManager、BuildTargetRegistry、StandSelector…
   - com.civitas.ai.settle：WorldTransactionService（扣料/账本）
   - com.civitas.ai.supply：ControlRouter/OwnerRegistry（默认 LEGACY，防双重执行）
4. **不要破坏** logicCore、navClimb、settlement、supplyChain

## 要实现（纯 JDK，禁止 net.minecraft.* / net.neoforged.*）
建议包：`com.civitas.ai.build`，`src/main/java/com/civitas/ai/build/`。

### 1. ConstructionJob（施工域）
- blueprintVersion、phase、材料清单、工序计划、total/completed operations、schemaVersion
- 只发工作包/任务，不移动市民、不直接改世界
- 完工判定：逐格验证，不得只信计数器

### 2. ConstructionPipeline / WorkPackageScheduler
- 从 ConstructionJob 切出相邻工序兼容的 WorkPackage（8～32 可配置，测试用小包即可）
- 认领：一人一生产租约；同一格 targetKey 互斥（建造/拆除/玩家接手）
- 默认 LEGACY：NEW 管道拒绝驱动；测试可用内存 NEW
- 缺料 → BLOCKED + 释放执行者 + 依赖/需求；材料必须来自结算端口真实库存，禁止凭空补

### 3. BlockOperation 执行器（单格阶段机）
固定阶段：CHECK → ENSURE_ITEM → RESOLVE_STAND → PREPARE_ACCESS（必要时）→ MOVE → ACT → VERIFY → SETTLE
- CHECK：目标已是期望状态 → SUCCESS 不扣料
- ENSURE_ITEM：缺料 BLOCKED，不造假
- RESOLVE_STAND：不得占用其他活跃 BUILD_BLOCK 目标格（用 BuildTargetRegistry + SpatialReservationManager）
- PREPARE_ACCESS：复用 AccessPlanner/TemporaryAccess；顺序：**已有可用通道 → 脚手架 → 梯子 → 泥土/圆石**；**拒绝 OAK_PLANKS**
- MOVE：本步只记录“导航请求意图/站位”，不接真实 NavigationAdapter 世界；可调用纯逻辑适配或桩
- ACT/VERIFY/SETTLE：经内存世界端口放置/拆除；VERIFY 通过才推进 workPackageCursor；失败格可跳过但不回退已完成格、不虚报完工
- 最后一格无法完成 → BLOCKED/FAILED 并给原因

### 4. 临时通道与回收（复用 nav）
- 通道属于工地；引用计数；自上而下拆除；DRAINING 禁新进入
- 不拆蓝图/玩家方块（用标记区分）；显示文案不用“施工楼梯”
- WorkRamp 只读兼容：新系统不得规划/延长木板梯

### 5. 空间预留
- 站位、通道入口/出口、施工目标格统一短期锁；失败释放后重试；禁止持锁等待

### 6. 测试
- `src/logic/java/com/civitas/ai/build/ConstructionPrototypeTests.java`
- build.gradle 增加 `constructionProto`（或 `buildProto`）JavaExec；check 可 dependsOn
- 矩阵至少：
  1. 默认 LEGACY 拒 NEW 驱动；无双重执行
  2. WorkPackage 切分与认领；同一 targetKey 互斥
  3. 单格 CHECK 已完成 → SUCCESS 不扣料
  4. 缺料 ENSURE_ITEM → BLOCKED + 释放执行者
  5. 站位不得占用活跃建造目标格
  6. PREPARE_ACCESS 材料顺序；OAK_PLANKS 被拒
  7. 通道引用/自上而下拆除；最后引用才 CLEAR
  8. 游标：失败格跳过不回退已完成；不虚报完工
  9. 最后一格失败 → BLOCKED/FAILED 有原因
  10. 库存变化经 settle 账本可追踪；无凭空补料
- 不要破坏既有四套测试

## 构建命令
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore
.\gradlew.bat --offline navClimb
.\gradlew.bat --offline settlement
.\gradlew.bat --offline supplyChain
.\gradlew.bat --offline constructionProto
.\gradlew.bat --offline regression
```

## 报告
- docs\Civitas-AI重构-第6步报告.md
- DSH_REPORT_STEP6.md
明确：游戏内真实施工/攀爬/容器未验证；**不得宣称可接入真实施工或切换 NEW**；未开始第 7 步。

## 完成判定
- 纯逻辑施工层就位；默认 LEGACY；禁木板楼梯；无凭空材料
- constructionProto 全绿；既有四套 + regression 仍绿
- 未改受保护源码；未开客户端；未进第 7 步；未 commit；未动 AGENTS.md
