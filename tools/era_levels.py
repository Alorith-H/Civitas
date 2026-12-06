"""Four expanding levels, skinned for primitive or traditional eras.

Every level of one building shares one footprint, so the plot reserved at
level 1 is already the level-4 outline. Higher levels fill that outline.
"""
from __future__ import annotations

import hand_blueprints as hb


def _copy_into(src: hb.Grid, ox: int, oz: int, sx: int, sz: int, sy: int) -> hb.Grid:
    g = hb.Grid(sx, sz, sy)
    for y in range(min(src.sy, sy)):
        for z in range(src.sz):
            for x in range(src.sx):
                g.g[y][z + oz][x + ox] = src.g[y][z][x]
    return g


def _bounds(g: hb.Grid):
    xs = []
    zs = []
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] not in ". ":
                    xs.append(x)
                    zs.append(z)
    if not xs:
        return 0, 0, 0, 0
    return min(xs), max(xs), min(zs), max(zs)


def _posts(g: hb.Grid):
    x0, x1, z0, z1 = _bounds(g)
    for x, z in ((x0 - 1, z0), (x1 + 1, z0), (x0 - 1, z1), (x1 + 1, z1)):
        if not (0 <= x < g.sx and 0 <= z < g.sz):
            continue
        if g.g[0][z][x] not in ". ":
            continue
        g.set(x, 0, z, "L")
        for y in (1, 2):
            if y < g.sy and g.g[y][z][x] in ". ":
                g.set(x, y, z, "L")


def _wing(g: hb.Grid):
    """A side room in the west margin, opening into the existing wall."""
    x0, x1, z0, z1 = _bounds(g)
    wx0 = x0 - 5
    wz0 = z0 + 2
    wz1 = min(z1 - 1, z0 + 6)
    if wx0 < 1 or wz1 - wz0 < 3:
        return
    for x in range(wx0, x0 + 1):
        for z in range(wz0, wz1 + 1):
            if g.g[0][z][x] in ". ":
                g.set(x, 0, z, "A")
    top = 3 if g.sy > 5 else 2
    for y in range(1, top + 1):
        for x in range(wx0, x0 + 1):
            for z in range(wz0, wz1 + 1):
                edge = x in (wx0, x0) or z in (wz0, wz1)
                if edge and g.g[y][z][x] in ". ":
                    g.set(x, y, z, "B")
    mz = (wz0 + wz1) // 2
    if g.g[1][mz][x0] not in "OCE":
        g.set(x0, 1, mz, ".")
        if top >= 2:
            g.set(x0, 2, mz, ".")
    g.set(wx0, min(2, top), mz, "P")
    ceil = top + 1
    if ceil < g.sy:
        for x in range(wx0 + 1, x0):
            for z in range(wz0 + 1, wz1):
                if g.g[ceil][z][x] in ". ":
                    g.set(x, ceil, z, "B")
        for x in range(wx0, x0 + 1):
            for z in (wz0, wz1):
                if g.g[ceil][z][x] in ". ":
                    g.set(x, ceil, z, "B")
            if g.g[ceil][mz][x] in ". " and x not in (x0,):
                pass


def _tower(g: hb.Grid):
    """Log tower on the back-left corner. Skips the door and the core."""
    x0, _, z0, _ = _bounds(g)
    tx, tz = x0, z0
    if tx + 2 >= g.sx or tz + 2 >= g.sz:
        return
    for y in range(1, g.sy):
        for dx in range(3):
            for dz in range(3):
                x, z = tx + dx, tz + dz
                ch = g.g[y][z][x]
                if ch in "OCE":
                    continue
                edge = dx in (0, 2) or dz in (0, 2)
                if y >= g.sy - 1:
                    if edge and ch in ". ":
                        g.set(x, y, z, "S")
                elif edge and ch in ". BP":
                    g.set(x, y, z, "L")
    bell_y = g.sy - 3
    if bell_y > 2 and g.g[bell_y][tz + 1][tx + 1] not in "OCE":
        g.set(tx + 1, bell_y, tz + 1, "I")


def evolve(base: hb.Grid):
    """Level 1 is the building; 2 adds posts; 3 a wing; 4 a tower. One footprint."""
    pad_x, pad_z, pad_y = 8, 6, 6
    sx, sz, sy = base.sx + pad_x, base.sz + pad_z, base.sy + pad_y
    ox, oz = pad_x // 2, pad_z
    levels = []
    for level in (1, 2, 3, 4):
        g = _copy_into(base, ox, oz, sx, sz, sy)
        if level >= 2:
            _posts(g)
        if level >= 3:
            _wing(g)
        if level >= 4:
            _tower(g)
        levels.append(g)
    return levels


def skin(g: hb.Grid, era: str, level: int):
    """Primitive stays log, dirt and grass. Traditional keeps stone, timber and brick."""
    x0, x1, z0, z1 = _bounds(g)
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                ch = g.g[y][z][x]
                if era == "primitive":
                    if y == 0 and ch in "AU" and not (level >= 3 and ch == "U"):
                        g.g[y][z][x] = "9"
                    elif y > 0 and ch == "A":
                        g.g[y][z][x] = "L"
                    elif ch == "8":
                        g.g[y][z][x] = "L"
                elif era == "traditional":
                    corner = (x, z) in ((x0, z0), (x1, z0), (x0, z1), (x1, z1))
                    if corner and y >= 2 and ch == "L":
                        g.g[y][z][x] = "8"
                    if y == 0 and ch == "9":
                        g.g[y][z][x] = "A"


def _hall_shell(g: hb.Grid, x0, x1, z0, z1, wall_top, floor, wall, post):
    for x in range(x0, x1 + 1):
        for z in range(z0, z1 + 1):
            g.set(x, 0, z, floor)
    for y in range(1, wall_top + 1):
        for x in range(x0, x1 + 1):
            for z in range(z0, z1 + 1):
                edge = x in (x0, x1) or z in (z0, z1)
                if not edge:
                    continue
                g.set(x, y, z, post if (x in (x0, x1) and z in (z0, z1)) else wall)
    ceil = wall_top + 1
    if ceil < g.sy:
        for x in range(x0 + 1, x1):
            for z in range(z0 + 1, z1):
                g.set(x, ceil, z, "B")


def _hang_bell(g: hb.Grid, x: int, z: int):
    """Three blocks of air under the bell when the roof is low; otherwise sit it on the ridge."""
    top = 0
    for y in range(g.sy):
        if g.g[y][z][x] not in ". ":
            top = y
    if top + 4 < g.sy and all(g.g[y][z][x] in ". " for y in range(top + 1, top + 4)):
        g.set(x, top + 4, z, "I")
        if top + 5 < g.sy and g.g[top + 5][z][x] in ". ":
            g.set(x, top + 5, z, "L")
        return
    if top + 1 < g.sy and g.g[top + 1][z][x] in ". ":
        g.set(x, top + 1, z, "I")


def hall_levels(era: str):
    """One civic plot. Level 1 is a small hall in the middle; level 4 fills it."""
    sx, sz, sy = 27, 25, 16
    door_x, door_z = 13, 16
    core = (13, 0, 12)
    levels = []
    floor = "9" if era == "primitive" else "A"
    wall = "L" if era == "primitive" else "B"
    post = "L" if era == "primitive" else "8"
    masonry = "L" if era == "primitive" else "A"
    for level in (1, 2, 3, 4):
        g = hb.Grid(sx, sz, sy)
        if level == 1:
            _hall_shell(g, 10, 16, 11, 16, 3, floor, wall, post)
        elif level == 2:
            _hall_shell(g, 8, 18, 9, 16, 4, floor, wall, post)
        else:
            _hall_shell(g, 6, 20, 8, 16, 4, floor, wall, post)
        g.set(*core, "C")
        g.set(door_x, 1, door_z, "O")
        g.set(door_x, 2, door_z, ".")
        g.set(door_x, 3, door_z, ".")
        # Windows on every face, kept off the door column.
        z_back = 11 if level == 1 else (9 if level == 2 else 8)
        x_west = 10 if level == 1 else (8 if level == 2 else 6)
        x_east = 16 if level == 1 else (18 if level == 2 else 20)
        for x in (door_x - 2, door_x + 2):
            if g.g[2][door_z][x] in "BL8L":
                g.set(x, 2, door_z, "P")
            if g.g[2][z_back][x] in "BL8":
                g.set(x, 2, z_back, "P")
        g.set(x_west, 2, 13, "P")
        g.set(x_east, 2, 13, "P")
        g.set(11, 1, 12, "X")
        g.set(15, 1, 12, "Y")
        # Path from the door to the south edge of the reserved plot.
        for z in range(door_z + 1, sz):
            g.set(door_x, 0, z, floor)
        if level >= 2:
            for x in (door_x - 2, door_x + 2):
                g.set(x, 1, door_z + 1, post)
                g.set(x, 2, door_z + 1, post)
            g.set(12, 1, 13, "D")
        if level >= 3:
            for x0, x1 in ((3, 6), (20, 23)):
                _hall_shell(g, x0, x1, 12, 16, 3, floor, wall, post)
                opening = x1 if x0 < door_x else x0
                g.set(opening, 1, 14, ".")
                g.set(opening, 2, 14, ".")
                g.set(opening, 3, 14, ".")
                g.set(x0 if x0 < door_x else x1, 2, 14, "P")
            for z in range(3, 7):
                g.set(8, 0, z, "g")
                g.set(18, 0, z, "g")
                g.set(8, 1, z, "G")
                g.set(18, 1, z, "G")
            g.set(9, 0, 4, "g")
            g.set(9, 1, 4, "N")
            g.set(17, 0, 5, "g")
            g.set(17, 1, 5, "N")
            for x in range(9, 18):
                if g.g[0][20][x] in ". ":
                    g.set(x, 0, 20, masonry)
                if g.g[0][22][x] in ". ":
                    g.set(x, 0, 22, masonry)
        if level >= 4:
            # Upper hall: floor at y=5, three blocks of air, then the roof.
            for x in range(7, 20):
                for z in range(9, 16):
                    if g.g[5][z][x] in ". ":
                        g.set(x, 5, z, "B")
            for y in range(6, 9):
                for x in (6, 20):
                    for z in range(8, 17):
                        if g.g[y][z][x] in ". ":
                            g.set(x, y, z, wall)
                for z in (8, 16):
                    for x in range(6, 21):
                        if g.g[y][z][x] in ". ":
                            g.set(x, y, z, wall)
            for x in range(7, 20):
                for z in range(9, 16):
                    g.set(x, 9, z, "B")
            # Solid stair: fill under each step so the hall has no crawlspace.
            for i, z in enumerate(range(14, 10, -1)):
                for fill in range(1, 1 + i):
                    g.set(8, fill, z, "B")
                g.set(8, 1 + i, z, "S")
                for y in range(2 + i, 9):
                    if g.g[y][z][8] not in "OCE":
                        g.set(8, y, z, ".")
            # Solid shaft through the hall, then an open belfry so the bell is not a room.
            for y in range(1, 10):
                for x in range(12, 15):
                    for z in range(8, 11):
                        edge = x in (12, 14) or z in (8, 10)
                        if edge and g.g[y][z][x] not in "OCE":
                            g.set(x, y, z, post)
            for y in range(10, 15):
                for x, z in ((12, 8), (14, 8), (12, 10), (14, 10)):
                    if g.g[y][z][x] not in "OCE":
                        g.set(x, y, z, post)
            # Front steps and fountain.
            for z in range(17, 20):
                for x in range(10, 17):
                    g.set(x, 0, z, masonry)
                    if z == 17 and x != door_x:
                        g.set(x, 1, z, "S")
            for x in range(12, 15):
                for z in range(21, 24):
                    g.set(x, 0, z, masonry)
            g.set(13, 0, 22, masonry)
            g.set(13, 1, 22, "~")
            for dx, dz in ((0, 1), (0, -1), (1, 0), (-1, 0)):
                g.set(13 + dx, 1, 22 + dz, masonry)
            if era == "traditional":
                hb.gable_ns(g, 6, 20, 8, 16, 9)
            else:
                for x in range(6, 21):
                    g.set(x, 10, 8, "L")
                    g.set(x, 10, 16, "L")
            _hang_bell(g, 13, 9)
        levels.append(g)
    return levels
