# Civitas AI 重构第 5 步：供应链迁移层（纯逻辑/协议，默认 LEGACY）

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml）。不要读取或写出任何 API key。

## 硬限制
- 不用 Grok Build。不 push。不启动游戏客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_TASK_STEP2.md、DSH_TASK_STEP3.md、DSH_TASK_STEP4.md、DSH_REPORT*.md（可新建 DSH_REPORT_STEP5.md）。
- 禁止 git reset/checkout/stash。必须原样保留：
  DevBridge.java、CitizenGoal.java、MaterialGatherer.java、TownManager.java、WorkRamp.java、RampSmoke.java、make-civitas-warm.py
- 不要删除 WorkRamp；不要改旧路径运行行为；不要接管真实容器/CitizenGoal/施工；**不要切换任何城镇到 NEW**。
- **不要开始第 6 步施工迁移**。
- 不要 git commit（协调者提交）。
- PowerShell 用分号，不用 &&。
- **不得凭空生成缺失材料或食物**。缺料应 BLOCKED 并释放执行者，材料来源可追踪。

## 权威依据
1. docs\Civitas-重构后AI状态机逻辑-V2.md 第 7 节任务类型、第 19 节第 5 步、第 14/18 约束
2. docs\Civitas-AI重构-协议冻结.md 中搬运/取料/存放/采集/合成、依赖与需求、租约、WorldTransaction、功能开关（第 7、8、12、14 节）
3. 复用 com.civitas.ai.core、ai.nav、ai.settle；**不要破坏** logicCore、navClimb、settlement

## 要实现（纯 JDK，禁止 net.minecraft.* / net.neoforged.*）
建议包：`com.civitas.ai.supply`，放在 `src/main/java/com/civitas/ai/supply/`。

### 1. 功能开关 ControlRouter / OwnerRegistry
- 粒度：城镇级 + 市民级 + 目标键级（可选）
- 模式：LEGACY（默认）、SHADOW（只计算不改权威库存/不认领生产）、NEW
- **同一市民/同一目标不得双重执行**：若 LEGACY 持有控制权，NEW 路径拒绝；反之亦然
- 本步默认全部 LEGACY；测试可对内存实体切到 NEW 仅用于纯逻辑管道，不接真实世界

### 2. 供应链任务类型与处理器（协议迁移层）
至少覆盖 V2 任务类型的纯逻辑执行管线（通过 TaskStateMachine + ClaimTable + WorldTransactionService 端口，不碰 Minecraft）：

| 类型 | 行为 |
|---|---|
| HAUL_ITEM | 容器 A → 背包/容器 B；预留→转移→释放 |
| FETCH_MATERIAL | 为 parentTask 取料；缺料 BLOCKED+依赖+释放执行者 |
| DEPOSIT_ITEM | 背包 → 指定容器；满则溢出/托管义务，不丢料 |
| GATHER_RESOURCE | 从“世界资源端口”采集进背包；来源可追踪（provenance）；无资源则 BLOCKED |
| CHOP_TREE（可并入 GATHER 变体） | 原木；若有“树叶挡”软阻挡，先记 CLEAR 依赖，不凭空出原木 |
| CRAFT_ITEM | 站点+配方试算；失败不扣料；成功走结算 |
| SMELT_ITEM | 燃料+输入试算；失败不扣料 |

要求：
- 一人一生产租约；缺料/缺工具/缺站点 → BLOCKED，释放执行者，登记依赖
- 需求聚合去重：同一 DemandKey 不重复发相同生产/取料单
- 共享供料：最后消费者取消才撤共享子任务
- 所有库存变化经 settle 的 WorldTransactionService（或等价端口封装），账本可追踪
- SHADOW 模式：可规划/评分，但不得 COMMIT 库存、不得持有生产租约

### 3. SupplyPipeline / ResourceBoard（替代 SupplyBoard 的新协议侧）
- 发布、认领、阻塞、完成的纯逻辑板
- 与旧 SupplyBoard **并存但不接线**：旧路径继续 LEGACY；新板只在 NEW/测试中驱动内存市民
- 不得给 BuildTask 加字段；不得改 CitizenGoal 去跑新板

### 4. 测试（logic sourceSet）
- `src/logic/java/com/civitas/ai/supply/SupplyChainPrototypeTests.java`
- build.gradle 增加 `supplyChain` JavaExec；check 可 dependsOn
- 矩阵至少：
  1. 默认 LEGACY：NEW 管道拒绝驱动（无双重执行）
  2. 测试用 NEW：HAUL 成功，账本可追踪
  3. FETCH 缺料 → BLOCKED + 释放执行者 + 依赖登记
  4. 需求去重：两建筑工同物品只产生一个供给/取料任务
  5. DEPOSIT 背包满不丢料，产生托管/义务
  6. GATHER 有资源成功且 provenance；无资源 BLOCKED 不造假
  7. CRAFT/SMELT 试算失败不扣料；成功扣料+产出
  8. 共享供料最后消费者取消才撤
  9. SHADOW 不改库存、不持租约
  10. 旧令牌/改派/终态释放在供应链任务上仍成立
- **不要破坏** logicCore、navClimb、settlement

## 构建命令
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore
.\gradlew.bat --offline navClimb
.\gradlew.bat --offline settlement
.\gradlew.bat --offline supplyChain
.\gradlew.bat --offline regression
```

## 报告
- docs\Civitas-AI重构-第5步报告.md
- DSH_REPORT_STEP5.md
必须进游戏/接真实容器才能验证的项列为未验证。明确：**不得宣称可接管真实物品；不得进入第 6 步施工。**

## 完成判定
- 供应链纯逻辑层就位；默认 LEGACY；无双重执行
- supplyChain 全绿；既有三套测试与 regression 仍绿
- 未改 6 个受保护源码；未开客户端；未进第 6 步；未 commit
