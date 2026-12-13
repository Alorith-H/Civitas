# DSH_REPORT_STEP8

## 结果

- 第 8 步完成纯逻辑多 NPC 长期压测与基线；`stressTest` 4/4 组通过。
- 三档：10 NPC / 40,000 tick；50 NPC / 30,000 tick；100 NPC / 24,000 tick；固定种子。
- 单 tick（纯逻辑，**不是真实 MSPT/TPS**）：
  - 10 NPC：avg 59.146 µs，p95 178.800 µs，max 36,089.600 µs。
  - 50 NPC：avg 37.875 µs，p95 80.100 µs，max 19,867.800 µs。
  - 100 NPC：avg 71.436 µs，p95 119.900 µs，max 26,153.100 µs。
- 寻路请求：39,954 / 60,012 / 120,012。
- 任务等待：avg 3.02 / 18.00 / 12.99 tick；max 9 / 43 / 75 tick。
- 堆 before/peak/after：2.6/99.1/29.0；2.4/162.6/43.0；2.4/237.7/87.0 MiB。
- PersistStore 快照：132,696→143,688 B；149,832→163,016 B；171,000→182,804 B；增长 1.08×/1.09×/1.07×，有界。
- 主账本环 256/256；施工账本环最多约 46/4096。

## 不变量

- 无双重执行：活动 task/target/citizen 互斥映射结束全空。
- 无租约/锁泄漏：主/施工 claim、owner、active lease、空间/目标/盒预留、通道引用全空。
- 无凭空造物：主/施工逐库存账本对账；CREDIT 仅合法来源；施工全 DEBIT；食物期初减实际消耗。
- 账本与快照有界；默认 LEGACY 在每档切换 NEW 前拒绝 supply/construction 认领。
- 故障注入：RECOVER 补偿库存不变；crash 隔离、不重放。
- 固定种子复现：10 NPC 双跑与 100 NPC 全量复跑签名一致。

## 构建

```powershell
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore navClimb settlement supplyChain constructionProto needActivity stressTest regression
```

`BUILD SUCCESSFUL`，约 25.2 秒；`stressTest` 单任务约 10.5 秒。
既有：logicCore 433、navClimb 207、settlement 240、supplyChain 137、constructionProto 156、needActivity 135 断言全绿；regression PASS。

## 边界

- 没有启动游戏客户端；没有接真实世界/导航/容器/NBT/施工/需求/服务端 tick。
- 默认 LEGACY；没有真实 NEW 切换；没有接管 `CitizenGoal`/`TownManager`。
- 旧路径（WorkRamp、CitizenGoal 旧逻辑、ConstructionManager、SupplyBoard 等）全部保留；未删除。
- 未修改受保护文件、AGENTS.md、designs/、*_station.json；未 push；未 commit；未 reset/checkout/stash。
- 第 3～8 步真实游戏内验收清单见 `docs/Civitas-AI重构-第8步报告.md` 第 7 节（G01–G30，全部待验收）。

## 判定

- 第 8 步纯逻辑压测门禁：**通过**。
- 真实接管/删除旧路径门禁：**未通过**，因为第 3～7 步游戏内验证仍未执行。
