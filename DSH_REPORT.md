# Civitas 第一版开发报告（DSH_REPORT）

- 日期：2026-12-05
- 工作目录：`C:\Users\28351\Desktop\MinecraftMod`
- 目标：Minecraft 1.21.1 + NeoForge 21.1.236 + Java 21，实现阶段 0/阶段 1 的 v1 循环
- 结果：**工程构建成功，客户端成功启动并进入存档试玩，核心循环已跑通；存在若干第一版折中与未完全点测项，见下文。**

---

## 1. 交付内容

- 完整可构建 NeoForge 模组工程：
  - `build.gradle`、`settings.gradle`、`gradle.properties`、`libs.list`
  - Gradle Wrapper（`gradlew` / `gradlew.bat` / `gradle/wrapper/*`）
  - 29 个 Java 源文件，约 5,100 行
  - 5 个建筑 JSON、3 个职业 JSON、1 个规划规则 JSON
  - 方块/物品模型、中英文语言文件
- 构建产物：`build/libs/civitas-1.0.0.jar`（146,353 字节）
- SHA-256：`BA7E0141570BBAF17DE286A35D4B49DDB740BE40346A82D05C29CA4B6384E0C2`
- 中文试玩文档：`README.md`
- 中文本报告：`DSH_REPORT.md`
- 按用户续作指示保留 `TEST`、`CivitasTest`、`CivitasWarm` 三个试玩存档，未删除、未上传、未发布。

---

## 2. 如何构建与启动

构建（本机已验证）：

```powershell
cd C:\Users\28351\Desktop\MinecraftMod
.\gradlew.bat clean build
```

结果：

```text
BUILD SUCCESSFUL in 15s
5 actionable tasks: 5 executed
exit=0
```

启动：

```powershell
.\gradlew.bat runClient
```

当前 `FORCE_QUICKPLAY_WORLD.txt` 内容为 `TEST`，启动会直接进入主试玩存档。若要正常从标题界面开始，删除该文件即可。

安装到普通实例：把 `build/libs/civitas-1.0.0.jar` 放入 NeoForge 1.21.1 的 `mods/`。

---

## 3. 已实现系统

### 3.1 工程与注册

- NeoForge 21.1.1.236 模组入口 `@Mod("civitas")`。
- 方块：`civitas:town_core`、`civitas:blueprint_marker`。
- 物品：奠基契约、城镇手册、城镇核心方块物品。
- 自定义实体 `civitas:citizen` + 服务端属性注册 + 客户端渲染。
- 创造模式物品页、语言文件、资源模型。
- 网络：S2C 城镇快照、C2S 城镇动作（CompoundTag codec）。
- 客户端 GUI 无 Menu 容器，直接由快照驱动，动作经服务端校验。
- 修复了第一版曾出现的创造页空 ItemStack 导致崩溃（`The stack count must be 1`）。

### 3.2 数据驱动

- `data/civitas/buildings/*.json`：显示名、分类、尺寸、ASCII 蓝图、调色板、核心、材料、岗位、床位、仓库/农田标记、优先级。
- `data/civitas/jobs/*.json`：名称、对应建筑、行为（FARM/BUILD/HAUL）、工作间隔、产出。
- `data/civitas/planning/rules.json`：领地半径、选址间距、平坦度、规划周期、自动审批延迟、食物集合等。
- 三个 `SimpleJsonResourceReloadListener` 在服务端资源重载时加载；日志确认：
  - 5 building types
  - 3 job types
  - planning rules radius=64 / interval=400。

### 3.3 城镇与持久化

- `TownSavedData`（SavedData）保存到 `data/civitas_towns.dat`：
  - 城镇名称/创始人/维度/中心/半径；
  - 成员与角色（创始人/官员/市民）；
  - NPC 持久记录（姓名、职业、住址、饥饿、精力、满意度、活动、贡献）；
  - 建筑实例（类型、原点、朝向、状态、进度、货架、已付材料）；
  - 提案、库存、自动审批、口粮账、总贡献、规划状态。
- 已验证：`/civitas save`、世界自动保存、重进存档后 `[Civitas] 欢迎回到 “CivitasTown”`、人口/库存/建筑/提案仍在。
- 权限：创始人/官员可审批、驳回、开关自动审批；普通市民可查看和接工作；核心方块不可破坏。

### 3.4 市民与 AI

`CitizenEntity` + `CitizenGoal`：

- 饥饿/精力/满意度数值；
- 回家睡觉、进食、去农田耕作、去工地建造、取货/送达仓库、空闲散步；
- 玩家接相同职业后可贡献；
- 能力失败可观察：`受阻：...` 活动文本 + 日志；
- 寻路失败处理：卡住 80 刻后，若目标仍有效则做一次带日志的“恢复跳”到已验证安全落脚点，再继续交互，避免无限原地循环。
- 修复了市民在雪原被冻死、在新建墙体中窒息死亡的问题（第一版模拟单位免疫环境伤害，并关闭冻结）。

已验证到的市民活动：
- 农民在农田工作，货架出现 `minecraft:wheat=28, minecraft:carrot=14`；
- 搬运工把货架产出送入仓库，货架降到 4/2，仓库食物和库存增加；
- 夜间市民状态出现“睡觉中”；
- 新住宅完工后床位增加并触发新市民迁入；
- 玩家接农民工作后按工作一次，个人贡献 +3，总仓库产出由搬运工继续入仓。

### 3.5 规划与审批

- 需求判断：缺仓库、缺工棚、床位不足、食物不足。
- 选址：领地内、加载区块、非重叠、平坦度、与大厅最小距离、靠近大厅/仓库评分；尝试多个朝向。
- 提案包含类型、坐标、朝向、理由、材料清单和材料是否足够。
- 世界内用荧光 `blueprint_marker` 标出四角/核心预览。
- 玩家可在 GUI 提案页批准/驳回，也可用 `A/R` 快捷键；服务端校验权限。
- 自动审批：可开/关，开启后延迟一段时间自动批准并向全城镇播报。
- 材料不足时建筑状态为“等待材料”，UI/聊天栏提示缺料，材料补足后自动开工。

### 3.6 建设、生产与物流

- 批准后创建建筑实例、清场、建核心标记、从仓库扣材料；
- 建筑工按蓝图逐块放置，玩家也可在附近协助；
- 完成时床位/岗位/仓库等容量生效。
- 农田工作把产出放入该建筑货架；搬运工把货架送入仓库；市民饥饿消耗仓库食物，每日口粮也会从仓库扣除。
- 玩家可“领取口粮”“存入食物”。

### 3.7 GUI 与指令

- 总览/提案/市民/工作四页；显示人口、成员、食物、库存、口粮账、职业、住所、贡献、规划状态、建筑、提案、市民状态。
- 快捷键：`1-4` 切页，`A` 批准，`R` 驳回，`T` 自动审批，`W` 工作。
- 调试/管理指令：
  - `/civitas found <name>`、`join`、`gui`、`status`、`auto on|off`、`plan`、`supplies`、`job`、`work`、`save`、`propose`、`spawn`、`approve`、`reject`、`debug`、`hungry`、`abandon`、`help`。

---

## 4. 验证记录

### 4.1 构建

- 使用本机 Java 21.0.9、Gradle Wrapper 9.3.1、NeoForge 21.1.236。
- `.\gradlew.bat clean build` 成功。
- 最终产物检查：包含 `META-INF/neoforge.mods.toml`、全部 5 个建筑 JSON、3 个职业 JSON、规划规则、资源模型、语言文件。

### 4.2 启动

- `.\gradlew.bat runClient` 启动成功。
- 日志确认：
  - `Civitas bootstrap: loading town simulation`
  - `Civitas common setup complete`
  - `Civitas loaded 5 building types from data packs`
  - `Civitas loaded 3 job types from data packs`
  - `Civitas loaded planning rules (radius=64, planInterval=400)`
- 进入单人世界，右键/指令操作与 GUI 均可用。

### 4.3 核心循环点测

| 验收项 | 结果 | 证据/说明 |
| --- | --- | --- |
| 1. 工程可构建、可启动 | ✅ | `BUILD SUCCESSFUL`；客户端进入世界 |
| 2. 建立城镇，刷新后数据仍在 | ✅ | 多次重启后“欢迎回到 CivitasTown”，人口/库存/建筑仍存在；`civitas_towns.dat` 生成 |
| 3. 至少五类建筑且来自 JSON | ✅ | 数据包加载 5 类，城镇中实际生成大厅/住宅×2/仓库/农田/建造工棚 |
| 4. 市民自主吃饭、睡觉、工作 | ⚠️ 部分点测 | 睡觉、耕作、搬运、迁徙已观察到；进食逻辑已实现（饥饿低于 45 去仓库领取），但未在最终构建中单独截取“正在用餐”活动 |
| 5. 住房/生产不足时 NPC 提提案，可批准/驳回 | ✅ | 初始 4/4 床位立即提出住宅提案；GUI 中 `R` 驳回、`A` 批准均成功 |
| 6. 自动审批可开可关 | ✅ | `/civitas auto on` 后提案自动批准，`auto off` 后停用 |
| 7. 建设消耗仓库材料，完工增加容量 | ✅ | 住宅开工扣料；多次 0%→54%→100%，床位从 4 增至 6、10，迁入随之发生 |
| 8. 农田→仓库→消耗闭环 | ✅ | 农田货架 28 小麦+14 胡萝卜 → 搬运后 4+2，仓库食物/库存随之变化 |
| 9. 玩家接工作并产生贡献 | ✅ | `/civitas job farmer`（满员时志愿者身份）+ 在农田 `/civitas work`，GUI 个人贡献 0→3 |
| 10. 可读总览/审批 UI + 调试指令 | ✅ | 四页 GUI 截图验证内容渲染；命令列表已实现并测试保存/提案/调试等 |
| 11. 中文 README | ✅ | 本目录 `README.md` |

### 4.4 已修复问题

1. **客户端启动模块冲突/缺 NeoForge**：调整 `runClient` 的 classpath，不把原始 SRG/client jar 和 universal jar 同时塞进 `-cp`。
2. **创造模式物品页崩溃**：未注册物品的 blueprint_marker 被加入创造页，导致 `stack count must be 1`；已移除。
3. **GUI 正文被背景覆盖**：`super.render` 会再次绘制背景；已改为先 `super.render` 再绘制文字。
4. **市民冻死/在建墙里窒息**：关闭冻结并免疫冻结/窒息/摔落/溺水环境伤害，保证模拟单位存活。
5. **市民寻路原地卡死**：加入可观察的受阻断 + 恢复跳，避免无限循环。
6. **玩家接工作因 NPC 满员被拒**：允许玩家以志愿者身份接取已存在岗位的职业，仍产生有效贡献。
7. **奠基建筑散落在陡坡**：新增加固/平整 44×44 初始台地逻辑（在最后一次完整客户端点测后加入，构建通过，但未再单独用全新奠基流程截图验证）。
8. **存档数据未及时保存**：加入 `/civitas save`，直接调用 DimensionDataStorage.save()。

---

## 5. 已知限制与测试缺口

- **最终构建下的进食未单独点测**：实现存在（饥饿 <45 → 去仓库/大厅 → 消耗食物 → 进入 40 tick 用餐状态），且饥饿数值、食物库存链路已验证，但没有在最终客户端中捕捉到完整的“饥饿→步行→进食”全过程。
- **初始台地平整逻辑**在最后一次客户端会话之后加入；`compileJava/build` 已通过，未再用全新世界完整走一遍奠基截图。
- 无真实床方块；睡眠是“找到家/大厅核心 + 在附近进入睡觉状态”的抽象。仓库是虚拟城镇库存，不是真实箱子。
- 市民寻路在粗糙地形会触发恢复跳/近距离跳转；日志会记录 `used recovery hop`。这是第一版可玩性折中，不是最终 AI 品质。
- UI 为固定 410×310 逻辑面板；在极小窗口/高 DPI 环境下可能裁边，需要调大窗口或 GUI 缩放。
- 玩家在测试环境被冻死过一次；正常试玩应使用创造模式/合适生物群系，或给玩家保暖装备。市民已免疫环境致死。
- 离线 Gradle 工程不是标准联网 MDK：依赖本机 NeoForge 安装、`libs.list` 与本地 Gradle 发行包；换机器需要按 README 调整路径。
- 未验证多人服务器、专用服务器、远程发布、CurseForge/Modrinth。
- 长时间无窗口自动化点测中，客户端出现过两次被宿主以非零码终止（无崩溃报告），核心流程在分会话中验证；这属于测试宿主/无窗口环境限制，不是构建失败。
- 未完成阶段 2–4 的额外建筑、战争、外交、LLM 对话等，均按需求刻意不做。

---

## 6. 说明

- 未访问、修改或删除 `C:\Users\28351\Desktop\Minecraft` 下的任何内容。
- 未推送到远程、未 force-push、未发布到 CurseForge/Modrinth。
- 未写入任何令牌、密钥或账号凭证。
- 按后续用户指示使用并保留 `TEST`、`CivitasTest`、`CivitasWarm` 存档；未再次启动第二个客户端覆盖测试。
- 本报告与 README 中列出的路径均位于本工作目录。
