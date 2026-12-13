# Civitas AI 重构第 3 步报告

- 步骤：第 3 步，独立验证导航与攀爬原型。
- 日期：2026-12-13。
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`。
- 结论：纯逻辑导航/攀爬原型已就位，`navClimb` 10/10 组、207 条断言通过；`logicCore` 仍为 10/10 组、433 条断言通过；`regression` 与完整 `check` 离线通过。未接世界、未接管 `CitizenGoal`、未进入第 4 步。游戏内攀爬/碰撞项未验证，因此只能写“逻辑门禁通过 / 游戏验证未做”，不得宣称施工可接入。

## 1. 实现范围

新增纯 JDK 包 `com.civitas.ai.nav`，源码位于 `src/main/java/com/civitas/ai/nav/`。已用 grep 检查，没有 `net.minecraft.*` / `net.neoforged.*` import；仅依赖 JDK 与 `com.civitas.ai.core` 的 `ClaimToken`、`TargetKey`、`ControlMode`。

| 文件 | 作用 |
|---|---|
| `NavigationAdapter` | 唯一移动请求入口；路径、停止、直驱、跳跃、攀爬委托；令牌/序号/超时校验；目标切换前先 stop。 |
| `ControlArbiter` | 同一实体 MOVE/LOOK/JUMP 的统一所有者；无令牌拒绝；不提供碰撞箱开关 API。 |
| `ArrivalEvaluator` | 站位误差 + 可交互 + 可选视线的到达判定。 |
| `StandSelector` | 冻结 9.5 的当前站位→候选站位→PREPARE_ACCESS→无站位顺序。 |
| `BuildTargetRegistry` | 活跃 `BUILD_BLOCK.targetPos` 只读登记，禁止站位占用。 |
| `SpatialReservationManager` | 短期空间锁；全有或全无申请；失败不遗留部分锁，可释放后重试。 |
| `StallDetector` | 20 tick 窗口；位移/净接近/路径状态；换站位→侧移/退让→软阻挡清理→站位失败。 |
| `ClimbController` | 入口→对齐→上行/下行→出口→交互站位；双向；碰撞/占用、控制权、AVAILABLE、方向、失效安全退出；有限恢复预算。 |
| `TemporaryAccess` | 工地共享临时通道；生命周期、引用计数、自上而下拆除、INVALID 通知、显示文案。 |
| `AccessRegistry` / `AccessPlanner` | 已有可用通道优先；脚手架→梯子→泥土/圆石兜底；只读库存；拒绝 OAK_PLANKS 新建。 |
| `FailureCooldown` | `targetKey + reason + worldVersion` 冷却；递增上限；世界版本变化提前解除。 |
| `GridPos` / `NavVec` / `StandPoint` | 纯逻辑坐标、连续位置和交互站位。 |

### 1.1 `NavigationAdapter` 关键语义

- 请求字段完整覆盖：`taskId`/`claimEpoch`/`taskRevision`/租约来自 `ClaimToken`；`targetStand`、速度档、到达条件与误差、`accessRef`、请求序号、超时、发起 tick、请求类型。
- 原型只接受 `ControlMode.NEW` 的当前令牌；`Authority` 默认不接入任何实际任务，生产代码没有创建真实认领或切换 NEW。
- 旧 epoch/revision、旧租约、非当前 authority、旧请求序号均拒绝；旧请求不会覆盖新请求，也不会停止新路径。
- 更换目标或重新寻路前先停止旧路径并释放控制权；同一目标且仍在前进时返回 `EXISTING_PATH`，不重复计算路径。
- 取消必须带令牌；重复取消返回 `NOOP`，不重复增加停止计数。过期取消不会取消更新请求。
- 控制权按实体全局串行：不同令牌不能同时持有 MOVE/LOOK/JUMP 的任意组合；跳跃在已有移动时明确拒绝，需先 stop。
- 没有“动态开关碰撞箱 / 修改物理状态”方法；测试用反射扫描 `NavigationAdapter` 与 `ControlArbiter` 的方法名确认不存在此类 API。攀爬只读取 `ClimbController.Probe` 的碰撞/占用事实。

### 1.2 到达、站位与空间预留

- 只靠近不算到达；必须在选中站位误差内、探测可交互，任务要求时还要视线通过。
- 站位选择严格按当前站位 → 周围候选 → `NEED_ACCESS` → 无站位；任何活跃 `BUILD_BLOCK` 目标格都不能作为站位（比“其他活跃目标格”更保守）。
- `SpatialReservationManager` 对一组键做全有或全无的短期申请；冲突时不留下部分锁；测试覆盖失败后释放、随后重试成功，不持锁等待。

### 1.3 停滞与恢复

- 默认 20 tick 窗口，单 tick 未移动或短样本不判定停滞；同时观察位移、净接近距离和路径状态。
- 恢复顺序固定：`RESELECT_STAND` → `SIDESTEP_OR_YIELD` → `CLEAR_SOFT_OBSTACLE` → `STAND_FAILED`。
- 恢复次数上限默认 3；超限进入站位失败，不无限重试。
- 没有长期 `STUCK` 状态、字段或 `isStuck` API；测试同时扫描恢复动作与路径状态枚举。

### 1.4 攀爬

- 显式阶段：`ENTRY → ALIGN → ASCEND/DESCEND → EXIT → INTERACT_STAND → COMPLETE`。
- 每一步验证 MOVE 控制权、通道是否仍 `AVAILABLE`、方向是否与入口/出口高度一致、站立/对齐/通道格碰撞或他人占用。
- 通道失效、控制权丢失、入口/出口碰撞时进入 `SAFE_EXIT`，回到最近安全入口站位并记录原因；安全退出预算按任务+通道计，耗尽后拒绝新攀爬。
- `ClimbController` 只读取 `TemporaryAccess`，不增加引用、不改变状态、不拆除方块；测试验证安全退出后通道引用计数和拆除状态未变化。

### 1.5 临时通道

- 生命周期：`PLANNED → BUILDING → AVAILABLE → DRAINING → DISMANTLING → REMOVED`；`BUILDING/AVAILABLE/DRAINING/DISMANTLING` 可损坏为 `INVALID`，`INVALID` 在引用归零后可进入拆除。
- 新建材料顺序：已有可用通道 → 脚手架 → 梯子 → 泥土 → 圆石。`OAK_PLANKS` 在 `TemporaryAccess.plan` 和 `AccessPlanner` 两处都被拒绝；没有规划、延长或修复木板施工楼梯的 API。
- 通道按任务集合共享引用；重复引用不重复计数；`DRAINING` 禁止新进入；引用非零时 `CLEAR_ACCESS` 抛错；归零后才允许 `DISMANTLING`。
- 拆除只遍历登记过的临时格，按 y 从高到低执行；拆除前检查所有剩余通道格无人站立/通行；已拆除格不会在 INVALID 后重新出现。
- 显示文案为“脚手架/梯子/兜底垫块”和“沿脚手架上行/沿梯子下行”等，不含“施工楼梯”。

### 1.6 失败冷却

- 索引键为 `targetKey + reason + worldVersion`；同一键失败次数增加时长，时长有上限。
- `worldVersion` 变化可显式提前解除目标旧版本冷却；支持显式 `clear` 与过期清理。
- 任务板接入未在本步进行；本步只提供纯逻辑判定。

## 2. 构建集成

`build.gradle` 只新增了 `navClimb` JavaExec 任务，并让 `check` 依赖它：

- classpath 使用 `logic` sourceSet，即 `sourceSets.logic.runtimeClasspath`；
- 不含 Minecraft/NeoForge jar；
- `enableAssertions = true`；
- 入口 `com.civitas.ai.nav.NavClimbPrototypeTests`。

既有 `logicCore` 任务、10 组断言和 `check` 原有依赖未改动。

## 3. 测试结果

统一先设置：

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
```

| 命令 | 退出码 | 结果 |
|---|---:|---|
| `.\gradlew.bat --offline logicCore` | 0 | 10/10 组，433 条断言通过。 |
| `.\gradlew.bat --offline navClimb` | 0 | 10/10 组，207 条断言通过。 |
| `.\gradlew.bat --offline regression` | 0 | `Civitas regression passed: travel, crafting, smelting, skins, construction, storage, ramps, cadence`。 |
| `.\gradlew.bat --offline check` | 0 | 包含 `logicCore`、`navClimb`、`regression`、`jar`、`verifyReleaseJar`，全部通过。 |

`navClimb` 测试组与检查数：

| 组 | 覆盖 | 断言数 |
|---|---|---:|
| 1 | 无令牌/旧令牌/旧序号拒绝；新请求取消旧请求；stop 幂等；同目标复用路径 | 23 |
| 2 | 控制权仲裁；MOVE/JUMP 冲突；直驱/跳跃；无碰撞箱开关 API | 46 |
| 3 | 只靠近不算到达；站位+可交互；活跃建造目标格拒绝；空间锁失败释放/重试 | 13 |
| 4 | 20 tick 窗口；恢复顺序；恢复上限；无长期 STUCK | 19 |
| 5 | 上行、下行阶段序列；控制权获取/释放；只借用通道 | 11 |
| 6 | 通道失效安全退出；碰撞安全退出；有限恢复预算 | 17 |
| 7 | 已有通道优先；scaffold > ladder > dirt/cobble；OAK_PLANKS 拒绝；显示文案 | 18 |
| 8 | 生命周期；引用计数；归零 CLEAR；自上而下拆除；占用阻止 | 25 |
| 9 | 多任务共享引用；失效通知；最后引用释放后才拆除 | 17 |
| 10 | 冷却键、递增上限、worldVersion 提前解除、显式清除 | 18 |

## 4. 未在游戏中验证的攀爬项

以下项目必须进游戏才能验证，本步**没有启动客户端**，因此全部标记为“未验证”，不能算通过：

| 项目 | 状态 |
|---|---|
| 原版 `PathNavigation` 对梯子/脚手架节点的真实路径生成与直驱参数 | 未在游戏中验证 |
| 真实脚手架、梯子、泥土/圆石垫块的碰撞箱、可站立面、中心对齐和跳跃时序 | 未在游戏中验证 |
| 真实实体物理、多人同时攀爬、1 格宽通道对顶、让行/侧移 | 未在游戏中验证 |
| 玩家中途拆掉底部通道后的实体下落、安全退出和实际掉落物 | 未在游戏中验证 |
| 真实 `BlockState`、方块归属版本、玩家修改事件、区块卸载/重载 | 未在游戏中验证 |
| 真实射线视线、交互距离、可见面和“只靠近够不到”行为 | 未在游戏中验证 |
| 真实服务端 tick、寻路超时、跳跃请求和客户端表现 | 未在游戏中验证 |
| 从真实库存/工地箱取用脚手架/梯子/兜底材料（本步不接库存） | 未验证 |
| 施工方认领、工作包、单格操作、临时通道与蓝图占位互动 | 未验证 |

纯逻辑测试只能证明状态机、约束和纯数据行为，不能替代上述游戏内物理/路径/区块验证。

## 5. 是否可进入第 4 步

- 逻辑门禁：通过。`navClimb` 10/10、`logicCore` 10/10、`regression` 与 `check` 均为退出码 0。
- 游戏验证：未做。按 V2 的完整第 3 步验收，不能把本报告当作“第 3 步全部通过”。
- 施工接入：**禁止**。本步未接 `CitizenGoal`、未接施工、未认领真实任务、未改存档、未切换 NEW；逻辑门禁通过也不得宣称施工可接入。
- 第 4 步：本步严格未启动。若协调者要开展第 4 步，仍必须保持不接施工，并明确“第 3 步游戏验证债务未清”；不能以本报告宣称第 3 步已完成来放行施工接入。

## 6. 边界与未提交改动核对

- 未启动游戏客户端，未开第二个客户端，未使用 Grok Build，未 push。
- 未执行 `git commit`；提交留给协调者。
- 未执行 `git reset` / `git checkout` / `git stash drop`。
- 未覆盖 `DSH_TASK_NEXT.md`、`DSH_CONTINUE.md`、`DSH_TASK.md`、`DSH_TASK_FREEZE.md`、`DSH_TASK_STEP2.md`、`DSH_TASK_STEP3.md` 或既有 `DSH_REPORT*.md`。
- 未删除 `WorkRamp`；未改 `CitizenGoal` / `WorkRamp` 的旧运行逻辑；本步新增包没有被旧路径调用。
- 未读写任何 API key。
- 未凭空生成脚手架、梯子、泥土或圆石；`AccessPlanner` 只读库存计数，不修改库存。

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

本步新增/修改仅限于：`src/main/java/com/civitas/ai/nav/`、`src/logic/java/com/civitas/ai/nav/`、`build.gradle`（仅任务追加）、本报告和短报告。
