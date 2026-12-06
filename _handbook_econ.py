from pathlib import Path

hb = Path("开发手册.md")
t = hb.read_text(encoding="utf-8").replace("\r\n", "\n")

# Insert economy section before known limitations if not present
if "真实经济" not in t:
    section = """
## 14. 真实经济、合住与多样住宅

流通单位仍是元（五种钞票）。开局城镇金库注入约 50 万启动资金用于发工资；市民迁入时随机获得 5000–50000 元启动资金（不从金库扣除）。

职业日薪大致按国内量级配置（农民约 120、搬运 150、伐木 180、矿工 220、建筑 250、商人 200），每天从金库扣真实钞票记入存款。市场基础价贴近日常物价，并随库存浮动。

住宅不再“一人一屋”：
- 双人风格宅：橡木 / 白桦 / 云杉 / 石砖四种外观，各住 2 人；
- 四人宅：更大占地，住 4 人；
- 旅馆：开局自带，可住多人，按晚付费（市长 `/civitas innrate` 或总览按钮可调）。

亲属 / 朋友 / 同事会优先合住。新建住宅按占地格数 × 地价（默认 80 元/格）向住户收取地价，款项进入城镇金库。付不起地价的人住旅馆。

市民优先去市场花钱买食物；只有存款极低时才领仓库救济粮。

住宅升级：有业主、向往度高、扣除饮食备用金后仍有余钱时，会自费把建材买进仓库并开工升级。2 级更精致，3 级偏现代（石英、海晶灯等）。高等级住宅会提高周围住户的向往度，带动他们也想改善居住。

规划会轮换不同住宅风格，避免整镇千篇一律。

"""
    if "## 13. 已知限制" in t:
        t = t.replace("## 13. 已知限制", section + "## 13. 已知限制", 1)
    else:
        t += "\n" + section
    with hb.open("w", encoding="utf-8", newline="\n") as f:
        f.write(t)
    print("handbook section")
else:
    print("handbook already")

rp = Path("README.md")
rt = rp.read_text(encoding="utf-8").replace("\r\n", "\n")
if "多风格住宅" not in rt:
    rt = rt.replace(
        "- 奠基后中心有石砖广场、水井、长椅、野花与路灯；农田有稻草人、市场/仓库有货箱、住宅有门口花盆；建筑大门到中心有土径。改完蓝图后用 `/civitas relayout` 重建。",
        "- 开局有多风格双人宅、四人宅与旅馆；买地入金库、旅馆房价可调；高等级住宅会带动邻居向往升级。改完蓝图后用 `/civitas relayout` 重建。",
        1,
    )
    with rp.open("w", encoding="utf-8", newline="\n") as f:
        f.write(rt)
    print("readme tip")
