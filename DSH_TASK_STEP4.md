# Civitas AI 重构第 4 步：库存结算、存档恢复与故障注入（纯逻辑）

工作目录只能是 C:\Users\28351\Desktop\MinecraftMod。
模型必须使用 OpenCode Go 的 deepseek-v4.1-flash（dsh-opencode-go.patch.yml）。不要读取或写出任何 API key。

## 硬限制
- 不用 Grok Build。不 push。不启动游戏客户端。不要开第二个客户端。
- 不要覆盖 DSH_TASK_NEXT.md、DSH_CONTINUE.md、DSH_TASK.md、DSH_TASK_FREEZE.md、DSH_TASK_STEP2.md、DSH_TASK_STEP3.md、DSH_REPORT*.md（新建 DSH_REPORT_STEP4.md 可以）。
- 禁止 git reset/checkout/stash。必须原样保留：
  DevBridge.java、CitizenGoal.java、MaterialGatherer.java、TownManager.java、WorkRamp.java、RampSmoke.java、make-civitas-warm.py
- 不要删除 WorkRamp；不要改旧路径运行行为；不要接管真实容器/CitizenGoal/施工；不要切换 NEW。
- 不要开始第 5 步及以后。
- 不要 git commit（协调者提交）。
- PowerShell 用分号，不用 &&。
- 不得凭空生成材料/食物来让测试“成功”。

## 权威依据
1. docs\Civitas-重构后AI状态机逻辑-V2.md 第 12、14、15、19 节
2. docs\Civitas-AI重构-协议冻结.md 第 12、13 节（WorldTransaction、账本、失败分类、保存/卸载/读档、崩溃语义）
3. 复用 com.civitas.ai.core 的 Ledger、LedgerEntry、ItemInventory、SchemaVersion、VersionedDocument、FakeClock、ClaimToken 等；**不要破坏** logicCore 与 navClimb 既有测试。

## 要实现（纯 JDK，禁止 net.minecraft.* / net.neoforged.*）
建议包：`com.civitas.ai.settle`，放在 `src/main/java/com/civitas/ai/settle/`。

### 1. WorldTransactionService（内存世界/库存端口）
阶段固定：VALIDATE → PREPARE → COMMIT → VERIFY → SETTLE；部分失败进入 RECOVER。
- 每次操作唯一 operationId；预期变化；租约版本；恢复记录。
- 已提交不得重复扣料；同一 operationId 重放返回既有结果（幂等）。
- 任务执行器只提交意图，不直接改“容器”。
- 用纯内存端口模拟：ContainerPort / BackpackPort / DropTracker（掉落可追踪，不能消失）。
- 支持：TRANSFER、RESERVE/RELEASE_RESERVE、DEBIT（消耗）、CREDIT（产出但必须有合法来源记录，如采集意图/配方结果，禁止无来源凭空 CREDIT 作为任务成功条件）。

### 2. 预留、托管、退料
- 箱内 reserved：玩家取走导致预留失效 → 干净转为重算/等待，不卡死。
- 挂起：保留背包材料，释放箱内预留。
- 放弃/死亡/卸载：材料留在背包或登记 DEPOSIT_ITEM 托管义务；离线材料不可视为可用库存，也不得复制。

### 3. 合成/熔炼试算（纯逻辑）
- 先试算；配方不成立不扣料。
- 核对输入、输出、余物、燃料（可简化为测试配方表）。
- 背包满：不丢料腾位；登记需要 DEPOSIT_ITEM。

### 4. 存档快照 PersistStore
- SchemaVersion 读写往返；未知/过新版本拒绝，不静默覆盖。
- 持久化：活跃任务摘要、预留、托管义务、未结算意图/operationId、冷却摘要、世界版本；普通账本用环形缓冲，存档不无限膨胀。
- 读档顺序：先权威记录 → 再校验已加载“区块/容器”端口 → 未加载延迟；不得仅凭旧阶段重放扣料。
- 崩溃不确定：隔离任务与 operationId，报告不确定范围；不自动补发、不重复扣料。

### 5. 卸载宽限
- FakeClock；初始宽限 400 tick；过期撤销租约并登记退料/托管；未加载实体不推进动作。

### 6. 故障注入（必须有测试）
至少覆盖：
1. 部分 COMMIT 失败 → RECOVER，禁止盲目重放
2. 同一 operationId 重放幂等
3. 玩家取走预留 → 预留失效重算/等待
4. 旧租约/STALE_TOKEN 拒绝，无库存变化
5. 未知 SchemaVersion 拒绝
6. 卸载宽限到期释放租约并登记托管
7. 崩溃不确定隔离（INDETERMINATE）不自动补发
8. 合成试算失败不扣料；成功才扣料且账本可追踪
9. 背包满不丢料，产生 DEPOSIT 义务
10. 环形账本容量有限；未结算意图可持久化往返

## 测试入口
- `src/logic/java/com/civitas/ai/settle/SettlementPrototypeTests.java`
- build.gradle 增加 `settlement` JavaExec（logic classpath，enableAssertions=true），check 可 dependsOn
- **不要破坏** logicCore / navClimb

## 构建命令
```
$env:GRADLE_USER_HOME = (Resolve-Path .gradle-home).Path
.\gradlew.bat --offline logicCore
.\gradlew.bat --offline navClimb
.\gradlew.bat --offline settlement
.\gradlew.bat --offline regression
```
记录退出码与通过数。不要联网。

## 报告
- docs\Civitas-AI重构-第4步报告.md（中文）：实现、测试结果、**必须进游戏/真实存档才能验证的未验证项**、是否可进第 5 步
- DSH_REPORT_STEP4.md 短报告

第 5 步前提说明：第 4 步逻辑通过后，第 5 步仍不得接真实世界/施工；供应链迁移需另门禁。游戏内真实容器/存档 NBT 未验证则不得宣称可接管真实物品。

## 完成判定
- 结算/存档/故障注入原型就位且无 Minecraft 依赖
- settlement 测试全绿；logicCore、navClimb、regression 仍绿
- 未改 6 个受保护源码文件
- 未开客户端、未进第 5 步、未 commit
