# Civitas AI 重构第 1 步：协议冻结报告

- 日期：2026-12-13（UTC+8）
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`
- 分支：`cursor/civitas-continue-8a3a`
- 基线提交：`a6b049be9c72eea9113692557b73cfc250cac70a`
- 状态：**第 1 步文档工作完成；第 2 步未开始。**

## 1. 写入了哪些文件

| 文件 | 状态 | 说明 |
|---|---|---|
| `docs/Civitas-AI重构-协议冻结.md` | 新建 | 中文冻结文档，1,040 行；包含任务生命周期、市民三轴、ConstructionJob→WorkPackage→BlockOperation、tick 顺序、依赖/需求、认领租约、NavigationAdapter/ClimbController、登高顺序、临时通道、WorldTransactionService、失败/存档、新旧控制权、代码映射、现状差异、第 1/2 步门禁 |
| `DSH_REPORT_FREEZE.md` | 新建 | 本短报告 |

未改写 `docs/Civitas-重构后AI状态机逻辑-V2.md` 正文；V2 仍是权威方案。

## 2. 现状统计

本次重新打开文件统计（工作树当前内容，包含已有未提交改动），共 12 个文件、12,432 行：

| 文件 | 真实行数 |
|---|---:|
| `CitizenGoal.java` | 5,828 |
| `TownManager.java` | 3,097 |
| `ConstructionManager.java`（city 包） | 769 |
| `SiteBoard.java`（city 包） | 83 |
| `SupplyBoard.java` | 256 |
| `WorkRamp.java` | 407 |
| `MaterialGatherer.java` | 946 |
| `BuildTask.java`（city 包） | 53 |
| `TownStorage.java` | 522 |
| `TownSavedData.java` | 123 |
| `CitizenBlocks.java` | 311 |
| `TravelProgress.java` | 37 |

## 3. 未改代码、未提交

- **未修改任何 `.java`、资源、构建脚本、测试代码。**
- **未覆盖** `DSH_TASK_NEXT.md`、`DSH_CONTINUE.md`、`DSH_TASK.md`，也未覆盖 `DSH_REPORT.md`。
- 未删除 `TEST`、`CivitasTest`、`CivitasWarm`、`HallFix`；未写入 `Desktop\Minecraft` 或 PCL。
- 未执行 `git reset`、`git checkout`、`stash drop`，未 push。
- 未执行 `git commit`；提交由协调者处理。
- 未启动游戏客户端，未进入第 2 步实现，未使用 Grok Build。

现有未提交源码改动仍保留：

- `src/dev/java/com/civitas/town/DevBridge.java`
- `src/main/java/com/civitas/entity/CitizenGoal.java`
- `src/main/java/com/civitas/entity/MaterialGatherer.java`
- `src/main/java/com/civitas/town/TownManager.java`
- `src/main/java/com/civitas/town/WorkRamp.java`
- `src/smoke/java/com/civitas/entity/RampSmoke.java`
- `make-civitas-warm.py`（未跟踪）

## 4. 冻结文档的关键结论

- 当前代码仍是单一 `CitizenGoal.State`（27 个值）与多套局部锁并存的结构，未满足 V2。
- V2 的目标协议已冻结为：任务状态机 + 市民三轴 + 工作包/单格操作 + 唯一导航入口 + 共享临时通道 + 世界事务与账本 + 新旧控制权互斥。
- 现状差异集中在：无 `claimEpoch/taskRevision`、无全局一人一租约、无依赖图/需求聚合、无 `NavigationAdapter/ClimbController`、临时通道按市民私有、无事务账本、存在凭空补食物/材料路径、玩家工作无目标锁、无功能开关。
- 以上差异只在第 16 节登记，未据此修改 V2 或代码。
- 第 2 步只允许先做纯逻辑任务核心及单元测试；默认控制权仍是 LEGACY，不接真实世界。

## 5. 结论

第 1 步文档交付完成。下一步由协调者审阅并提交文档；在第 2 步获得明确授权前，不开始实现，不切换任何城镇到 NEW。
