# Civitas AI 重构第 8 步：多 NPC 长期压力测试（纯逻辑集成压测与基线）

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml）。不要读取或写出任何 API key。

## 硬限制（必须遵守）
- 不用 Grok Build。不 push。不启动游戏客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_TASK_STEP2..7.md、DSH_REPORT*.md（可新建 DSH_REPORT_STEP8.md）。
- 禁止 git reset/checkout/stash。必须原样保留：
  DevBridge.java、CitizenGoal.java、MaterialGatherer.java、TownManager.java、WorkRamp.java、RampSmoke.java、make-civitas-warm.py
- **不要改、不要删、不要提交** AGENTS.md、designs/、任何 *_station.json 以及工作区里其他非本步文件。
- **严禁删除旧路径**（含 WorkRamp、CitizenGoal 旧逻辑、ConstructionManager、SupplyBoard 等）。
- **严禁切换默认 NEW**；默认保持 LEGACY。
- **严禁接管 CitizenGoal 或真实世界**。
- 不要 git commit（协调者提交）。
- PowerShell 用分号。不得凭空生成材料/食物。

原因：第 3～7 步游戏内验证（真实攀爬、真实容器/存档 NBT、真实施工、真实服务端 TPS）未执行，尚未满足 V2“确认新系统接管后删除旧路径”的门禁。

## 权威依据
- docs\Civitas-重构后AI状态机逻辑-V2.md 第 19 节第 8 步、第 20 / 20.1 节（10/50/100 NPC 分级、性能指标）
- docs\Civitas-AI重构-协议冻结.md 相关不变量
- 复用 com.civitas.ai.core / nav / settle / supply / build / need

## 要实现（纯 JDK，禁止 net.minecraft.* / net.neoforged.*）
- 测试：`src/logic/java/com/civitas/ai/stress/`（主入口如 `StressTests.java`）
- 少量辅助类可放 `src/main/java/com/civitas/ai/stress/`
- 长周期 tick 推进的内存仿真，覆盖：搬运、取料、合成、施工工作包、临时通道共享与拆除、需求打断与挂起超时、玩家介入、卸载/重载/故障注入
- 分级规模：**10 / 50 / 100 名 NPC**（可设置固定 tick 数，例如每档数千 tick；总运行时间控制在 10–30 秒内）
- 每档如实采集并打印：
  - 单 tick 耗时：平均 / p95 / 最大（微秒或毫秒）——**标注为纯逻辑仿真耗时，不是真实 Minecraft MSPT/TPS**
  - 寻路（NavigationAdapter）请求次数
  - 任务等待时间（平均 / 最大 tick）
  - 堆内存占用（Runtime used，前后/峰值）
  - 持久化快照大小（PersistStore 字节数）与增长趋势（多次采样）
- 不变量断言（每档都要）：
  - 无双重执行（同一市民/同一 targetKey 不被两个所有者执行）
  - 无租约/锁泄漏（结束时空间锁、目标锁、租约与活跃任务一致）
  - 无凭空造物（账本借贷平衡：期末库存 = 期初 + 合法来源 − 消耗）
  - 账本环形缓冲与快照有界（不随 tick 线性无限增长）
  - 默认 LEGACY 仍拒绝 NEW 驱动
- 测试使用固定随机种子，结果可复现

## build.gradle
新增 `stressTest` JavaExec（logic classpath，enableAssertions=true）。
可挂到 `check`，但要保证总时长合理（10–30 秒）；若担心拖慢可单独跑并在报告说明。
**不要破坏** logicCore、navClimb、settlement、supplyChain、constructionProto、needActivity、regression。

## 构建命令（必须实际跑）
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore navClimb settlement supplyChain constructionProto needActivity stressTest regression
```

## 报告
### docs\Civitas-AI重构-第8步报告.md（中文）
- 10/50/100 NPC 实测基线数据表（注明是纯逻辑仿真，机器环境）
- 不变量验证结果
- **明确列出仍未删除旧路径的原因**
- **汇总第 3～8 步所有“必须进游戏才能验证的项”为一张游戏内验收清单**（编号、验收步骤、预期、通过标准、关联步骤），供用户回到电脑按单验收
### DSH_REPORT_STEP8.md 短报告

## 完成判定
- stressTest 全绿，三档数据打印
- 既有 6 组逻辑测试与 regression 仍绿
- 未删旧路径、默认 LEGACY、未接管真实世界
- 未改受保护源码与他人文件；未开客户端；未 commit
