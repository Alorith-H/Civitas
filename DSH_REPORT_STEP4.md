# DSH_REPORT_STEP4

- 步骤：Civitas AI 重构第 4 步（库存结算、存档恢复、故障注入，纯逻辑）。
- 结论：纯逻辑门禁通过；未启动客户端，未接真实世界/容器/存档 NBT、施工、CitizenGoal 或供应链，未进入第 5 步。
- 新增：`com.civitas.ai.settle`（`src/main/java/com/civitas/ai/settle/`）与 `SettlementPrototypeTests`（`src/logic/java/com/civitas/ai/settle/`）。
- 核心：VALIDATE → PREPARE → COMMIT → VERIFY → SETTLE；部分失败 RECOVER 并补偿；崩溃 INDETERMINATE 隔离；operationId 重放幂等（含跨读档墓碑）；Container/Backpack/Custody/DropTracker；预留、玩家取走失效重算、挂起、卸载 400 tick 宽限、死亡可追踪掉落；配方试算/燃料/余物/背包满 DEPOSIT；SchemaVersion 快照、未知版本拒绝、未加载容器延迟、环形账本、未结算意图往返。
- 构建集成：`build.gradle` 仅新增 `settlement` JavaExec，`check` 依赖它。
- 测试结果（全部退出码 0）：
  - `logicCore`：10/10 组，433 断言。
  - `navClimb`：10/10 组，207 断言。
  - `settlement`：14/14 组，240 断言。
  - `regression`：通过。
  - `check`：通过（含 settlement、jar、verifyReleaseJar）。
- 保护文件：DevBridge/CitizenGoal/MaterialGatherer/TownManager/WorkRamp/RampSmoke/make-civitas-warm.py 的 SHA-256 与本步开始时一致；`git status` 中的 `M` 是既有未提交改动，本步未改。
- 未做/未验证：真实容器/背包/NBT/区块/实体卸载/配方/掉落/命名物品/主线程并发/性能与 GUI 冷却原因；真实存档 NBT 未验证，不得宣称可接管真实物品。
- 边界：未开客户端、未开第二客户端、未 push、未 commit、未 reset/checkout/stash、未读写 API key、未进入第 5 步。
- 详细报告：`docs/Civitas-AI重构-第4步报告.md`。
