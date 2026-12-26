# 警察局 · civitas:police_station

[原生四级蓝图](../../src/main/resources/data/civitas/buildings/police_station.json)采用 17×10 地块，含地板共预留 16 层。正门在街面中央，进门左侧是接待、候座和装备柜，右侧是值班台和登记区。二级起沿后墙梯子上楼，可到档案室和长桌。四级均不设数字招牌或盾形装饰。

| 时代 | 外观 | 室内 | 警务岗位 |
| --- | --- | --- | --- |
| 原始 | [圆木石基、中央老虎窗](lv1-front.png) | [木制值班台](lv1-desk.png) | 1 |
| 传统 | [德式木构山墙、花窗台](lv2-front.png) | [木梁和书架](lv2-desk.png) | 2 |
| 工业 | [红砖钟楼、铜檐](lv3-front.png) | [石质柜台](lv3-desk.png) | 3 |
| 现代 | [蓝白横檐、玻璃门厅](lv4-front.png) | [浅色登记区](lv4-desk.png) | 4 |

工业期参考[汉堡 Davidwache 警局](https://www.hamburg-tourism.de/sehen-erleben/sehenswuerdigkeiten/davidwache/)的砖砌立面。截图来自 Minecraft Java 1.21.1、NeoForge 21.1.236 隔离客户端。截图当天游戏把普通单箱显示为礼物盒。

## 放置和功能

局部坐标从西北地板角起算。南、东、北、西对应 facing 0、1、2、3，由 TownStructures.worldPos 旋转。保留 origin (10,0,6) 和 civic 分类，职业 civitas:police 从 1 岗起每级增加 1 岗。

| 设施 | 局部坐标 |
| --- | --- |
| 橡木门下半 | (8,1,7)，门前两排贯通 |
| 唯一功能锚点 $ | (10,1,4)，警员侧 (10,1,3) |
| 登记讲台 | (12,1,4)，访客侧 (12,1,5) |
| 失物、证物单箱 | (8,1,2)、(12,1,2)，从 z=1 操作，用途仅为布局建议 |
| 待命 | (10,1,5)、(9,1,5)、(11,1,5)、(10,1,6) |
| 巡逻 | x=4、16 与 z=8、9 的四个组合，y=1 |

[值班台模型](../../src/main/resources/assets/civitas/models/block/police_station.json)用原版材质拼出双面蓝白棋格、登记簿、墨水瓶和桌牌。沿用已注册的 police 工位、四向方块状态和继承模型的物品。施工围挡逻辑不变，SitePlots 在完工和日常维护时跳过警察局永久围栏。未做旧地块迁移或清理。

## 复验

[16 组实放记录](audit.txt)来自 [PoliceAssetsSmoke](../../src/smoke/java/com/civitas/PoliceAssetsSmoke.java)。每向先 placeInstant 放一级，再连续 applyAuthoredLevel 到四级。在不同地块重新放置四座南向建筑取景。检查每一步方块与支撑、门上下半和开关、锚点朝向与数量、完工识别、PoliceDuty 启用及编制、光源、箱实体与开盖空间。开门后从街面按实心地板和两格净空做四邻域搜索，覆盖登记、候座、值班台两侧、全部待命点和两排共 26 格巡逻通道。

在本工作树用独立 Gradle 缓存执行，复跑时换一个空目录。

~~~powershell
$env:GRADLE_USER_HOME="$PWD\.gradle-home"
.\gradlew.bat --offline compileJava compileSmokeJava compileRegressionJava regression logicCore navClimb settlement supplyChain constructionProto needActivity
.\gradlew.bat --offline runClient -PconstructionSmoke=true -PsmokeScenario=police-assets -PisolatedGameDir=build/police-assets/game
.\gradlew.bat --offline runClient -PconstructionSmoke=true -PsmokeScenario=police-duty -PisolatedGameDir=build/police-duty/game
~~~

## 验收边界

- 从 R113（9f892205）独立开发。交接检查时 dev 已到 R117（2475d2a9），这四轮未改动本次交付文件。未合并、推送或在 dev 上运行。
- 最终离线编译、主回归与六组专项任务通过。资产场景 8e8ed437-ea11-4306-b3d5-df7b2b370253 在全新超平坦世界通过 16 组原地放置和升级检查，另有四个独立取景地块。每个等级的灯数依次为 13、16、16、19。四级共享调色板，校验器会对其中的高时代材料给出原始时代提示，单层木屋也有上部可站立但无梯子的提示。原始级只有挑高屋顶，没有楼上岗位。警局无蓝图校验错误或模型缺图。
- 未验证自然建镇、逐块施工、旧版警局存档迁移、多人、崩溃恢复或物品栏实机外观。原地换级测试不保证旧建筑或容器内容自动迁移。四向通路检查是世界方块连通性检查，不代表 16 组都跑过 NPC 寻路。
- police-duty 首启（26fe7c8b-d383-43dd-acef-59d8724ad562）和同一测试世界正常保存重开均通过。一级警局实测 1 名警员进入待命范围、巡逻覆盖 4/4 点，拆掉值班台后停职，恢复后重新执勤。重开第 120 tick 仍绑定同一警局。重开时在原命令追加 -PsmokeResume=首启结果文件中的UUID。

## R138 集成复验

以上为独立设计阶段记录。R138 已在 ffb7a70 基线上集成并复验四向实放、登记台交互、警员扩编和同档重开，详见[开发日志](../开发日志.md)。
