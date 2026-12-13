# Civitas AI 重构第 7 步：需求活动栈与玩家参与（纯逻辑）

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml）。不要读取或写出任何 API key。

## 硬限制
- 不用 Grok Build。不 push。不启动游戏客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_TASK_STEP2/3/4/5/6.md、DSH_REPORT*.md（可新建 DSH_REPORT_STEP7.md）。
- 禁止 git reset/checkout/stash。必须原样保留：
  DevBridge.java、CitizenGoal.java、MaterialGatherer.java、TownManager.java、WorkRamp.java、RampSmoke.java、make-civitas-warm.py
- **不要改、不要删、不要提交** AGENTS.md 和任何 *_station.json / 门牌相关他人文件。
- 不要删除 WorkRamp；不要改旧路径运行行为；不要接管真实世界/CitizenGoal；不要切换 NEW；不要改 GUI。
- **不要开始第 8 步**。
- 不要 git commit（协调者提交）。
- PowerShell 用分号。不得凭空生成食物/材料。

## 权威依据
1. docs\Civitas-重构后AI状态机逻辑-V2.md 第 9 节需求/日程/打断、第 17 节玩家参与、第 19 节第 7 步
2. docs\Civitas-AI重构-协议冻结.md 第 4.3 ActivityStack、第 3 节 SUSPENDED、玩家接手相关条款
3. 复用 ai.core（ActivityMode/ActionState/LifecycleState、TaskStateMachine、ClaimTable）、ai.settle（预留释放/账本）、ai.supply（ControlRouter 默认 LEGACY）、ai.nav/ai.build 的空间锁概念（可用端口/接口，不接世界）
4. **不要破坏** logicCore、navClimb、settlement、supplyChain、constructionProto

## 要实现（纯 JDK，禁止 net.minecraft.* / net.neoforged.*）
建议包：`com.civitas.ai.need`，`src/main/java/com/civitas/ai/need/`。

### 1. ActivityStack
- 保存有限恢复上下文，例如 WORK → EAT → SHELTER
- 初始深度上限 3（可配置）；禁止重复压入同一需求类型
- 只允许更高优先级打断
- 栈只保存恢复上下文，不产生第二个生产租约
- 打断必须在安全边界：停止旧导航意图、释放箱内预留、释放不再使用的空间锁、保留已领取背包材料
- 挂起租约有上限（可用 FakeClock）；超时安全交接并释放执行者
- 恢复前重新验证：需求仍成立、任务版本、目标、库存、站位；失败则不盲目恢复

### 2. NeedPriority / NeedEvaluator
优先级：立即危险 > 紧急生理 > 睡眠与天气 > 工作 > 社交 > 闲逛
- 工具缺失属于任务依赖，不是生理需求
- 普通需求可用迟滞阈值（纯逻辑 stub）
- 食物只能来自真实库存端口或生产记录；EAT 缺粮 → 阻塞/等待供料，不得凭空生成面包

### 3. InterruptCoordinator（与 TaskStateMachine 协作）
- RUNNING/WAITING → SUSPENDED（更高优先级）
- 超时 → 安全交接 → 释放租约/进入 BLOCKED 或 OPEN 按协议
- 辅助任务 EAT/SLEEP/SHELTER 不占第二个生产租约

### 4. PlayerParticipation（协议层，不改 GUI）
- 玩家可接手城镇工作：对同一 targetKey/任务版本撤销 NPC 认领，玩家持有目标锁
- 玩家放下的“贡献”记入进度一次（内存施工/任务板上标记 contributed），不得与 NPC 双写
- 玩家放入材料记入真实库存端口；不算凭空生成
- 默认 LEGACY：NEW 参与管道在测试中显式开启；生产默认拒绝双重执行

### 5. 测试
- `src/logic/java/com/civitas/ai/need/NeedActivityPrototypeTests.java`
- build.gradle 增加 `needActivity` JavaExec；check 可 dependsOn
- 矩阵至少：
  1. 默认 LEGACY 拒 NEW 驱动
  2. 更高优先级可打断 WORK→EAT；同级/更低不可
  3. 禁止重复压栈同一需求；深度上限 3
  4. 打断释放箱内预留与空间锁，保留背包材料
  5. 挂起租约超时 → 安全交接释放执行者
  6. 恢复前验证失败则不盲目恢复
  7. EAT 缺粮不造假；有真实库存才能吃
  8. 辅助需求不产生第二生产租约
  9. 玩家接手撤销 NPC 认领，targetKey 互斥，贡献记一次
  10. 玩家供料进入真实库存后任务可解除缺料阻塞
- 不要破坏既有五套测试

## 构建命令
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore navClimb settlement supplyChain constructionProto needActivity regression
```

## 报告
- docs\Civitas-AI重构-第7步报告.md
- DSH_REPORT_STEP7.md
明确未验证项；不得宣称可接管真实市民需求/GUI；未开始第 8 步。

## 完成判定
- 活动栈+玩家参与纯逻辑就位；默认 LEGACY；无凭空食物
- needActivity 全绿；既有五套 + regression 仍绿
- 未改受保护源码与他人文件；未开客户端；未进第 8 步；未 commit
