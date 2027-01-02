# 口粮恢复后首名居民入住

R361 世界的独立分支，隔离 NEW、Java 21、Minecraft 1.21.1、NeoForge 21.1.236。沿用原离线测试玩家、世界名和居民 UUID。**切勿与 R361 解压到同一目录**。在仓库根执行下列命令，目录已存在时停止。

```sh
(cd 测试存档/R362 && sha256sum -c SHA256SUMS) &&
mkdir -p build/acceptance &&
mkdir build/acceptance/arrival-r362 &&
python3 -m zipfile -e 测试存档/R362/arrival.zip build/acceptance/arrival-r362
```

只预置五座一级住宅。原生产链补到六份口粮后，第四人迁入并入住，职业搬运工。等待期目标 60 TPS，迁入后恢复 20 TPS 观察 100 tick。压缩包包含关服世界、原购买账和本次回执。未复测四人档重开。若要重现迁入过程，运行 tools/验收.md 中的 farm-arrival，从三人档新副本开始。
