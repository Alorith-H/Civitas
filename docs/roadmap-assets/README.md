# Civitas 四时代建筑资产

按公开 `dev` 的 R207（`bc9567c9d05d7c83ad2de722204353778ef35c9e`）核对。项目未发现 `AGENTS.md`。范围包括 [开发路线](../../开发路线.md) §4.2、§4.6、§4.8–4.10，建筑、规划、风格、八种职业、工位登记与加载验证。包内有 41 类路线新建筑和 4 类原有缺口的修复，共 45 类、180 个主设计。每个主 ID 的地面宽深、原点、门或街口与功能锚点跨四级保持不变。

## 缺口怎么统计

|基线状态|核对结果|处理|
|---|---|---|
|已注册且缺主文件或专属方块登记|各 0。16 类全部能加载，8 个职业引用都有对应建筑|按运行时注册与实际层数据核对|
|已注册但时代不齐或外观占位|`builder_hut` 的主文件四级全标原始，传统覆盖四级全标传统，缺工业和现代。`house_birch`、`house_spruce`、`house_stone` 同名橡木村舍，同等级逐格相同，均只标原始。四类都把普通工作台放在功能锚点|复用各自已注册的专属方块，重做 4×4 个主设计和 7 份工棚覆盖，详见[原有四类](../era-assets/README.md)|
|已有四时代和专属方块|`bakery`、`farm`、`house`、`house_double`、`house_family`、`inn`、`lumber_camp`、`market`、`mine`、`police_station`、`town_hall`、`warehouse`|保留这 12 类的蓝图和工位模型。警局沿用 R138 的 17×10 值班台布局|
|配置与资源不一致|`planning/future_eras.json` 的说明已过时。多数工业与现代外观已在 `level_layers` 中|不按目录空缺重复造楼。警局有注册和模型，缺中英文方块名与独立方块掉落表，原样保留|
|路线尚无独立建筑或方块|§4.2 的 40 类，加 §4.9 纪念建筑 1 类。章节没有逐项指定机器 ID|补 41 个建筑 ID、164 个主设计、41 个专属方块及其物品、模型、方块状态、掉落表和双语名称。下表列出本次定名|
|加载失败与校验提示|未发现不能解析的基线主文件。合并测试中，另外 10 类旧建筑的 40 个等级仍触发旧校验器的错误记录，加载器继续接纳|没有关掉这些诊断。名单及限制见下文|

§4.2 把学校与图书馆、教堂与祠堂、道路与桥梁分别计数，灯具和市政照明合计一项，共 48 项。已有伐木场、矿场、面包房、市场和旅馆 5 项。道路与照明由 `TownStructures.paveRoadToCenter`、`placeStreetLamp` 按路段生成。仓库升级节点按现有仓库升级处理，路线没有给独立占地或建筑 ID。这 3 项没有另建固定建筑。分站单列，喷泉、雕像和绿化归入广场、纪念建筑等场地。玩家摊位沿用商店及市场的场景。临时围挡和现场箱继续由工地管理。

## 采石场和矿场

`mine` 仍承担地下开采。`quarry` 是 19×17 的天然石料加工场，左侧收料，中间四台原版切石机，右侧陈列和装运石砖、石砖台阶。量石尺台 `civitas:quarry_station` 固定在 (11,1,12)，与原版切石机分工。原始木棚、传统石拱山墙、工业吊架和锯齿顶、现代挑檐与采光带保留同一通道。没有水、岩浆、刷石机或采矿逻辑。`stonemason` 单独表现装饰石作。

## 建筑与方块

坐标按局部 (X,Y,Z) 记录。宽深为 X×Z，+Z 临街。所有下表建筑的专属方块 ID 为 `civitas:<主 ID>_station`。主蓝图的 L1–L4 顺序为原始、传统、工业、现代。四级各有自己的体素层，普通方块和专属模型引用的贴图来自原版。专属方块由 Civitas 注册，右击沿用 `StationBlock` 的建筑信息交互。

|组别|建筑与主 ID|宽×深|原点|专属方块与锚点|入口|
|---|---|---|---|---|---|
|生产|果园 · `orchard`|19×17|(9,0,12)|果园分级筐 (7,1,12)|敞口|
|生产|牧场 · `ranch`|21×17|(10,0,11)|牧场饲料槽 (9,1,11)|敞口|
|生产|渔场 · `fishery`|17×17|(8,0,11)|渔场理网架 (6,1,11)|敞口|
|生产|采石场 · `quarry`|19×17|(9,0,12)|采石场量石尺台 (11,1,12)|敞口|
|生产|猎户小屋 · `hunting_lodge`|15×13|(7,0,8)|猎户踪迹图台 (6,1,8)|门廊|
|生产|蜂场 · `apiary`|17×15|(8,0,10)|蜂场取蜜框 (10,1,10)|敞口|
|加工|厨房 · `kitchen`|13×13|(6,0,8)|厨房切配台 (4,1,8)|门廊|
|加工|酿造坊 · `brewery`|17×15|(8,0,10)|酿造坊出液阀 (10,1,10)|门廊|
|加工|熔炼厂 · `smeltery`|17×15|(8,0,10)|熔炼厂浇铸槽 (6,1,10)|敞口|
|加工|锯木坊 · `sawmill`|21×13|(10,0,8)|锯木坊导锯台 (8,1,8)|敞口|
|加工|织布坊 · `weaving_house`|15×13|(7,0,8)|织布坊梭架 (9,1,8)|门廊|
|加工|制革坊 · `tannery`|17×13|(8,0,8)|制革坊绷皮架 (6,1,8)|敞口|
|加工|磨坊 · `mill`|17×17|(8,0,11)|磨坊落粉斗 (7,1,11)|门廊|
|工匠|铁匠铺 · `blacksmith`|15×13|(7,0,8)|铁匠风箱 (6,1,8)|敞口|
|工匠|木工坊 · `carpentry`|17×13|(8,0,10)|木工夹具台 (10,1,10)|敞口|
|工匠|石匠坊 · `stonemason`|15×15|(7,0,10)|石匠雕刻座 (6,1,10)|敞口|
|工匠|工具作坊 · `toolsmith`|13×11|(6,0,7)|工具校准台 (5,1,7)|门廊|
|工匠|武器工坊 · `weaponsmith`|17×13|(8,0,8)|武器工坊打磨架 (6,1,8)|门廊|
|工匠|盔甲店 · `armorer`|13×13|(6,0,8)|盔甲店量体架 (8,1,8)|门廊|
|商业|商店 · `shop`|11×11|(5,0,7)|商店结算机 (4,1,7)|门廊|
|商业|货栈 · `trading_post`|19×15|(9,0,10)|货栈磅秤 (11,1,10)|敞口|
|商业|酒馆 · `tavern`|17×15|(8,0,10)|酒馆酒头 (6,1,10)|门廊|
|公共|水井 · `well`|9×9|(4,0,7)|水井绞盘 (3,1,7)|敞口|
|公共|桥梁 · `bridge`|9×19|(4,0,15)|桥梁桥头标尺 (2,1,15)|敞口|
|公共|广场 · `plaza`|19×19|(9,0,14)|广场公告台 (6,1,14)|敞口|
|公共|纪念建筑 · `monument`|13×13|(6,0,9)|纪念建筑铭牌座 (5,1,9)|敞口|
|文教|学校 · `school`|17×15|(8,0,10)|学校教具台 (6,1,10)|门廊|
|文教|图书馆 · `library`|17×15|(8,0,10)|图书馆借阅台 (10,1,10)|门廊|
|文教|诊所 · `clinic`|15×13|(7,0,8)|诊所分诊台 (6,1,8)|门廊|
|文教|教堂 · `church`|15×19|(7,0,13)|教堂乐谱架 (6,1,13)|门廊|
|文教|祠堂 · `shrine`|19×17|(9,0,11)|祠堂香案 (11,1,11)|敞口|
|文教|议事厅 · `council_hall`|19×15|(9,0,10)|议事厅表决台 (7,1,10)|门廊|
|文教|档案馆 · `archive`|15×13|(7,0,8)|档案馆索引柜 (9,1,8)|门廊|
|安全|哨所 · `outpost`|11×11|(5,0,7)|哨所信号箱 (4,1,7)|敞口|
|安全|兵营 · `barracks`|21×15|(10,0,10)|兵营点名台 (8,1,10)|敞口|
|安全|城墙 · `city_wall`|19×9|(9,0,6)|城墙巡检台 (7,1,6)|敞口|
|安全|城门 · `city_gate`|19×11|(9,0,7)|城门验讫台 (7,1,7)|敞口|
|安全|瞭望塔 · `watchtower`|11×11|(5,0,7)|瞭望塔测向仪 (4,1,7)|敞口|
|交通|驿站 · `waystation`|19×15|(9,0,10)|驿站邮袋架 (7,1,10)|敞口|
|交通|码头 · `dock`|19×17|(9,0,12)|码头系缆桩 (11,1,12)|敞口|
|交通|仓库分站 · `warehouse_branch`|15×13|(7,0,8)|分站分拨滑道 (6,1,8)|敞口|
|既有缺口|建筑工小屋 · `builder_hut`|19×16|(8,0,10)|建造师小屋工作台 (7,1,9)|门廊|
|既有缺口|桦木庭院住宅 · `house_birch`|21×18|(8,0,10)|桦木住宅登记桌 (7,1,11)|门廊|
|既有缺口|云杉山舍 · `house_spruce`|21×18|(8,0,10)|云杉住宅登记桌 (7,1,11)|门廊|
|既有缺口|石砌塔屋 · `house_stone`|21×18|(8,0,10)|石砌住宅登记桌 (7,1,11)|门廊|

## 接入范围

- 主文件在 `src/main/resources/data/civitas/buildings/<主 ID>.json`。既有工棚附 `buildings/eras/traditional/` 和 `styles/{colonial,medieval_oak,nordic}/` 下的普通与传统覆盖。传统覆盖依次是传统初建、传统扩建、工业、现代。其余沿用现有风格回退。`level_meta` 描述各级外观，城镇时代不会自动把完工建筑换成另一等级。
- 专属方块在 `src/main/java/com/civitas/registry/CivitasRegistry.java` 的 `StationSpecs` 登记。资源位于 `src/main/resources/assets/civitas/{blockstates,models/block,models/item}/`、`lang/{zh_cn,en_us}.json` 和 `src/main/resources/data/civitas/loot_table/blocks/`。模型按实际用途逐件构成，兼容原有四向状态。`McBuildPhases` 和离线回归共用登记表。
- `BuildingType` 的可选 `open_plot` 默认为关闭。此批 45 类启用，完工时免加整圈围栏。施工围挡、牧场内部分栏、桥侧栏杆、码头灯柱等仍保留。25 类用敞口，20 类带门。`SitePlots` 和 `TownStructures` 按旋转后街口确定补给与铺路位置。`BlueprintValidator` 对敞口检查地坪和双格净空，按单级实际使用的调色板和该级时代出诊断。
- 继承逐格计料和升级差额，工位折算一个原版讲台，盆花需要一个花盆及一朵花，每格水需水桶。原版物品可用性不代表城镇能自动生产整张清单。工棚保留建筑工岗位，三类住宅保留两床。路线新增 41 类保留现有职业配置，`jobs` 为空。仓库分站使用现有仓储标志。没有新增配方、职业、自动订单或自动提案决策。
- 在测试城镇使用权限等级 2 的 `/civitas propose quarry` 或替换末尾主 ID，审批首个提案用 `/civitas approve`。先确认首个提案是目标建筑。靠近完工建筑后用 `/civitas upgrade` 发起升级。沿用现有选址、类别和地区规则。`armorer`、`shop`、`trading_post`、`tavern` 的商业类别从传统解锁，`bridge`、`dock` 的交通类别从工业解锁。其他新类的类别从原始解锁。自动规划仍按 `CityPlanner` 的现有需求表选择。
- 原地升级测试使用允许原地升级的地块。`BuildingMigrationEngine` 在工业区等地仍可能选择重建。桥梁、码头的水岸和路网衔接要结合地形复核。旧存档里的完工建筑不会因导入补丁而保证自动重铺。

## 自行复核

从仓库根目录运行。需要 Python 3.9+，以及仓库指定的 JDK 21、Minecraft 1.21.1 和 NeoForge 21.1.236 本地库。以下为 PowerShell 示例。把 `$mc` 指向安装目录，若使用本机 Gradle，可用 `gradle` 替换包装器。各场景使用独立测试目录。

```powershell
$mc = "D:\Minecraft\.minecraft"
$jar = "$mc/libraries/net/minecraft/client/1.21.1-20240808.144430/client-1.21.1-20240808.144430-extra.jar"
$qa = "build/roadmap-" + [guid]::NewGuid().ToString()
python tools/audit_era_assets.py
python tools/audit_roadmap_assets.py --client-jar "$jar" --materials roadmap-materials.csv
.\gradlew.bat "-Pminecraft_home=$mc" compileSmokeJava build
foreach ($scenario in "roadmap-queue","roadmap-assets","roadmap-quarry") {
    .\gradlew.bat "-Pminecraft_home=$mc" runClient -PconstructionSmoke=true "-PsmokeScenario=$scenario" "-PisolatedGameDir=$qa/$scenario"
    if ($LASTEXITCODE) { throw $scenario }
}
$prior = (Get-ChildItem "$qa/roadmap-quarry/result-*.txt").BaseName.Substring(7)
.\gradlew.bat "-Pminecraft_home=$mc" runClient -PconstructionSmoke=true -PsmokeScenario=roadmap-quarry "-PisolatedGameDir=$qa/roadmap-quarry" "-PsmokeResume=$prior"
python tools/verify_roadmap_delivery.py --mod-jar build/libs/civitas-1.0.0.jar --client-run "$qa/roadmap-queue" --client-run "$qa/roadmap-assets" --quarry-run "$qa/roadmap-quarry" --materials Civitas-materials.csv
.\gradlew.bat "-Pminecraft_home=$mc" runClient -PconstructionSmoke=true -PsmokeScenario=roadmap-photos-quarry "-PisolatedGameDir=$qa/photos"
```

`roadmap-photos` 拍全部 45 类。后缀也可写逗号分隔的主 ID。每类 6 帧，前四帧是各时代实景，另两帧是现代工位和移去上层后的俯视。建造、拆顶和保存都只在本次测试新建的平坦世界内进行。`src/smoke/java/com/civitas/Roadmap*Smoke.java` 不进入正式模组。

|检查|R207 合并资产结果|
|---|---|
|离线全量|57 个主 ID，64 份文件，256 个等级，各四方向。41 个新模型几何各异，164 个新等级的占用形状无重复。检查调色板、物品、贴图、工位定位与朝向、床门、通路和固定设施。|
|构建|Gradle 9.3.1 执行 `compileSmokeJava build`，仓库回归、压力等 68 组成功。标准 `test` 没有测试源码。成品 JAR 中 249 项资源同源文件逐字节一致。|
|实机入口与原地升级|云端 Linux 运行 NeoForge 客户端。两条路径分别对 45×4 时代×4 朝向执行 720 组，每条收到 720 条正确工位回执。`roadmap-queue` 经过施工、升级队列并对账。`roadmap-assets` 走直接放置与切换等级。两者都核对提案、三种风格选择、旋转、入口、净空、支撑、地面以上残留与道路。测试城镇用现代时代和允许各类建筑的新区，材料按目标模拟，脚本准备地面。|
|采石场玩家建造|`roadmap-quarry` 使用生存模式、新区开启原地升级、预置建筑工身份和仓库。通过提案、审批、玩家工作与升级指令，逐步从库存取料并核对手持扣料。初建 841 件，升级依次 872、705、758 件，合计 3,176 件。三次缺料尝试均被拒绝。每级打开 4 台原版切石机，以 4 块石头得到 2 块石砖和 4 块石砖台阶。重开同一测试世界后核对建筑 ID、等级、锚点、贡献、桶中标记物和切石机。|
|边界|脚本负责供料、清理草地及移动玩家。未验证 NPC 独立采集、搬运、攀高、全城自动施工或 Windows 正式存档。离线测试环境缺完整声音索引和窗口图标，在线身份服务不可用。原版方块与贴图从本地客户端包载入。|

### 仍可见的诊断

`farm`、`house`、`house_double`、`house_family`、`inn`、`lumber_camp`、`market`、`mine`、`town_hall`、`warehouse` 的旧层仍有门、净高、窗格等校验记录。运行时日志为 58 份基础与时代蓝图、6 份风格覆盖、0 拒收。45 类变更没有 `failed validation` 记录，仍有非阻断提示，包括露天场地的屋顶覆盖、玻璃窗、屋顶或设备上方没有楼梯、原始时代玻璃、上部空腔的照明等。按校验器的光照传播范围检查，入口能走到的封闭地面未见低于 8 的格子。封闭酒罐及磨坊侧仓共 45 个地面格未照亮。

`scripts/validate_buildings.py` 按已废弃的 `C` 字符寻核，`tools/check_blueprints.py` 固定了门窗家具字符。两者不作为这批调色板和专属锚点的验收依据。未修改这两份脚本。
