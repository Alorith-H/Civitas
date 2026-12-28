"""Street cottages, lodging and the bakehouse. All sleeping rooms stay at street level."""
from draw import build, span

KINDS = {"house", "house_double", "house_family", "inn", "bakery"}


def draw(g):
    t = g.t
    g.survey()
    # Retain beds, ovens, storage and the width of every interior doorway.
    for (x, z, y), m in list(g.v.items()):
        if m == "torch":
            g.put(x, z, y, "lantern")
        if y == 0 and m.endswith("_planks"):
            g.put(x, z, y, g.wood)
        if y == 3 and m.endswith("_log") and g.at(x, z, 1).endswith("_log"):
            g.put(x, z, y, g.post)
    if g.k in {"house_double", "house_family"}:
        g.pad(g.w//2, g.w//2, g.d-2, g.d-1, 0, g.stone)
        for x in span(1, g.w-2):
            g.put(x, g.d-2, 3, None)
            g.put(x, g.d-1, 3, None)
            g.put(x, g.d-1, 4, g.trim)
            g.put(x, g.d-2, 4, g.post)
        for x in (0, g.w-1):
            g.put(x, g.d-2, 4, g.post)
    if g.k == "house":
        g.frame(0, 6, 0, 9, bays=3)
        g.put(3, 10, 0, g.stone)
        g.roof(0, 6, 0, 9, 5, g.pick("hip", "half", "gable", "gable"), slope=2 if t == 1 else 1)
        g.flue(0, 6, 2, 6 if t < 3 else 7)
        if t >= 2:
            g.pad(1, 5, 10, 10, 3, g.post)
            g.pad(1, 5, 10, 10, 4, g.trim)
        if t >= 3:
            g.roof(2, 4, 9, 10, 4)
            g.put(3, 10, 3, g.cap)
        if t == 4:
            g.roof(0, 6, 2, 6, 6, axis="x", tile="bricks")
            g.put(3, 9, 6, g.window)
        return "窄面单人小屋。临街门廊通向壁炉与书架，后侧留出床位。"
    if g.k == "house_double":
        g.frame(0, 8, 0, 9, bays=3)
        g.pad(6, 8, 3, 3, 4, g.post)
        g.lamp(6, 3)
        g.put(5, 7, 1, None)
        g.put(7, 8, 1, "spruce_slab")
        if t == 1:
            g.roof(0, 8, 0, 9, 5, "half", "x", slope=2)
        else:
            g.roof(0, 8, 0, 5, 5, "hip" if t == 2 else "gable", "x")
            g.roof(0, 8, 5, 9, 5, "half" if t == 2 else "gable", "x")
        g.flue(0, 6, 2, 7+t//2)
        if t >= 2:
            g.roof(2, 6, 7, 10, 5)
            for x in (2, 6):
                g.put(x, 10, 3, g.cap)
                g.put(x, 10, 4, g.post)
        if t >= 3:
            g.roof(0, 4, 0, 4, 6, tile="spruce_planks")
        if t == 4:
            g.roof(4, 8, 0, 4, 6, tile="spruce_planks")
            for x in (1, 7):
                g.put(x, 10, 4, "stone_brick_wall")
        return "双人住宅。共用前厅与壁炉，后寝室以木隔墙和侧廊分开。"
    if g.k == "house_family":
        g.frame(0, 12, 0, 11)
        g.pad(9, 12, 7, 7, 4, g.post)
        g.lamp(10, 7)
        g.roof(0, 12, 0, 5, 5, "hip" if t == 1 else "gable", "x")
        g.roof(0, 12, 5, 11, 5, g.pick("hip", "half", "gable", "gable"), "x", slope=2 if t == 1 else 1)
        g.flue(0, 8, 2, 8+t//2)
        if t >= 2:
            g.roof(4, 8, 8, 12, 6)
            for x in (4, 8):
                g.post_at(x, 12, 3, 5)
        if t >= 3:
            for x in (2, 9):
                g.roof(x-2, x+2, 0, 4, 6, tile="dark_oak_planks")
        if t == 4:
            for x in (2, 10):
                g.roof(x-2, x+2, 8, 11, 6, "half", tile="bricks")
            g.put(6, 12, 7, g.inlay)
        return "家庭院屋。两间卧房各有储物箱，长桌和炉火共用，主廊一直通到后室。"
    if g.k == "inn":
        g.frame(1, 15, 1, 12, bays=3)
        g.pad(7, 9, 13, 14, 0, g.stone)
        g.put(3, 8, 2, None)
        g.pad(1, 3, 8, 8, 4, g.post)
        g.lamp(3, 8)
        g.roof(0, 16, 0, 6, 5, "hip" if t < 3 else "gable", "x", slope=2 if t == 1 else 1)
        g.roof(0, 16, 6, 13, 5, "hip" if t == 1 else "half", "x")
        g.flue(1, 8, 2, 9+t//2)
        g.pad(2, 14, 14, 14, 4, g.trim)
        for x in (1, 5, 11, 15):
            g.put(x, 14, 4, g.post)
            g.put(x, 14, 3, g.cap)
        if t >= 2:
            g.roof(5, 11, 9, 14, 6)
            for x in (5, 11):
                g.post_at(x, 14, 4, 5)
        if t >= 3:
            for x in (3, 7, 11):
                g.roof(x-2, x+2, 0, 4, 6, tile="dark_oak_planks")
        if t == 4:
            for x in (2, 14):
                g.turret(x, 11, 7, 1, "bricks")
            g.put(8, 14, 7, "red_wool")
        return "驿旅客栈。三间带储物箱的卧房面向内廊，长檐下设餐厅和接待台。"
    g.frame(0, 8, 0, 8, bays=3)
    g.roof(0, 8, 0, 8, 5, g.pick("hip", "half", "gable", "gable"), slope=2 if t <= 2 else 1)
    # A brick oven hood joins the pair of furnaces. Flues stay outside the aisle.
    g.put(7, 4, 2, "bricks")
    g.flue(6, 4, 3, 8+t//2, double=t > 1)
    g.put(7, 4, 3, "bricks")
    g.pad(0, 8, 9, 9, 4, g.post)
    for x in span(0, 8):
        g.put(x, 10, 4, ("red_wool" if x % 2 else "white_wool") if t > 1 else g.trim)
    for x in (0, 8):
        g.put(x, 10, 2, None)
        g.put(x, 10, 3, None)
        g.lamp(x, 10)
    if t >= 2:
        g.roof(0, 4, 1, 5, 5, "gable", "x")
    if t >= 3:
        g.roof(2, 6, 6, 9, 6)
        g.put(4, 9, 7, "hay_block")
    if t == 4:
        g.roof(0, 4, 1, 5, 6, "gable", "x", "bricks")
        g.put(4, 9, 6, g.cap)
    return "双炉面包房。后场备料，砖砌烟道独立排烟，临街雨棚下交付面包。"


if __name__ == "__main__":
    build(draw, KINDS)
