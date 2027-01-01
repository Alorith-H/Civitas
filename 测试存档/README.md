# NEW 建厅测试存档

供开发和回归使用。二十九份施工快照来自同一座真实三人城镇的不同关服时点及独立分支，蓝图 v27，市政厅共 1153 步。环境为 Minecraft Java 1.21.1、NeoForge 21.1.236、Java 21。全部为云端隔离测试世界，只含固定离线测试玩家。不要用个人世界覆盖它们。

## 先恢复，再复制

在仓库根目录运行。恢复与校验只需要 Python 3.10+ 标准库。实机启动还需要 [验收环境](../tools/验收.md) 中的游戏、资源和依赖。涉及存档 NBT 核对时安装 `nbtlib==2.0.4`。

```sh
python3 -B tools/restore_saves.py
python3 -B tools/test_restore_saves.py
```

恢复工具校验归档，再核对二十九份报告、三人身份回执、账目和供料分支。目录位于 `build/acceptance/charter-v27/<步数>/survival-start/`。相同内容可以重复执行。如果已有本地改动，工具会报错并保留目录。先另存自己的修改再恢复。已有未修改的基础档时，复跑恢复命令只补入缺少的 561、584、612、627、628、631、632、633、634、663、666、678、694、704、710、719、724、726、727、728、729、740、756、772 步目录。验收器始终复制到新目录，别在原始快照上直接开服。

| 步数 | 来源 | 场景和限制 |
|---|---|---|
| 490 | R269 `ef839f5` | 无外部补给。下一格灯笼缺铁。可从此处单独复测镇长收到真实请求后交 1 份粗铁。 |
| 494 | R271 `2c26bb4` | 从 490 分出。已交 1 份粗铁并重开，灯笼已装好。关服实铺 494，最后一次运行中采样为 492。 |
| 509 | R275 `8aea62d` | 从 494 分出。营火旁有 1 份掉落的干海带。 |
| 511 | R274 `191ad7d` | 同样从 494 分出。搬运工在水中，背包带有为本工地采收的 1 株海带。 |
| 535 | R275 `8aea62d` | 从 511 分出。炉子 (121,71,158) 内有 1 沙、5 玻璃。原运行早于 R277 的专用停炉选项，需另核对原炉收取与实铺。 |
| 561 | R285 `d75afe5` | 从 535 分出。原炉收完 6 玻璃，后续再烧 6 块，8 块已上墙、4 块在手。三处垫脚石已回收，下一格为橡木板。 |
| 584 | R288 `b288955` | 从 561 分出，无新增投料。下一格玻璃。原炉 (121,71,158) 中有 6 沙和 3 块待燃橡木板，另 1 块已点燃，当前 96/200 刻，余火 205。重开先核对本炉能否一次收取 6 块玻璃。 |
| 612 | R288 `e96a6f6` | 从 GitHub 重新检出 584 后续建，无新增投料。先从原炉收 6 块玻璃，已上墙。第二炉有 4 玻璃、2 沙、1 块待燃木板。下一格为 (128,73,163) 的玻璃。 |
| 627 | R289 `ce7ca6b` | 从 612 继承一次粗铁交付。原炉收齐 6 块，3 块上墙、3 块由工人携带。下一格是 (124,73,166) 的灯笼。已收到缺铁与口粮请求，保留为独立缺料样本。 |
| 628 | R292 | 也从 612 分出。原有 1 份粗铁交付，另按通知补 7 铁粒。上一盏已装好，火把余 1 支。下一盏 (128,73,166) 仍缺 8 粒。 |
| 631 | R294 | 从 628 重开，又在工地箱交 8 铁粒。装好 (128,73,166)，再铺两格。下一盏 (134,73,166) 缺 8 粒，工地另需 4 个面包。 |
| 632 | R297，运行时 R296 `b36fc03` | 从 631 重开，只交 8 铁粒。火把 0→4→3，安装 (134,73,166)。下一盏在 (138,73,166)，未投口粮。 |
| 633 | R300，运行时 R299 `8b59105` | 从 632 重开，只交 8 铁粒。用余下的 3 支火把中的 1 支安装 (138,73,166)，余 2 支。下一盏在 (128,73,173)，未投口粮。 |
| 634 | R301 | 从 633 重开，只交 8 铁粒。等同伴烤完海带后接手 1 支火把，安装 (128,73,173)，余 1 支。下一盏在 (134,73,173)，未投口粮。 |
| 663 | R302 | 从 634 重开，只交 8 铁粒。用仅剩的 1 支火把安装 (134,73,173)，火把余 0，随后取用工地箱橡木原木续铺屋架至 663/1153。未投口粮。 |
| 666 | R303 | 从 663 重开，无新增投料。三人取用工地箱橡木原木续铺屋架至 666/1153，园丁砍树补种并搬运材料，搬运工采海带、园丁进食。未投口粮。 |
| 678 | R304 | 从 666 重开，无新增投料。三人取用余下 3 根橡木原木续铺至 667，随后砍树、补种并搬运材料回工地箱，续铺屋架至 678/1153（新增 10 根橡木原木、2 块圆石）。搬运工烤海带，建造工吃 2 个干海带，未投口粮。 |
| 694 | R305 | 从 678 重开，无新增投料。三人取用工地箱余下圆石与砍伐的橡木原木续铺屋架至 694/1153（新增 16 根橡木原木位于屋脊 y=74，另砍走 16 根原木；工地箱余 26 块圆石）。搬运工低满意度未满一日，不再采海带，只在箱旁等口粮，也协助砍树搬运。未投口粮。 |
| 704 | R306 | 从 694 重开，无新增投料。重载后实体顺序变化，苏禾成为主建造工、林川作为第二建造工协助砍树搬运，周砚砍树搬运并补种 1 株橡树苗；三人取用工地箱余下橡木原木续铺屋脊至 704/1153（新增 10 根橡木原木位于屋脊 y=74，另砍走 10 根原木；工地箱圆石 69 未动，木棍 17→20、橡树苗 6→7）。未采海带、未进食，口粮请求由 1 上调至 4 个面包，未投口粮。 |
| 710 | R307 | 从 704 重开，无新增投料。苏禾主建造，林川、周砚砍树搬运并补种 1 株橡树苗；三人取用砍伐的橡木原木续铺屋脊至 710/1153（新增 6 根橡木原木位于屋脊 y=74，另砍走 6 根原木；工地箱圆石 69、木棍 20 未动，橡树苗 7→6）。未采海带、未进食，口粮请求为面包×4，未投口粮。 |
| 719 | R308 | 从 710 重开，无新增投料。苏禾主建造，林川、周砚砍树搬运并补种 1 株橡树苗；三人取用砍伐的橡木原木续铺屋脊至 719/1153（新增 9 根橡木原木位于屋脊 y=74，另砍走 9 根原木；工地箱圆石 69 未动，木棍 20→26、鸡蛋 7→8、橡树苗 6→9）。林川砍树拾得苹果自食 1 个（饥饿 37→82、满意度 20→35），未投口粮。 |
| 724 | R309 | 从 719 重开，无新增投料。林川主建造，苏禾、周砚砍树搬运并补种 2 株橡树苗；三人取用砍伐的橡木原木续铺屋脊至 724/1153（新增 5 根橡木原木位于屋脊 y=74，另砍走 5 根原木；工地箱圆石 69、木棍 26 未动，小麦种子 10→13、小麦 0→1、橡树苗 9→7）。林川饥饿时在工地箱旁等口粮，未进食，口粮请求由面包×3 上调至 ×5，未投口粮。 |
| 726 | R310 | 从 724 重开，无新增投料。林川主建造，苏禾、周砚砍树搬运；三人取用砍伐的橡木原木续铺屋脊至 726/1153（新增 2 根橡木原木位于屋脊 y=74：(141,74,163)、(142,74,163)；另从 (143,67..70,192) 砍走 4 根原木；工地箱圆石 69、木棍 26、小麦种子 13、小麦 1 未动，工地箱新增 2 根橡木原木，林川背包新增 1 根橡木原木；另有 1 株自然长成的橡树（14 根原木））。林川饥饿时在工地箱旁等口粮，未进食，口粮请求为面包×5，未投口粮；下一格悬挂灯笼 (129,73,157) 缺铁，周砚提示灯笼缺铁锭或粗铁。 |
| 727 | R311 | 从 726 重开，只交 8 铁粒。周砚用 1 根存档橡木原木在 (121,71,158) 烧木炭，再用 1 木炭和 1 木棍制 4 支火把，取 1 支与 8 粒铁粒制灯笼，装好第一盏悬挂灯笼 (129,73,157)，余 3 支火把存入工地箱；林川等待材料交接，苏禾收繁种小麦并砌筑。下一盏悬挂灯笼 (133,73,157) 缺 8 粒，未投口粮。 |
| 728 | R312 | 从 727 重开，只交 8 铁粒。周砚不再烧炭或另制火把，直接用随身余下的 1 支火把与 8 粒铁粒制灯笼，装好第二盏悬挂灯笼 (133,73,157)，余 2 支火把仍随身；林川等待口粮，苏禾等待材料交接后提示缺铁，周砚去浅水采海带 2 株后游回营火。下一盏悬挂灯笼 (129,73,161) 缺 8 粒，未投口粮。 |
| 729 | R313 | 从 728 重开，只交 8 铁粒。苏禾从工地箱取 8 粒，砍 1 根橡木原木在 (121,71,158) 用 2 根木棍烧木炭，再用 1 木炭和 1 木棍制 4 支火把，取 1 支与 8 粒铁粒制灯笼，装好第三盏悬挂灯笼 (129,73,161)，余 5 支火把（苏禾 3、周砚 2）；周砚烤并吃 2 份干海带（饥饿 0→90），林川等待口粮，苏禾装灯后等待材料交接。下一盏悬挂灯笼 (133,73,161) 缺 8 粒，未投口粮。 |
| 740 | R314 | 从 729 重开，只交 8 铁粒。周砚用随身 1 支火把与 8 粒铁粒制灯笼，装好第四盏悬挂灯笼 (133,73,161)，余 4 支火把（苏禾 3、周砚 1）；林川续铺屋脊 y=75 云杉木板 10 块至 740，周砚砍 1 棵橡树、烧 2 个木炭并炭染木板，苏禾等待材料交接后等待口粮。下一处为 (135,75,154) 云杉木板，未投口粮。 |
| 756 | R315 | 从 740 无新增投料重开。林川续铺屋脊 y=75 云杉木板 16 块至 756；工人砍倒剩余橡树（7 根原木、3 片树叶）、苏禾烧木炭并炭染木板，周砚又装一炉木炭；周砚采 2 株海带烤好 2 份干海带，苏禾吃下（饥饿 0→90，低满意度计时清除）；每日工资结算欠薪 3900→4550，口粮请求升到面包×5 未投。下一处为 (119,75,156) 云杉木板。 |
| 772 | R316 | 从 756 无新增投料重开。林川取出炉中木炭并炭染木板，随后被周砚邀请到营火旁吃 2 份干海带（饥饿 0→90，低满意度计时清除），又烧一炉木炭；苏禾砍树存料后接手砌筑，铺下屋脊 y=156 云杉木板 16 块至 772；周砚采 2 株海带烤好 2 份干海带、砍倒橡树并烧一炉木炭；口粮请求 面包×3 未投。下一处为 (135,75,156) 云杉木板。 |

490 没有外部补给。494 至 627 的各份快照只继承同一次粗铁交付，无新增投料续跑须加 `--after-lantern`。628 另有一次铁粒交付，631 有两次，分别为 7 粒和 8 粒。632 有三次，累计 23 粒；633 有四次，累计 31 粒；634 有五次，累计 39 粒；663 有六次，累计 47 粒；666、678、694、704、710、719、724 与 726 无新增交付，仍为六次、累计 47 粒；727 有七次，累计 55 粒；728 有八次，累计 63 粒；729 有九次，累计 71 粒；740 有十次，累计 79 粒；756 与 772 无新增交付，仍为十次、累计 79 粒。663、666、678、694、704、710、719、724、726、740、756 与 772 无新增投料续跑须用 `--after-nuggets`。不要混用两条路径。二十九份都未完工，镇库和已付工资为 0，拨款标记为 -1。不能把几条分支相加，也不能把 494 以后的结果写成无补给。

## 复测示例

选择一条独立运行。以每秒 20 刻保存退出，查看新生成的 `report.json`、`restart.log` 和实物。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/490/survival-start/report.json --supply-lantern-iron --start-rate 20 --start-ticks 3800 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/494/survival-start/report.json --after-lantern --start-rate 20 --start-ticks 3400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/511/survival-start/report.json --after-lantern --start-rate 20 --start-ticks 2200 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/561/survival-start/report.json --after-lantern --start-rate 20 --start-ticks 5300 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/584/survival-start/report.json --after-lantern --start-rate 20 --start-ticks 3200 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/612/survival-start/report.json --after-lantern --start-rate 20 --start-ticks 2300 --workers 1
```

核验吃饭时，对**本次新生成的**报告运行 `python3 -B tools/acceptance.py --audit-kelp <报告路径>`。在 509 步副本上建议观察 2300 刻，在 535 步副本上可用 4600 刻。树木、寻路和掉落会影响用时。失败时保留现场，勿改写源回执。

也可以直接复核包内有采食记录的分支。工具以当前报告为起点解析上游路径，换目录后无需编辑报告。例如在项目根目录运行以下命令，511 步应从 494 步复算出采 3、烤 2、吃 2、余 1。

```sh
python3 -B tools/acceptance.py --audit-kelp build/acceptance/charter-v27/511/survival-start/report.json
```

没有海带活动的分支不作为采食样本。恢复时会核对每份后续快照的上游步数、世界路径、上次结果、建镇回执和首次补铁凭据。如果上游丢失或指向另一条分支，请重新取完整的版本文件，勿手改回执。

561 步档来自自然生存。创建这个分支时，测试玩家曾被溺尸击杀、溺水后正常重生。保存时生命值 20、氧气 300、背包为空，三名居民均在。后续仍可能遇到敌对生物，勿把玩家重生计作居民迁出。

584 步副本以 19.856 TPS 续跑 5300 刻，关服读回 3 名居民和 1 个办事台，采食复核为 3 株全部烤熟、2 人吃完。玩家在途中遭溺尸击杀，关服时已重生，背包为空。重开后已核实首炉收取。

612 步副本以 20.198 TPS 续跑 3200 刻。测试玩家多次遭溺尸击杀，保存时生命值约 10.33、氧气 300、背包为空。3 名居民仍在。注意 (125,69,180) 附近有 16 个散落的沙子，不能计入可用库存。第二炉已在后续副本中复核。

627 步副本以 19.316 TPS 续跑 2300 刻。游戏提示另需 1 份铁锭或粗铁，或直接提供 1 盏灯笼，同时请求面包 3 个。工地箱在 (132,69,176)。本轮没有追加交付，最低饥饿值为 9。若要研究缺料停工，可从 627 建立副本。要复现这段有进度的施工，请从 612 开始。

## 复核普通重开的玻璃炉

使用装有 `nbtlib==2.0.4` 的 Python。参数为重开后的报告，三个命令分别验证 535→561、584→612、612→627 的首笔收货及关服炉格。三段重开时炉内分别有 5、0、4 块成品，均须先从原炉收齐 6 块玻璃。

```sh
python3 -B tools/acceptance.py --audit-glass build/acceptance/charter-v27/561/survival-start/report.json
python3 -B tools/acceptance.py --audit-glass build/acceptance/charter-v27/612/survival-start/report.json
python3 -B tools/acceptance.py --audit-glass build/acceptance/charter-v27/627/survival-start/report.json
```

## 核对铁粒交接和实际安装

下列命令先离线复核 628 步共享档，再从 612 步用新副本重跑同一情形。使用 `nbtlib==2.0.4`。627 和 628 是同源的两个独立样本。工地箱 (132,69,176) 收到 7 粒，工人已有 1 粒，合计消耗 8 粒与 1 支火把。施工前后对照 (124,73,166) 的方块，三人和箱内火把从 2 支变为 1 支。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/628/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/612/survival-start/report.json --supply-lantern-nuggets --start-rate 20 --start-ticks 2350 --workers 1
```

628 步无新增投料时仍有缺料阻塞，不能视为自动完工。当前最低饥饿值 9。日志还保留打包所需的工地模拟事件，原始运行日志留在私有验收目录。

## 接续第二笔铁粒交付

已验证从 628 重开后补齐下一盏的 8 粒，工地箱与三名工人合计余 0 粒、0 支火把。关服最低饥饿值 0。未投面包。631 档累计受控补给为 1 份粗铁和 15 铁粒。读取两段独立凭据可分别用上方的 628 审计和下方的 631 审计。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/631/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/628/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 1900 --workers 1
```

## 从零火把复测施工

632 步档承接 631 步缺粮档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 23 铁粒。工人自己烧木炭、制木棍和火把。从 631 复跑用第二条命令，接着 632 继续并允许一次新的按需交付用第三条。只观察时将最后一条的 `--supply-next-lantern` 改为 `--after-nuggets`，缺铁不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/632/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/631/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 3000 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/632/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
```

## 第四盏灯复用余下火把

633 步档承接 632 步缺粮档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 31 铁粒。工人用余下的 3 支火把中的 1 支和 8 粒铁粒制灯笼并安装到 (138,73,166)，余 2 支火把，没有重新烧炭或制棍。下一盏 (128,73,173) 仍缺 8 粒，三人仍缺 5 个面包。从 632 复跑用第二条命令，接着 633 继续并允许一次新的按需交付用第三条。只观察时将最后一条的 `--supply-next-lantern` 改为 `--after-nuggets`，缺铁不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/633/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/632/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/633/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
```

## 第五盏灯等待同伴火把

634 步档承接 633 步缺粮档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 39 铁粒。持 2 支火把的搬运工先烤海带进食，园丁工人等待同伴交接火把而不自烧木炭；搬运工随后把 1 支火把交给同伴，由园丁与 8 粒铁粒制灯笼并安装到 (128,73,173)，余 1 支火把。下一盏 (134,73,173) 仍缺 8 粒，三人仍缺 5 个面包。从 633 复跑用第二条命令，接着 634 继续并允许一次新的按需交付用第三条。只观察时将最后一条的 `--supply-next-lantern` 改为 `--after-nuggets`，缺铁不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/634/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/633/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/634/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
```

## 第六盏灯用尽余下火把并续铺橡木屋架

663 步档承接 634 步缺粮档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 47 铁粒。工人用仅剩的 1 支火把与 8 粒铁粒制灯笼并安装到 (134,73,173)，火把余 0；随后三人取用工地箱内橡木原木续铺屋架，施工进度到 663/1153。口粮请求由 3 上调为 4 个面包，未投口粮。下一段没有新的灯笼请求，从 663 继续只观察时用第二条命令，缺料不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/663/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/663/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺橡木屋架

666 步档承接 663 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。三人取用工地箱橡木原木续铺屋架至 666/1153，园丁砍树、补种橡树并搬运材料回工地箱；搬运工两次采海带，烤熟后园丁在营火旁吃 2 个干海带，饥饿 16→61→100。口粮请求由 4 上调为 5 个面包，关服饥饿值 0、97、56，建造工仍在等口粮。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 666 继续只观察时用下方命令，缺料不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/666/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋架至 678

678 步档承接 666 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。三人先用余下 3 根橡木原木续铺至 667，随后园丁与搬运工砍树、补种橡木并把原木搬运回工地箱，续铺至 678/1153（新增 10 根橡木原木与 2 块圆石；工地箱余 26 块圆石，三人背包与工地箱无橡木原木）。搬运工烤海带，建造工吃 2 个干海带，饥饿 0→45→90；口粮请求为面包×3，未投口粮，关服饥饿值 82、84、43（2400 刻采样 83、85、44）。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 678 继续只观察时用下方命令，缺料不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/678/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋架至 694

694 步档承接 678 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。三人取用工地箱余下圆石与砍伐的橡木原木续铺屋架至 694/1153（新增 16 根橡木原木位于屋脊 y=74，另砍走 16 根原木；工地箱余 26 块圆石，三人背包与工地箱无橡木原木）。搬运工低满意度未满一日，不再采海带，只在箱旁等口粮，也协助砍树搬运；未投口粮，口粮请求为面包×1，关服饥饿值 70、72、31（2400 刻采样 70、72、31）。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 694 继续只观察时用下方命令，缺料不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/694/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋架至 704

704 步档承接 694 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。重载后实体顺序变化，苏禾成为主建造工、林川作为第二建造工协助砍树搬运，周砚砍树搬运并补种 1 株橡树苗；三人取用工地箱余下橡木原木续铺屋脊至 704/1153（新增 10 根橡木原木位于屋脊 y=74，另砍走 10 根原木；工地箱圆石 69 未动，木棍 17→20、橡树苗 6→7，三人背包与工地箱无橡木原木）。搬运工低满意度未满一日，未采海带、未烤海带、未进食；口粮请求由面包×1 上调至 ×4，未投口粮，关服饥饿值 58、59、19（2400 刻采样 58、60、19）。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 704 继续只观察时用下方命令，缺料不推进要保留未通过结果。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/704/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋架至 710

710 步档承接 704 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。苏禾主建造，林川、周砚砍树搬运并补种 1 株橡树苗；三人取用砍伐的橡木原木续铺屋脊至 710/1153（新增 6 根橡木原木位于屋脊 y=74，另砍走 6 根原木；工地箱圆石 69、木棍 20 未动，橡树苗 7→6，三人背包与工地箱无橡木原木）。周砚低满意度未满一日，未采海带、未烤海带、未进食；口粮请求为面包×4，未投口粮，关服饥饿值 45、47、6（2400 刻采样 46、47、7）。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 710 继续只观察时用下方命令，缺料不推进要保留未通过结果。下 16 步（游戏内 711–726）为屋脊 y=74 的橡木原木，首格 (123,74,163)，之后 4 盏悬挂灯笼在 (129,73,157)、(133,73,157)、(129,73,161)、(133,73,161)。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/710/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋架至 719

719 步档承接 710 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。苏禾主建造，林川、周砚砍树搬运并补种 1 株橡树苗；三人取用砍伐的橡木原木续铺屋脊至 719/1153（新增 9 根橡木原木位于屋脊 y=74，另砍走 9 根原木；工地箱圆石 69 未动，木棍 20→26、鸡蛋 7→8、橡树苗 6→9，三人背包与工地箱无橡木原木）。林川砍树拾得苹果自食 1 个（饥饿 37→82、满意度 20→35、低满意度计时清除），周砚低满意度未满一日，未采海带、未烤海带、未进食；口粮请求仅开场 13:27:15 一条面包×4，未投口粮，关服饥饿值 78、35、0（2400 刻采样 78、35、0）。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 719 继续只观察时用下方命令，缺料不推进要保留未通过结果。下 7 步（游戏内 720–726）为屋脊 y=74 的橡木原木：(134,74,163)、(135,74,163)、(136,74,163)、(139,74,163)、(140,74,163)、(141,74,163)、(142,74,163)，之后 4 盏悬挂灯笼在 (129,73,157)、(133,73,157)、(129,73,161)、(133,73,161)。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/719/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋架至 724

724 步档承接 719 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。林川主建造，苏禾、周砚砍树搬运并补种 2 株橡树苗；三人取用砍伐的橡木原木续铺屋脊至 724/1153（新增 5 根橡木原木位于屋脊 y=74，另砍走 5 根原木；工地箱圆石 69、木棍 26 未动，小麦种子 10→13、小麦 0→1、橡树苗 9→7，三人背包与工地箱无橡木原木）。林川饥饿时在工地箱旁等口粮，未采海带、未烤海带、未进食；口粮请求由 13:34:39 面包×3 上调至 13:36:21 面包×5，未投口粮，关服饥饿值 65、22、0（2400 刻采样 66、23、0）。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 724 继续只观察时用下方命令，缺料不推进要保留未通过结果。下 2 步（游戏内 725–726）为屋脊 y=74 的橡木原木：(141,74,163)、(142,74,163)，之后 4 盏悬挂灯笼在 (129,73,157)、(133,73,157)、(129,73,161)、(133,73,161)。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/724/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋脊至 726

726 步档承接 724 步缺粮档，无新增交付，仍为 1 粗铁和 47 铁粒。林川主建造，苏禾、周砚砍树搬运；三人取用砍伐的橡木原木续铺屋脊至 726/1153（新增 2 根橡木原木位于屋脊 y=74：(141,74,163)、(142,74,163)；从 (143,67..70,192) 的橡树砍走 4 根原木；工地箱圆石 69、木棍 26、小麦种子 13、小麦 1 未动，工地箱新增 2 根橡木原木，林川背包新增 1 根橡木原木；另有 1 株自然长成的橡树（(152..156,69..76,175..179)，14 根原木，世界橡树苗 11→10））。林川饥饿时在工地箱旁等口粮，未采海带、未烤海带、未进食；口粮请求为 13:48:21 面包×5，未投口粮，关服饥饿值 53、10、0（2400 刻采样 53、10、0）。下一格为悬挂灯笼 (129,73,157)，工地箱与三人背包无铁粒、火把或灯笼，周砚提示“灯笼缺铁锭或粗铁，请补入工地箱”。本档无新增灯笼或交付，`--audit-nuggets` 不适用；从 726 继续只观察时用下方命令，缺料不推进要保留未通过结果。之后 3 盏悬挂灯笼在 (133,73,157)、(129,73,161)、(133,73,161)，再之后是 y=75 的云杉木板 (125,75,154) 起。

```sh
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/726/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 第一盏悬挂灯笼用存档原木烧炭制火把

727 步档承接 726 步缺粮档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 55 铁粒（报告继承计数 47，本轮新增 8）。周砚用大厅熔炉 (121,71,158) 以 2 根木棍为燃料烧 1 根存档橡木原木制木炭，再用 1 木炭和 1 木棍制 4 支火把，取其中 1 支和 8 粒铁粒制灯笼，于 14:02:24 装好第一盏悬挂灯笼 (129,73,157)，余 3 支火把存入工地箱。施工进度到 727/1153。林川等待材料交接，苏禾收繁种小麦、搭设临时阶梯并砌筑；三人未进食，口粮请求为 14:00:59 面包×5，未投口粮，关服饥饿值 41、0、0。下一盏悬挂灯笼在 (133,73,157)，仍缺 8 粒；工地箱余 3 支火把、木棍 23、橡木原木 1、圆石 69。从 726 复跑用第二条命令，接着 727 继续并允许一次新的按需交付用第三条。只观察时将最后一条的 `--supply-next-lantern` 改为 `--after-nuggets`，缺铁不推进要保留未通过结果。之后 2 盏悬挂灯笼在 (129,73,161)、(133,73,161)，再之后是 y=75 的云杉木板 (125,75,154) 起。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/727/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/726/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/727/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
```

## 第二盏悬挂灯笼直接用随身火把

728 步档承接 727 步档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 63 铁粒（报告继承计数 55，本轮新增 8）。周砚不再烧炭或另制火把，直接用随身余下的 1 支火把和 8 粒铁粒制灯笼，于 14:14:45 装好第二盏悬挂灯笼 (133,73,157)，施工进度到 728/1153，余 2 支火把仍随身携带。林川在 (131,71,161) 等待口粮，苏禾先等待材料交接、14:16:15 起提示“灯笼缺铁锭或粗铁，请补入工地箱”，周砚 14:16:15 起去浅水采海带做口粮，在 (64,60,188)、(64,59,188) 采 2 株海带后于 14:16:40 游回市政厅营火。三人未烤海带、未进食，口粮请求为 14:14:41 面包×5，未投口粮，关服饥饿值 28、0、0。下一盏悬挂灯笼在 (129,73,161)，仍缺 8 粒；箱与三人合计火把 3→2、海带 0→2，其余（圆石 69、木棍 23、橡木原木 1、橡木木板 4、小麦种子 15、小麦 2 等）未变。工地箱 (132,69,176) 本身只有 26 块圆石，火把和海带都在周砚身上。从 727 复跑用第二条命令，接着 728 继续并允许一次新的按需交付用第三条。只观察时将最后一条的 `--supply-next-lantern` 改为 `--after-nuggets`，缺铁不推进要保留未通过结果。之后 1 盏悬挂灯笼在 (133,73,161)，再之后是 y=75 的云杉木板 (125,75,154) 起。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/728/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/727/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/728/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
```

## 第三盏悬挂灯笼由苏禾烧炭制火把

729 步档承接 728 步档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 71 铁粒（报告继承计数 63，本轮新增 8）。苏禾（a831ab73）从工地箱取 8 粒铁粒，砍 1 根橡木原木，用 2 根木棍作燃料在 (121,71,158) 烧木炭，再用 1 木炭和 1 木棍制 4 支火把，取其中 1 支和 8 粒铁粒制灯笼，于 14:28:45 装好第三盏悬挂灯笼 (129,73,161)，施工进度到 729/1153，余 5 支火把（苏禾 3、周砚 2）仍随身携带。周砚（bbc8745f）在营火 (125,71,168) 烤 2 株海带，于 14:28:47 吃下 2 份干海带（饥饿 0→90，低满意度计时清除，心情 35）；林川在 (131,71,161) 等待口粮，苏禾装灯后到 (132,71,173) 等待材料交接，周砚提示“灯笼缺铁锭或粗铁，请补入工地箱”。口粮请求为 14:27:39 面包×5、14:28:17 面包×6，未投口粮，关服饥饿值 16、0、84（2400 刻采样 16、0、85）。下一盏悬挂灯笼在 (133,73,161)，仍缺 8 粒；箱与三人合计木棍 23→20、火把 2→5、海带 2→0，其余（圆石 69、橡木原木 1、橡木木板 4、小麦种子 15、小麦 2 等）未变。工地箱 (132,69,176) 本身仍只有 26 块圆石，火把都在苏禾、周砚身上。从 728 复跑用第二条命令，接着 729 继续并允许一次新的按需交付用第三条。只观察时将最后一条的 `--supply-next-lantern` 改为 `--after-nuggets`，缺铁不推进要保留未通过结果。之后 1 盏悬挂灯笼在 (133,73,161)，再之后是 y=75 的云杉木板 (125,75,154) 起。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/729/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/728/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/729/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺屋脊 y=156 至 772

772 步档承接 756 步档。没有新增交付，仍为 1 粗铁和十次 79 铁粒。施工进度 756→764→770→772/1153，新增 16 块云杉木板 (119,75,156) 至 (134,75,156)，下一处为 (135,75,156) 云杉木板。林川（b5b25650）15:00:40 从大厅熔炉 (121,71,158) 取出 R315 留下的 1 块木炭，去工作台炭染木板，15:00:57 起去砍树，15:01:17 准备烧木炭时被周砚邀请到营火旁，15:01:37–15:01:49 在营火旁等海带烤熟，15:01:49、15:01:57 吃下 2 份干海带（饥饿 0→45→90，余 0，饱食度 35，低满意度计时清除），15:02:05 又装一炉木炭（1 根橡木原木 + 2 根木棍）并于 15:02:15 取出，15:02:17 去工作台炭染木板。苏禾（a831ab73）15:00:27 去砍树，15:00:32–15:00:47 把材料存入工地箱 (132,69,176)，随后接手砌筑（15:00:52 调整屋脊施工站位、15:00:57–15:01:17 砌筑，铺下 756→764 的 8 块云杉木板），15:01:22–15:01:52 搬运/存入材料，15:01:57–15:02:02 回到屋脊，15:02:07–15:02:17 砌筑（764→770→772），关服时身上余 8 块云杉木板。周砚（bbc8745f）15:00:27 去熔炉收取木炭未成，15:00:32–15:00:52 去浅水采海带做口粮，15:00:46、15:00:47 采 2 株海带（limit=2）后游回营火；15:01:18 在 (125,71,168) 烤好 2 份干海带并邀请林川（since=152450、placed=2）；15:01:27 去砍树，砍倒橡树（移除 4 根橡木原木 (172,72,184)、(172,73,184)、(172,74,184)、(172,75,184) 与 1 片橡树叶 (151,76,173)）；15:01:43 装一炉木炭（1 根橡木原木 + 2 根木棍）并于 15:01:53 取出；其余时间多次到工地箱等待口粮，未进食（关服饥饿 47、低满意度计时自 166101 起）。15:00:22 口粮请求 面包×3（林川饥饿 0 需 2、周砚 59 需 1、苏禾 89 需 0），未投口粮；本轮无每日工资结算，欠薪仍为 1750、1750、1050（合计 4550），储蓄 47499、14941、19565 不变。箱与三人合计木棍 13→9（两次烧炭各耗 2 根）、橡木木板 12→0、云杉木板 0→8、橡木原木 1→0、火把 4→4、圆石 69→69 不变；新增箭 1（苏禾）与骨头 1（林川）。3 块木炭（炉存 1 + 15:01:43、15:02:05 各一炉）全部用于 3 批炭染（每批 8 块橡木木板 → 8 块云杉木板），24 块云杉木板中 16 块铺上屋脊、8 块在苏禾身上；砍下的 4 根橡木原木加原有 1 根共 5 根，2 根烧炭、3 根做成 12 块橡木木板，与原有 12 块橡木木板合计 24 块。关服饥饿值 87、77、47（2400 刻采样 87、77、47）。报告 TPS 20.004、恢复 20，2400 刻采样 772/1153、关服审计 772。从 756 复跑用第二条命令，接着 772 继续无新增交付用第三条。之后从 (135,75,156) 起继续 y=156 的云杉木板。

```sh
python3 -B tools/restore_saves.py
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/756/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/772/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 无新增投料续铺云杉屋脊至 756

756 步档承接 740 步档。没有新增交付，仍为 1 粗铁和十次 79 铁粒。林川（b5b25650）续铺屋脊 y=75 云杉木板 16 块：(125,75,155) 至 (134,75,155) 10 块，(135,75,154)、(135,75,155)、(136,75,154)、(136,75,155)、(137,75,154)、(137,75,155) 6 块，施工进度 740→743→745→748→754→755→756/1153（14:51:24 到 756 后不再推进，下一处为 (119,75,156)）。工人砍倒剩余橡树（移除 7 根橡木原木 (155,70..74,177)、(155,73,178)、(155,73,179) 与 3 片橡树叶）；苏禾（a831ab73）14:50:36 在大厅熔炉 (121,71,158) 用 1 根橡木原木和 2 根木棍烧木炭、14:50:46 取出，并在工作台炭染木板；周砚（bbc8745f）14:51:45 又装一炉木炭（关服前未取出）。周砚 14:50:49、14:50:51 采 2 株海带（limit=2），游回市政厅营火，14:51:16 烤好 2 份干海带并邀请苏禾（since=143826、placed=2）；14:51:47 苏禾吃 2 份干海带（饥饿 0→45→90，余 0，饱食度 35，低满意度计时清除）。周砚未进食（关服饥饿 59、低满意度计时自 166101 起），林川未进食（关服饥饿 0、计时自 152450 起）。14:51:52 每日工资结算 0/3 工人领薪，欠薪 3900→4550（林川 1500→1750、苏禾 1500→1750、周砚 900→1050），储蓄 47499、14941、19565 不变，镇库 0、已付工资 0、拨款标记 -1。口粮请求 14:49:54 面包×4、14:50:17 上调为面包×5，未投口粮。箱与三人合计木棍 17→13、橡木木板 0→12、云杉木板 8→0、火把 4→4、橡木原木 1→1、橡树苗 8→8、圆石 69→69 不变；工地箱 (132,69,176) 本身仍只有 26 块圆石，剩余橡木木板在周砚（8 块）与苏禾（4 块）身上，火把在苏禾（3 支）与周砚（1 支）身上。关服饥饿值 0、89、59（2400 刻采样 0、89、60）。报告 TPS 20.002、恢复 20，2400 刻采样 756/1153、关服审计 756。从 740 复跑用第二条命令，接着 756 继续无新增交付用第三条。之后从 (119,75,156) 起继续 y=75 的云杉木板。

```sh
python3 -B tools/restore_saves.py
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/740/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/756/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 第四盏悬挂灯笼装好并续铺云杉屋脊至 740

740 步档承接 729 步档。仅在请求后交付 8 枚铁粒，累计 1 粗铁和 79 铁粒（报告继承计数 71，本轮新增 8）。周砚（bbc8745f）从工地箱取 8 粒铁粒，用随身 1 支火把和 8 粒铁粒制灯笼，于 14:39:35 装好第四盏悬挂灯笼 (133,73,161)，施工进度到 730/1153，余 4 支火把（苏禾 3、周砚 1）仍随身携带。随后林川（b5b25650）续铺屋脊 y=75 的云杉木板 10 块：(125,75,154) 至 (134,75,154)，进度到 740/1153；周砚砍 1 棵橡树（消失 4 根橡木原木与 20 片树叶），分两批在 (121,71,158) 各用 1 根橡木原木和 2 根木棍烧 2 个木炭（14:40:13 loaded、14:40:23 collected；14:40:49 loaded、14:40:59 collected），并在工作台炭染木板、存入工地箱；苏禾先等待材料交接，后等待口粮，林川在屋顶施工。三人未进食，口粮请求为 14:39:20 面包×4，未投口粮，关服饥饿值 4、0、72（2400 刻采样 4、0、72）。下一处为 (135,75,154) 云杉木板，不再需要铁粒；箱与三人合计木棍 20→17、橡木木板 4→0、云杉木板 2→8、火把 5→4、橡树苗 7→8，其余（圆石 69、橡木原木 1、小麦种子 15、小麦 2 等）未变。工地箱 (132,69,176) 本身只有 26 块圆石，云杉木板都在林川身上（8 块），火把在苏禾、周砚身上。从 729 复跑用第二条命令，接着 740 继续无新增交付用第三条。之后从 (135,75,154) 起继续 y=75 的云杉木板。

```sh
python3 -B tools/acceptance.py --audit-nuggets build/acceptance/charter-v27/740/survival-start/report.json
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/729/survival-start/report.json --supply-next-lantern --start-rate 20 --start-ticks 2400 --workers 1
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/740/survival-start/report.json --after-nuggets --start-rate 20 --start-ticks 2400 --workers 1
```

## 631 步餐前和餐后对照

保留原 631 步缺粮档。另有一份已补给的餐后对照，单独恢复到 `build/acceptance/631-fed/survival-start/`。安装 `nbtlib==2.0.4` 后运行以下命令。第一条只恢复和核对，第二条从餐前档复制并独立实测。

```sh
python3 -B tools/restore_meals.py
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/631/survival-start/report.json --check-hall-meals --start-rate 20 --start-ticks 1580 --workers 1
```

| 样本 | 三人饥饿值 | 面包交付 | 低满意度计时 |
|---|---|---|---|
| 631 | 56、0、15 | 0 | 三人均已开始 |
| 631-fed | 84、75、84 | 5 个，均已食用 | 三人均已清除 |

两份都曾补过 1 粗铁、15 铁粒，欠薪仍为 3250。餐后对照用于核查工地箱、存档和账目，不能作为 `--continue-start` 的无补给源。原 631 档不变。请在自己的临时目录使用副本。

`charter-v27-631-fed.tar.xz` 的 SHA-256 为 `c2c8615bc6c70ac5cf0607bc56459d05245bd2051f3790907e672af7164d59dc`。

## 归档内容

`charter-v27-631.tar.xz` 的 SHA-256 为 `55540178532444f60100ba260f2044f28aa36ca93959af07805a5141b9a221ca`。

`charter-v27-628.tar.xz` 的 SHA-256 为 `ec92c153e666146c723c580ffcb0d5fcb0e62b30306d7ebb6c63bb94ce6d9f43`。

`charter-v27-627.tar.xz` 的 SHA-256 为 `713e44e1f587e857d43b098751a642fa3f75edbe609aa91331895dd0c9e70aba`。

`charter-v27-612.tar.xz` 的 SHA-256 为 `ae40a69a200a71c088f5f1f73e0610b7d8f3e2ba44eb6f1ac821c293c84c06c8`。

`charter-v27-584.tar.xz` 的 SHA-256 为 `bdbcfb1b26f1e49882d8608c70a262fd1ef55cdc435750ef699493376bc747f8`。

新增文件 `charter-v27-561.tar.xz` 的 SHA-256 为 `6a46b043b7b76421d7af60171bb80f57513c63f6b16cd4eff858c1bea6133124`，可与下方基础包一起恢复。

`charter-v27.tar.xz` 的 SHA-256 为 `cb744c30a80900c1ea38e3dae34e0e539bda6a790b9081ee5e434295268330ea`。归档包含关服后的世界数据、创镇与验收回执、报告和关键事件摘录。报告中的云端路径已改为相对引用。490 的上一段 489 未打包，历史报告只作为续档入口。未包含旧备份、会话锁、账号配置、启动参数、完整客户端日志、游戏资源或模组二进制。新增快照时另建版本文件，写明来源提交和真实投料，并验证可从干净检出恢复。

`charter-v27-632.tar.xz` 的 SHA-256 为 `66a462a868f1e304b4eec8f6a05be029611278f47a13e386da44fe853a9e1db8`。

`charter-v27-633.tar.xz` 的 SHA-256 为 `3f1f18819526c6a6e0ae753670519c6ec306e03e5d6824fda9e3943895baa823`。

`charter-v27-634.tar.xz` 的 SHA-256 为 `e18cfcfb1a91483832c6a4da82fddaf598925449cbc502b7b4d845383c5b6051`。

`charter-v27-663.tar.xz` 的 SHA-256 为 `99cdaa28be108eb265e3164c29bc80853a699474aa792bb711429ac8070fb4ea`。

`charter-v27-666.tar.xz` 的 SHA-256 为 `51e67b318b42ccd89ef45247edb931dc39203738b1761f7ce0e146eef147f7ed`。

`charter-v27-678.tar.xz` 的 SHA-256 为 `b53771dbc3b595a84ff295d636358c6f9305a117f12e1ee9c2601e2459bfbddf`。

`charter-v27-704.tar.xz` 的 SHA-256 为 `fc4f96f4a033636847ccee81bbcca83cd057b71094274923cc38af9cd1508868`。

`charter-v27-710.tar.xz` 的 SHA-256 为 `1b4d16ea340a72ae934b749de785e6b24b89bad63733e501e0ecd9c1afece284`。

`charter-v27-719.tar.xz` 的 SHA-256 为 `615fa02121ba75b81b743fb142bd747d6f0495f12a559c8fc46ca2e271335b33`。

`charter-v27-724.tar.xz` 的 SHA-256 为 `f4dcbec810d7304ba906d036656d7f77155e5111d3d3087b18e8f8c9c196cf2b`。

`charter-v27-726.tar.xz` 的 SHA-256 为 `efdcf2eaaf5bf3bba0944f7bed6ec6e72a13a068928c8be2b2cac27a65292904`。

`charter-v27-727.tar.xz` 的 SHA-256 为 `c5bae6f745e8f40496588deb16114d7acf9a2ef2b60a5c82bafa0db9c4b5f5ef`。

`charter-v27-728.tar.xz` 的 SHA-256 为 `b0f759336c5400ae8b49d88e2a5445866d6cdc55a8b06297cbbb6f8f36f7dfc4`。

`charter-v27-729.tar.xz` 的 SHA-256 为 `ade170b43058973f101e02087ceebabe5ea88dfe200b4dcbf2bbc223db375e9a`。

`charter-v27-740.tar.xz` 的 SHA-256 为 `ba14ebcb9b2910e506aa59a71da0b320717357e33cfcc33512acf08a21cc74df`。

`charter-v27-756.tar.xz` 的 SHA-256 为 `ba18f8861d5ae30d2bc59d82964868792d24ea6b2005f9c937d85f2e974d3cd6`。

`charter-v27-772.tar.xz` 的 SHA-256 为 `203e32770989a047004353c559f7e0cbd0d8e9350595ee78688b8ad0dd5b8b0a`。

## 追加协作存档

`tools/pack_save.py` 只处理本目录已收录的补铁线继续运行后产生的独立成功报告，需要 `nbtlib==2.0.4`。先确认游戏已关闭。把下方的 `<批次>` 换成验收工具输出的目录名。

```sh
python3 -B tools/pack_save.py build/acceptance/<批次>/survival-start/report.json
```

1. 工具核对上游的已发布存档和回执、原来的 1 份粗铁和后续铁粒回执（如有）、关服数据、离线测试玩家及 3 人账目，输出 `build/charter-v27-<关服步数>.tar.xz` 和 SHA-256。它不会推送或覆盖不同内容的同名文件。检查包中只有该隔离世界、必要回执、便携报告和模拟事件摘录。不要加入个人世界、原始日志或账号文件。
2. 确认目标步数尚未登记，把新包复制到本目录，在 `tools/restore_saves.py` 的 `ADDITIONS` 增加步数和摘要，并在表中记下父档、运行时代码提交及本次新增供给。已发布包保持原样。
3. 从干净检出恢复并执行 `python3 -B tools/test_restore_saves.py`，分别复制两份，核对上游凭据、实际工步和副本隔离。每个 agent 在独立目录运行 `--continue-start`，不直接打开共享源档。需要交换进度时再提交新的关服快照。

## 632 步分批送餐对照

R298 分批送餐后的独立关服副本在 `测试存档/charter-v27-632-fed.tar.xz`，SHA-256 为 `910f1789ae4fc986d598a4c837534e37b7aae296a2d5d04e165bdb5bf7f865ba`。安装 `nbtlib==2.0.4`，在仓库根目录执行下列命令。

```sh
python3 -B tools/restore_meals.py --step 632
python3 -B tools/acceptance.py --continue-start build/acceptance/charter-v27/632/survival-start/report.json --split-hall-meals --start-rate 20 --start-ticks 1300 --workers 1
```

第一条恢复餐后对照至 `build/acceptance/632-fed/survival-start/`，只作终态核对。第二条从未供餐的 632 原档复制并重新交付。原档三人饱食度 40、0、0。按真实请求分别交 1 和 4 个面包，再次重开后关服饱食度为 71、78、76，箱中无面包。两份档的累计建材补给都为 1 粗铁和 23 铁粒，余 3 支火把。旧命令不带 `--step` 时仍恢复 631-fed。请勿把两份餐后对照用作施工源档。
