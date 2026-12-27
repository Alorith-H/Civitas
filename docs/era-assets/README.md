# Civitas 四时代资产交接

这里记录四类原有缺口的首次补齐。后续在 R207 调整了完工围栏、照明和切石机旁的窗台，合并后的清单、实机结果和复现命令见 [路线建筑交接](../roadmap-assets/README.md)。

初版基线为公开 dev 的 R199，`fc47004e071f703837b999c18aa2b62bd4ccfd3d`。分支 `assets/blueprint-review`。仓库未发现 AGENTS.md。[四时代图册](atlas.png) 根据主文件的体素绘制，示意颜色、门、花盆、栅栏和玻璃与游戏渲染有差异。

## 缺口与完成情况

对照 CivitasRegistry.specs、CivitasData.resolveForEra、BlueprintRegistry、TownManager、TownEconomy、8 个 jobs、planning 及资源文件。16 个登记类型都有主文件，没有缺失建筑 ID、缺注册的专属方块或确认无法解析的蓝图。4 个类型缺时代或功能锚点，已补成 16 个主设计。三种旧住宅都叫橡木村舍，相同等级的几何在三种住宅之间逐格相同，全部标原始时代。工坊主文件四级都标原始，另有四级全标传统的覆盖，缺工业和现代。四种旧锚点均是 crafting_table。现有专属方块已注册并有模型，直接接入，无需新增代码。

|主 ID 和尺寸|原始|传统|工业|现代|专属方块与锚点|
|---|---|---|---|---|---|
|builder_hut 19×16|木料垛、低坡工棚|木架山墙、砌石料场|锯齿采光顶、吊架|青色挑檐、天窗|builder_hut_station (7,1,9)|
|house_birch 21×18|浅木庭院花架|前伸小山墙、盆花廊|砖柱玻璃采光顶|白色平台、玻璃雨棚|house_birch_station (7,1,11)|
|house_spruce 21×18|陡坡木舍、石烟囱|叠山墙、挑廊|砖拱架、缓坡红顶|单坡高窗、外露竖肋|house_spruce_station (7,1,11)|
|house_stone 21×18|毛石厅、木塔帽|深色塔尖、木圈梁|砖砌高塔、垛口|青色塔冠、条形玻璃|house_stone_station (7,1,11)|

同楼原点 (8,0,10)，门朝本地 +Z，预留高度工坊 15、住宅 16。工坊保留工作台、切石机、铁砧和磨石，建筑工 1 起每级 +1。每座住宅两床，无新增职业。普通方块均属 minecraft，唯一非原版方块为各自的 civitas 工作站，每级恰好一个，模型引用原版贴图。沿用空 materials 与 BuildingType 逐格扣料，工作站耗一个讲台，盆花用花盆与虞美人。没有改自动采集或配方，原版材料不保证全部可自动供货。

## 文件与范围

- 根目录 `src/main/resources/data/civitas/` 下的 `buildings/<主 ID>.json`、`buildings/eras/traditional/builder_hut.json` 及 `styles/{colonial,medieval_oak,nordic}/` 下的 `builder_hut.json` 与 `eras/traditional/builder_hut.json`。共 11 份，版本 25。传统覆盖保留传统开局，顺序为传统初建、传统扩建、工业、现代。
- 未重复制作 bakery、farm、house、house_double、house_family、inn、lumber_camp、market、mine、police_station、town_hall、warehouse。警局保持 17×10 及原值班台。矿场和仓库保留开放入口，允许无门方块。新设计均无环绕地块的围栏，桦木庭院只留局部栏杆，云杉挑廊设护栏。警局缺 block.civitas.police_station 中英文键，单独报告，未改动。
- planning/future_eras.json 仍声称工业、现代只有接口。实际主文件内嵌 level_layers。等级由 TownStructures.blueprintLevel 选择，level_meta 描述时代，城镇时代本身不强制所有建筑切换等级。沿用现有解析和风格回退逻辑。新增路线建筑见本次交接清单。
- 复用 `src/main/resources/assets/civitas/{blockstates,models/block,models/item}/<专属方块>.json` 和现有 StationBlock 交互。旧存档未修改，既有完工实例不会因加入文件而保证原地自动改造。
