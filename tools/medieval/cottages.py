"""Three regional cottages and the yard of the master builder."""
from draw import build, span

KINDS = {"house_birch", "house_spruce", "house_stone", "builder_hut"}


def porch(g, a, b, back, front):
    for x in (a, b):
        g.put(x, front, 0, g.stone)
        g.post_at(x, front, 1, 3)
        g.put(x, front, 4, g.cap)
    if g.t == 1:
        g.pad(a, b, back, front, 4, g.wood)
    else:
        g.roof(a, b, back, front, 4)
    if g.t >= 3:
        for x in (a+1, b-1):
            g.lamp(x, front)


def draw(g):
    g.survey()
    t = g.t
    if g.k == "house_birch":
        g.post = "birch_log" if t < 3 else "stripped_birch_log"
        g.wall = g.pick("birch_planks", "oak_planks", "white_terracotta", "calcite")
        g.frame(5, 16, 5, 13)
        g.roof(4, 17, 4, 14, 5, g.pick("hip", "half", "gable", "gable"), "x", slope=2 if t <= 2 else 1)
        g.flue(16, 12, 2, 8+t//2)
        # The west pergola shelters the side garden and never crosses the street.
        g.pad(1, 5, 6, 6, 4, g.post)
        g.pad(1, 5, 13, 13, 4, g.post)
        g.pad(1, 1, 6, 13, 4, g.post)
        if t >= 2:
            for z in (7, 9, 11, 13):
                g.pad(1, 4, z, z, 4, "oak_slab")
            g.roof(6, 12, 10, 14, 6)
        if t >= 3:
            g.roof(10, 14, 4, 7, 6, tile="dark_oak_planks")
            for z in (6, 10, 13):
                g.pad(1, 3, z, z, 5, "flowering_azalea_leaves")
        if t == 4:
            g.roof(5, 9, 4, 7, 6, tile="dark_oak_planks")
            porch(g, 7, 11, 14, 15)
        return "桦木花廊住宅。西侧木架留给花木，前厅通向并列的两处寝位。"
    if g.k == "house_spruce":
        g.post = "spruce_log"
        g.wall = g.pick("spruce_planks", "stripped_spruce_log", "oak_planks", "white_terracotta")
        g.frame(5, 15, 3, 13)
        g.roof(4, 16, 2, 14, 5, "half" if t < 2 else "gable", slope=2 if t == 1 else 1)
        g.flue(15, 12, 2, 8+t//2)
        g.pad(5, 15, 14, 15, 4, g.wood)
        if t >= 2:
            g.roof(7, 13, 12, 16, 4)
        if t >= 3:
            g.roof(4, 10, 4, 10, 6, axis="x", tile="dark_oak_planks")
        if t == 4:
            g.roof(10, 16, 4, 10, 6, axis="x", tile="dark_oak_planks")
            for z in (2, 14):
                g.put(10, z, 13, "spruce_fence")
        return "云杉山屋。陡坡屋顶下保留长坐凳，深门廊挡雪，侧墙收纳书架。"
    if g.k == "house_stone":
        g.wall = g.pick("cobblestone", "stone_bricks", "andesite", "calcite")
        g.frame(4, 14, 5, 13)
        g.roof(3, 15, 4, 14, 5, g.pick("hip", "half", "gable", "gable"), slope=2 if t < 3 else 1)
        g.rim(14, 18, 9, 13, 4, g.stone)
        g.roof(13, 19, 8, 14, 5, "hip" if t < 3 else "gable", "x", tile="spruce_planks")
        g.flue(14, 8, 2, 8+t//2)
        porch(g, 7, 11, 14, 15)
        if t >= 2:
            for z in (5, 9, 13):
                g.post_at(3, z, 0, 3, g.stone)
                g.put(3, z, 4, g.cap)
        if t >= 3:
            g.roof(6, 12, 10, 14, 6, tile="dark_oak_planks")
        if t == 4:
            g.turret(17, 11, 8, 2, "deepslate_tiles")
        return "石砌侧厅住宅。主卧外伸出带书架的小厅，石墩支承西墙与入户檐。"
    return yard(g)


def yard(g):
    t = g.t
    style = g.path.parts[1] if g.path.parts[0] == "styles" else "local"
    guild = "traditional" in g.path.parts
    if style == "nordic":
        g.post, g.wall = "spruce_log", "stripped_spruce_log"
    elif style == "colonial":
        g.wall = "white_terracotta"
    elif style == "medieval_oak":
        g.post, g.wall = "oak_log", "stripped_oak_log" if t < 3 else "calcite"
    g.frame(4, 12, 5, 12, bays=3)
    for z in (7, 10):
        g.lamp(8, z)
    g.pad(8, 8, 5, 12, 4, g.post)
    # Main hall and covered stock racks. The side opening faces the cart lane.
    if style == "nordic":
        g.roof(3, 13, 4, 13, 5, "gable")
        for z in (4, 13):
            g.post_at(8, z, 10, 11, g.post)
    elif style == "colonial":
        g.roof(3, 13, 4, 13, 5, "hip", slope=2 if t < 3 else 1)
        for x in (4, 12):
            g.post_at(x, 14, 0, 4)
        g.pad(4, 12, 14, 14, 4, g.post)
    elif style == "medieval_oak":
        g.roof(3, 13, 4, 8, 5, axis="x")
        g.roof(3, 13, 8, 13, 5, axis="x")
    else:
        g.roof(3, 13, 4, 13, 5, g.pick("hip", "half", "gable", "gable"), slope=2 if t <= 2 else 1)
    for z in (6, 12):
        g.post_at(17, z, 1, 4)
        g.pad(12, 17, z, z, 4, g.post)
    if t == 1:
        g.pad(13, 17, 6, 12, 4, "spruce_planks")
    else:
        g.roof(12, 18, 5, 13, 5, "hip" if t == 2 else "gable", "x", tile="spruce_planks")
        g.lamp(15, 12)
    if guild:
        g.roof(5, 11, 10, 14, 6)
        g.put(8, 14, 7, g.inlay)
        for x in (6, 10):
            g.post_at(x, 14, 4, 5)
    elif t >= 2:
        porch(g, 6, 10, 13, 14)
    if t >= 3:
        # A short lifting beam projects over the timber stack, away from entry.
        g.post_at(2, 8, 2, 6)
        g.pad(1, 5, 8, 8, 6, g.post)
        g.post_at(1, 8, 4, 5, "chain")
        g.roof(4, 10, 4, 8, 6, tile="dark_oak_planks")
    if t == 4:
        g.turret(15, 9, 8, 1)
        g.roof(6, 10, 10, 13, 7, tile="bricks")
    return "建筑工小屋。主厅安放切石机、铁砧与砂轮，东侧料棚向搬运通道敞开。"


if __name__ == "__main__":
    build(draw, KINDS)
