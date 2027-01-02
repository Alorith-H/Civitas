# R361 第一笔面包交易后

隔离 NEW，Minecraft Java 1.21.1、NeoForge 21.1.236、Java 21。只用固定离线玩家 Dev，UUID 末位 1。独立受控世界，仓库、初始播种的农场、面包房、市场为一级前置。原始库存为空，农民由一名建筑工自动转岗。临时加速作物随机刻，恢复默认值后完成首批烘焙。上架后控制买家饥饿值，实际购买与进食。无手工填仓、无玩家补粮。

从仓库根目录执行，解压到独立目录，已有目录时停止。请仅操作副本。

```sh
(cd 测试存档/R361 && sha256sum -c SHA256SUMS) &&
mkdir -p build/acceptance &&
mkdir build/acceptance/chain-r361 &&
python3 -m zipfile -e 测试存档/R361/farm-chain.zip build/acceptance/chain-r361
```

`saves/LumberAi-e4b4673f-07bc-406a-a8da-c8de6f47575c` 为第一笔交易后关服快照。`farm-meal.txt` 记录世界、订单和双方账目，`result-*.txt` 是单段验收回执。其中 restart fixture ready 来自复用的交易脚本，本档未进行客户端重开验收。压缩包已排除会话锁、旧备份和启动参数。

关服时，仓库小麦 13，农桶小麦 14、种子 36，农民背包小麦 9、种子 32。市场 6 元，买家存款 43279 元、饥饿值 60，搬运工背包为空。继续模拟会产生后续收成和交易。此档不用于证明普通生存建设或迁入。完整复现请另跑 `python3 -B tools/acceptance.py --case farm-chain --workers 1`。
