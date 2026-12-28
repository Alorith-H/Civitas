"""Town services. Preserve every till, crop bed, sapling, police lane and storage rank."""
from draw import build, rect, span

KINDS = {"town_hall", "police_station", "warehouse", "market", "farm", "lumber_camp", "mine"}


def draw(g):
    g.survey()
    for (x, z, y), m in list(g.v.items()):
        if m == "torch" and g.at(x, z, y-1) not in ("barrel", "chest"):
            g.put(x, z, y, "lantern")
    return globals()[g.k](g)


def town_hall(g):
    t = g.t
    for (x, z, y), m in list(g.v.items()):
        if m.endswith("_fence"):
            g.put(x, z, y, "glass" if z < 10 else None)
    g.frame(7, 17, 1, 9, bays=3)
    g.pad(7, 17, 3, 3, 4, g.post)
    g.pad(7, 17, 7, 7, 4, g.post)
    for x in (10, 14):
        for z in (3, 7):
            g.lamp(x, z)
    g.roof(6, 18, 0, 10, 5, g.pick("hip", "half", "gable", "gable"), slope=2 if t <= 2 else 1)
    for x in (1, 20):
        g.rim(x, x+3, 3, 9, 4, g.post)
        g.roof(x-1, x+4, 2, 10, 5, "hip" if t == 1 else "gable", tile="spruce_planks")
    g.flue(1, 4, 2, 7+t//2)
    g.flue(7, 4, 2, 8+t//2)
    g.pad(11, 13, 10, 20, 0, g.stone)
    if t >= 2:
        # Timber gallery above the public petition steps, flanked by the two offices.
        g.roof(8, 16, 9, 12, 5, slope=2)
        for x in (9, 15):
            g.post_at(x, 12, 3, 4, g.post)
            g.lamp(x, 11)
        for z in (3, 7):
            for x in (6, 18):
                g.post_at(x, z, 0, 3, g.stone)
                g.put(x, z, 4, g.cap)
    if t >= 3:
        g.roof(6, 18, 2, 8, 7, axis="x", tile="dark_oak_planks")
        for x in (2, 22):
            g.turret(x, 5, 7, 1)
        g.put(12, 10, 7, "red_wool")
        g.put(12, 10, 8, "yellow_wool")
    if t == 4:
        # Square bell cote above the council chamber with a slender stone finial.
        g.turret(12, 5, 11, 2, "bricks")
        for z in (4, 8):
            g.pad(4, 7, z, z, 4, g.post)
            g.pad(17, 20, z, z, 4, g.post)
        for x in (4, 17):
            g.roof(x, x+3, 4, 8, 5, "hip")
    return "市政厅。主厅受理提案，两翼分别存放文书和工料，前庭留出演说与集会的中轴。"


def police_station(g):
    t = g.t
    g.wall = g.pick("cobblestone", "stone_bricks", "white_terracotta", "calcite")
    g.frame(2, 14, 0, 7)
    g.roof(1, 15, 0, 8, 5, "hip" if t == 1 else "half", "x", slope=2 if t == 1 else 1)
    for x in (7, 9):
        g.put(x, 8, 4, g.post)
    g.pad(7, 9, 8, 9, 0, g.stone)
    g.pad(7, 9, 8, 8, 4, g.post)
    g.put(8, 8, 4, "blue_wool")
    if t >= 2:
        g.roof(5, 11, 5, 8, 6, tile="dark_oak_planks")
        for x in (1, 15):
            for z in (2, 5):
                g.post_at(x, z, 0, 3, g.stone)
                g.put(x, z, 4, g.cap)
    if t >= 3:
        g.turret(3, 2, 7, 2)
        for x in (7, 9):
            g.put(x, 8, 7, "blue_wool")
    if t == 4:
        g.turret(13, 2, 7, 2)
        g.roof(5, 11, 0, 4, 7, tile="bricks")
        g.put(8, 8, 8, "yellow_terracotta")
    return "城镇警局。蓝白门楣标识值班厅，登记席、两只物证箱及巡逻通道各自独立。"


def warehouse(g):
    # Leave the full three-block main freight gate and the covered loading bay clear.
    t = g.t
    for x in (0, 14):
        for z in (1, 5, 9, 13):
            g.put(x, z, 4, g.post)
    g.rim(0, 14, 1, 13, 4, g.post)
    g.pad(15, 20, 7, 7, 4, g.post)
    g.pad(20, 20, 8, 14, 4, g.post)
    g.pad(0, 14, 14, 15, 4, g.wood)
    g.pad(9, 11, 15, 16, 0, g.stone)
    if t == 1:
        g.roof(0, 14, 0, 14, 5, "hip", "x", slope=2)
    elif t == 2:
        for z in (0, 7):
            g.roof(0, 14, z, z+7, 5, "gable", "x")
    else:
        for x in (0, 5, 10):
            g.roof(x, 4+x, 0, 14, 5 if x != 5 else 7, "gable", tile=g.tile if x != 5 else "dark_oak_planks")
        g.rim(5, 9, 0, 14, 5, g.post)
        g.rim(5, 9, 0, 14, 6, g.window)
    g.roof(14, 20, 6, 14, 5, "hip" if t < 3 else "gable", tile="spruce_planks")
    if t >= 2:
        g.roof(5, 9, 12, 15, 5)
        for x in (5, 9):
            g.put(x, 15, 4, g.cap)
    if t == 4:
        # Cantilevered hoist above the open loading door.
        g.pad(7, 7, 12, 16, 8, g.post)
        g.post_at(7, 16, 5, 7, "chain")
        g.turret(17, 9, 8, 1)
    return "城镇仓库。成排货架间保留运货巷，东侧账台独立收发，货车可从宽门装卸。"


def market(g):
    t = g.t
    for a in (2, 14):
        g.frame(a, a+4, 1, 7, bays=2)
        g.roof(a-1, a+5, 0, 8, 5, "hip" if t == 1 else "gable", slope=2 if t == 1 else 1)
    # The main exchange is open to a paved street. Four stalls have textile flys.
    g.pad(9, 11, 7, 18, 0, g.stone)
    g.pad(7, 13, 1, 1, 4, g.post)
    g.roof(6, 14, 0, 8, 5 if t < 3 else 6, "half" if t <= 2 else "gable", slope=2 if t == 1 else 1)
    for x in (7, 13):
        for z in (1, 7):
            g.post_at(x, z, 4, 5 if t >= 3 else 4)
    for a, n, colour in ((2, 10, "red"), (14, 10, "blue"), (2, 15, "yellow"), (14, 15, "green")):
        for x in span(a, a+4):
            m = "white_wool" if (x-a)%2 or t == 1 else colour+"_wool"
            for z in span(n, n+3):
                g.put(x, z, 4, m if t < 2 or z in (n, n+3) else g.post)
                if t >= 2 and z in (n+1, n+2):
                    g.put(x, z, 5, m)
        if t >= 3:
            for x in (a, a+4):
                g.put(x, n+3, 5, g.cap)
        if t == 4:
            g.pad(a-1, a+5, n+3, n+3, 4, colour+"_wool")
    if t >= 3:
        g.roof(8, 12, 6, 9, 6, tile="spruce_planks")
    if t == 4:
        g.turret(10, 3, 10, 1, "bricks")
    return "集市。四座布篷摊位分列石街两旁，中央开敞交易厅连通两侧存货间。"


def farm(g):
    t = g.t
    g.frame(1, 8, 7, 15, bays=3)
    g.roof(0, 9, 6, 16, 5, g.pick("hip", "half", "gable", "gable"), slope=2 if t < 3 else 1)
    g.flue(1, 13, 2, 7 + t//2)
    g.pad(4, 4, 16, 18, 0, "oak_planks")
    g.roof(0, 8, 0, 5, 4, "hip" if t == 1 else "gable", "x", tile="spruce_planks")
    if t >= 2:
        g.roof(2, 6, 13, 17, 5)
        for x in (2, 6):
            g.put(x, 16, 4, g.post)
    if t >= 3:
        g.roof(0, 5, 8, 12, 6, axis="x", tile="dark_oak_planks")
        for x in (1, 7):
            g.pad(x, x, 1, 4, 4, g.post)
    if t == 4:
        g.turret(4, 2, 6, 1, "bricks")
    return "农庄。收获后沿田埂送到谷棚，双门农舍分隔起居与田间作业，农田保持露天。"


def lumber_camp(g):
    t = g.t
    g.post = "spruce_log"
    g.frame(3, 8, 11, 18, bays=3)
    g.roof(2, 9, 10, 19, 5, "hip" if t == 1 else "gable", slope=2 if t == 1 else 1)
    g.pad(10, 10, 11, 22, 0, "oak_planks")
    g.pad(6, 6, 19, 20, 0, "oak_planks")
    for z in (11, 15, 19):
        g.pad(12, 17, z, z, 4, g.post)
    g.roof(11, 18, 10, 19, 5, "hip" if t < 2 else "half", "x", tile="spruce_planks", slope=2 if t < 3 else 1)
    if t >= 2:
        g.roof(4, 8, 16, 19, 5)
        g.pad(13, 16, 20, 20, 3, "dark_oak_slab")
        g.pad(13, 16, 19, 19, 3, g.post)
    if t >= 3:
        g.roof(12, 18, 12, 18, 6)
        g.post_at(17, 17, 0, 6)
        g.pad(17, 19, 17, 17, 6, g.post)
        g.post_at(19, 17, 4, 5, "chain")
    if t == 4:
        g.roof(2, 9, 11, 15, 6, axis="x", tile="dark_oak_planks")
        g.pad(12, 17, 20, 20, 4, g.wood)
        g.pad(12, 17, 21, 21, 4, g.trim)
    return "伐木营地。林地与晾木棚之间留出整条拖运道，木工在前屋登记原木。"


def mine(g):
    t = g.t
    # Ventilated smelting shelter and an open hoist over the guarded shaft.
    g.pad(7, 7, 10, 14, 0, g.stone)
    g.pad(10, 14, 2, 2, 4, g.post)
    g.pad(14, 14, 2, 10, 4, g.post)
    g.roof(9, 14, 1, 11, 5, "half" if t < 2 else "gable")
    g.flue(13, 2, 3, 7+t//2)
    h = 4+t
    for x in (2, 8):
        for z in (2, 8):
            g.post_at(x, z, 2, h)
            if t >= 2:
                g.put(x, z, 2, g.stone)
    g.rim(2, 8, 2, 8, h, g.post)
    g.pad(2, 8, 5, 5, h+1, g.post)
    g.post_at(5, 5, 2, h, "chain")
    if t >= 2:
        g.roof(1, 9, 1, 9, h+1, "hip" if t == 2 else "gable", "x", slope=2)
    if t >= 3:
        for z in (2, 8):
            for x in (3, 7):
                g.put(x, z, h-1, g.cap)
    if t == 4:
        g.turret(5, 5, h+3, 1)
    return "矿场。木绞架跨在防护井口上方，炉棚与工具台靠东布置，中央留出矿料通道。"


if __name__ == "__main__":
    build(draw, KINDS)
