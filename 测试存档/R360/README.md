# R360 领粮后重开检查点

Minecraft Java 1.21.1、NeoForge 21.1.236、Java 21，隔离 NEW，固定离线玩家 Dev（UUID 末位 1）。受控装饰森林平地，空仓库预设，无市场，居民起始饥饿、预算分配、位置和法令受控。此档已完成一次苹果救济并重开退出，不能替代正常建城、种植或 R349 仓库档。与上级目录的建厅归档分开使用。

从仓库根目录校验并解压到新目录。只在测试环境使用副本，不覆盖其他世界。

```sh
(cd 测试存档/R360 && sha256sum -c SHA256SUMS) &&
mkdir -p build/acceptance &&
mkdir build/acceptance/relief-r360 &&
python3 -m zipfile -e 测试存档/R360/warehouse-meal.zip build/acceptance/relief-r360
```

解压目录包含 saves 下的 LumberAi-a2d5b1af-030b-41d6-9cdc-a274457249b0 世界、两份 result 回执和 relief 身份账。身份账依次为城镇、仓库、用餐者、预算对照居民、两人存款合计、用餐者饥饿值。恢复后仓库苹果 0，用餐者 3 元，关服饥饿值 54，持续模拟每 200 个有效 tick 正常扣减。已排除会话锁与旧备份，不包含启动参数或账号凭据。

完整复现请从仓库根目录运行 `python3 -B tools/acceptance.py --case farm-relief --workers 1`。它会另建新世界，独立执行采集、入仓、领取、退回、救济、保存和重开。详见 tools/验收.md 的 R360 小节。
