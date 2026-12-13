# Civitas AI 重构第 3 步：独立验证导航与攀爬原型

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml）。不要读取或写出任何 API key。

## 硬限制
- 不用 Grok Build。不 push。不启动游戏客户端。不要开第二个客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_TASK_STEP2.md、DSH_REPORT*.md。
- 禁止 git reset/checkout/stash drop。必须原样保留：
  DevBridge.java、CitizenGoal.java、MaterialGatherer.java、TownManager.java、WorkRamp.java、RampSmoke.java、make-civitas-warm.py
- 不要删除 WorkRamp；不要改旧路径的运行行为（CitizenGoal/WorkRamp 的现有逻辑不要为“接入新原型”而改）。
- 默认不接管 CitizenGoal；不接入施工；不认领真实任务；不改存档；不切换 NEW。
- 不要开始第 4 步（库存结算/存档恢复）。
- 不要 git commit（协调者提交）。
- PowerShell 用分号，不用 &&。
- 不得凭空生成脚手架/梯子/泥土材料。

## 权威依据
1. docs\Civitas-重构后AI状态机逻辑-V2.md 第 10、11、19、20 节
2. docs\Civitas-AI重构-协议冻结.md 第 9、10、11 节（NavigationAdapter、ClimbController、到达、站位、停滞、登高顺序、临时通道）
3. 可复用第 2 步已有 com.civitas.ai.core（FakeClock、ClaimToken 字段语义、TargetKey、ControlMode 等），但不要破坏 logicCore 既有测试。

## 要实现的原型（独立，不接世界）
建议包：`com.civitas.ai.nav`，放在 `src/main/java/com/civitas/ai/nav/`。
**禁止 import net.minecraft.* / net.neoforged.***。纯 JDK + 可选依赖 ai.core。

至少实现：

### 1. NavigationAdapter（唯一移动入口原型）
- 唯一可发起：寻路请求、停止路径、直驱、跳跃请求、攀爬直驱委托。
- 请求字段：taskId、claimEpoch、taskRevision、targetStand、速度档、到达条件/误差、accessRef、请求序号、超时。
- 校验令牌；旧请求不得覆盖新请求；取消幂等。
- 更换目标前先 stop。
- 控制权仲裁：同一实体同一时刻一个 MOVE/LOOK/JUMP 所有者；拒绝无令牌控制。
- **禁止**提供“动态开关碰撞箱”的 API。

### 2. Arrival / Stand 判定
- 到达 = 站在交互站位（或误差内）+ 能交互 +（若要求）视线通过。只靠近不算到达。
- 站位选择顺序按冻结 9.5；不得占用其他活跃 BUILD_BLOCK 目标格。
- SpatialReservation 原型：短期锁、申请失败释放后重试、禁止持锁等待。

### 3. StallDetector（停滞与恢复）
- 时间窗口采样（如 20 tick）；看位移/净接近/路径状态。
- 恢复顺序：换站位 → 有限侧移/退让请求 → 软阻挡清理请求 → 站位失败。
- 恢复次数有上限；不引入长期 STUCK 状态。

### 4. ClimbController
- 显式阶段：入口 → 对齐 → 上行/下行 → 出口 → 交互站位。
- 支持双向（上/下）。
- 验证：碰撞占用、控制权、通道 AVAILABLE、方向、通道失效时安全退出并有限恢复。
- 只借用通道，不拥有通道。

### 5. TemporaryAccess / AccessCorridor 原型
- 生命周期：PLANNED → BUILDING → AVAILABLE → DRAINING → DISMANTLING → REMOVED；损坏 → INVALID。
- 登高材料选择顺序：**已有可用通道 → 脚手架 → 梯子 → 泥土/圆石兜底**。
- **禁止**规划/延长/修复木板施工楼梯；拒绝 OAK_PLANKS 作为新建临时通道材料。
- 共享引用计数；引用归零才允许 CLEAR；自上而下拆除顺序可在纯逻辑中验证。
- 显示类型文案：脚手架/梯子/兜底，不用“施工楼梯”。

### 6. 失败冷却
- targetKey + reason + worldVersion；可提前解除。

## 测试
新增不依赖 Minecraft 的测试，优先扩展现有 `logic` sourceSet，例如：
- `src/logic/java/com/civitas/ai/nav/NavClimbPrototypeTests.java`
- 在 build.gradle 增加 `navClimb`（或把导航测试并入 logicCore 的扩展任务 `navClimb`），**不要破坏**现有 `logicCore` 10/10。
- enableAssertions=true；纯 JDK classpath。

必须用测试覆盖并能打印通过项：
1. NavigationAdapter 唯一入口：无令牌/旧令牌拒绝；新请求取消旧请求；stop 幂等
2. 控制权仲裁：同时 MOVE/JUMP 冲突拒绝；无碰撞箱开关 API
3. 到达：只靠近不算；站位+可交互才算；占用活跃建造目标格的站位被拒
4. 停滞恢复上限与顺序；无长期 STUCK
5. ClimbController 上行与下行阶段序列
6. 通道失效时攀爬安全退出
7. 登高材料顺序：scaffold > ladder > dirt/cobble；木板楼梯被拒
8. 临时通道生命周期与引用计数/最后引用才拆除；自上而下拆除顺序
9. 多人共享通道引用
10. 失败冷却与 worldVersion 提前解除

**游戏内验证**：本步不要启动客户端。凡必须进游戏才能验证的项（真实原版路径、真实脚手架碰撞、实体物理），在报告中单独列为“未在游戏中验证”，**不要标成通过**。

## 构建命令
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore
.\gradlew.bat --offline navClimb   # 或你注册的任务名
.\gradlew.bat --offline regression
```
记录退出码与通过数。不要联网。

## 报告
写：
- docs\Civitas-AI重构-第3步报告.md（中文）：实现内容、测试结果、**未在游戏中验证的攀爬项**、是否可进入第 4 步（按 V2：第 3 步未通过不得接入施工；若本步纯逻辑通过但游戏项未验，如实写“逻辑门禁通过/游戏验证未做，不得宣称施工可接入”）
- DSH_REPORT_STEP3.md（短报告，不覆盖旧报告）

## 完成判定
- 原型就位且默认不接管 CitizenGoal
- 纯逻辑导航/攀爬测试全绿；logicCore 与 regression 仍绿
- 未改那 6 个未提交源码文件
- 木板楼梯新建路径在原型中被禁止
- 未开客户端、未进第 4 步、未 commit
