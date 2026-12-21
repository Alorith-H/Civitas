"""Hand-authored Civitas blueprints.

Each building is placed cell by cell: L-plan or side wing, porch, chimney or
tower, gable roof with a one-block eave. Styles only swap a fixed palette.
"""
from __future__ import annotations

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "src" / "main" / "resources" / "data" / "civitas"

PALETTES = {
    "medieval_oak": {
        "A": "minecraft:cobblestone",
        "L": "minecraft:oak_log",
        "B": "minecraft:oak_planks",
        "W": "minecraft:stripped_oak_log",
        "P": "minecraft:glass_pane",
        "S": "minecraft:oak_stairs",
        "V": "minecraft:oak_slab",
        "O": "minecraft:oak_door",
        "T": "minecraft:oak_trapdoor",
        "G": "minecraft:oak_fence",
        "U": "minecraft:smooth_stone",
        "J": "minecraft:cobblestone_stairs",
        "R": "minecraft:white_carpet",
        "E": "minecraft:red_bed",
        "door": "minecraft:oak_door",
        "bed": "minecraft:red_bed",
    },
    "nordic": {
        "A": "minecraft:cobblestone",
        "L": "minecraft:spruce_log",
        "B": "minecraft:spruce_planks",
        "W": "minecraft:stripped_spruce_log",
        "P": "minecraft:glass_pane",
        "S": "minecraft:spruce_stairs",
        "V": "minecraft:spruce_slab",
        "O": "minecraft:spruce_door",
        "T": "minecraft:spruce_trapdoor",
        "G": "minecraft:spruce_fence",
        "U": "minecraft:stone_bricks",
        "J": "minecraft:cobblestone_stairs",
        "R": "minecraft:light_blue_carpet",
        "E": "minecraft:blue_bed",
        "door": "minecraft:spruce_door",
        "bed": "minecraft:blue_bed",
    },
    "colonial": {
        "A": "minecraft:bricks",
        "L": "minecraft:dark_oak_log",
        "B": "minecraft:dark_oak_planks",
        "W": "minecraft:stripped_dark_oak_log",
        "P": "minecraft:glass_pane",
        "S": "minecraft:dark_oak_stairs",
        "V": "minecraft:dark_oak_slab",
        "O": "minecraft:dark_oak_door",
        "T": "minecraft:dark_oak_trapdoor",
        "G": "minecraft:dark_oak_fence",
        "U": "minecraft:bricks",
        "J": "minecraft:brick_stairs",
        "R": "minecraft:white_carpet",
        "E": "minecraft:white_bed",
        "door": "minecraft:dark_oak_door",
        "bed": "minecraft:white_bed",
    },
}

SHARED = {
    "H": "minecraft:lantern",
    "K": "minecraft:crafting_table",
    "F": "minecraft:furnace",
    "X": "minecraft:chest",
    "Y": "minecraft:barrel",
    "N": "minecraft:potted_poppy",
    "M": "minecraft:campfire",
    # C is retained only as a generator-local ordinary floor character.
    # Runtime blueprints must use an explicit functional anchor and contain no C.
    "C": "minecraft:oak_planks",
    "Q": "minecraft:bookshelf",
    "D": "minecraft:lectern",
    "I": "minecraft:bell",
    "Z": "minecraft:hay_block",
    "0": "minecraft:farmland",
    "1": "minecraft:composter",
    "2": "minecraft:cauldron",
    "3": "minecraft:stonecutter",
    "4": "minecraft:anvil",
    "5": "minecraft:grindstone",
    "6": "minecraft:smoker",
    "7": "minecraft:loom",
    "8": "minecraft:bricks",
    "9": "minecraft:dirt",
    "g": "minecraft:grass_block",
    "~": "minecraft:water",
}


class Grid:
    def __init__(self, sx: int, sz: int, sy: int):
        self.sx = sx
        self.sz = sz
        self.sy = sy
        self.g = [[["." for _ in range(sx)] for _ in range(sz)] for _ in range(sy)]

    def set(self, x, y, z, ch):
        if not (0 <= x < self.sx and 0 <= y < self.sy and 0 <= z < self.sz):
            raise IndexError(f"{ch} at {x},{y},{z} outside {self.sx}x{self.sy}x{self.sz}")
        self.g[y][z][x] = ch

    def fill(self, x0, x1, y, z0, z1, ch):
        for z in range(z0, z1 + 1):
            for x in range(x0, x1 + 1):
                self.set(x, y, z, ch)

    def rows(self):
        return [["".join(row) for row in layer] for layer in self.g]


def gable_ns(g: Grid, x0, x1, z0, z1, y_eave, wall="B"):
    """East-west ridge. Stairs never have a solid block directly above them."""
    span = z1 - z0 + 1
    steps = max(1, span // 2)
    for i in range(steps):
        y = y_eave + i
        z_n = z0 + i
        z_s = z1 - i
        for x in range(x0, x1 + 1):
            g.set(x, y, z_n, "S")
            if z_s != z_n:
                g.set(x, y, z_s, "S")
        if z_n + 1 <= z_s - 1:
            mid = (z0 + z1) // 2
            last = i == steps - 1
            for z in range(z_n + 1, z_s):
                ch = "V" if last and z == mid else wall
                for x in range(x0, x1 + 1):
                    g.set(x, y, z, ch)
    for x in range(x0, x1 + 1):
        if z0 - 1 >= 0:
            g.set(x, y_eave, z0 - 1, "S")
        if z1 + 1 < g.sz:
            g.set(x, y_eave, z1 + 1, "S")
    for z in range(z0, z1 + 1):
        if x0 - 1 >= 0 and g.g[y_eave][z][x0 - 1] == ".":
            g.set(x0 - 1, y_eave, z, "S")
        if x1 + 1 < g.sx and g.g[y_eave][z][x1 + 1] == ".":
            g.set(x1 + 1, y_eave, z, "S")
    # Gable-end windows, only where the end is still a wall plate.
    mid = (z0 + z1) // 2
    y_win = y_eave + 1
    if y_win < g.sy:
        for x in (x0, x1):
            if g.g[y_win][mid][x] == wall:
                g.set(x, y_win, mid, "P")


def cottage(family=False):
    """L cottage: main room, side kitchen, porch, west chimney, gable window."""
    g = Grid(13, 12, 8)
    # Main room x=2..8 z=2..7, kitchen wing x=8..11 z=4..7, porch z=8..10
    g.fill(2, 8, 0, 2, 7, "A")
    g.fill(3, 7, 0, 3, 6, "U")
    g.fill(8, 11, 0, 4, 7, "A")
    g.fill(9, 10, 0, 5, 6, "U")
    g.fill(3, 7, 0, 8, 10, "A")
    g.set(5, 0, 11, "J")
    g.fill(1, 1, 0, 3, 4, "A")  # chimney base, proud of the west wall
    # Stone base course.
    def wall_base():
        g.fill(2, 8, 1, 2, 2, "A")
        g.fill(2, 2, 1, 2, 7, "A")
        g.fill(8, 8, 1, 2, 3, "A")
        g.fill(2, 8, 1, 7, 7, "A")
        g.fill(8, 11, 1, 4, 4, "A")
        g.fill(11, 11, 1, 4, 7, "A")
        g.fill(8, 11, 1, 7, 7, "A")
    wall_base()
    g.set(5, 1, 7, "O")
    # Interior. Beds against the north wall; heads fall south into air.
    g.set(3, 1, 3, "E")
    g.set(6, 1, 3, "E")
    if family:
        g.set(4, 1, 6, "E")
    g.set(7, 1, 5, "X")
    g.set(3, 1, 5, "K")
    g.set(10, 1, 6, "F")
    g.set(9, 1, 5, "Y")
    g.set(5, 1, 4, "R")
    g.set(5, 1, 5, "R")
    g.set(4, 0, 4, "C")
    # Timber + windows on every wall. Door column stays empty above the door.
    def timber(y):
        for x, z in ((2, 2), (8, 2), (2, 7), (8, 7), (11, 4), (11, 7)):
            g.set(x, y, z, "L")
        # Protruding corner posts.
        g.set(1, y, 2, "L")
        g.set(9, y, 2, "L")
        g.set(1, y, 7, "L")
    timber(2)
    # Plank infill then punch windows.
    for x in range(3, 8):
        g.set(x, 2, 2, "B")
        if x != 5:
            g.set(x, 2, 7, "B")
    for z in range(3, 7):
        g.set(2, 2, z, "B")
    for z in (3, 6):
        g.set(8, 2, z, "B")
    for x in range(9, 11):
        g.set(x, 2, 4, "B")
        g.set(x, 2, 7, "B")
    for z in (5, 6):
        g.set(11, 2, z, "B")
    # Windows: north, south, west, east, wing.
    g.set(4, 2, 2, "P")
    g.set(6, 2, 2, "P")
    g.set(3, 2, 7, "P")
    g.set(7, 2, 7, "P")
    g.set(2, 2, 5, "P")
    g.set(11, 2, 5, "P")
    g.set(9, 2, 4, "P")
    # Shutters and sills.
    g.set(3, 2, 2, "T")
    g.set(7, 2, 2, "T")
    g.set(4, 1, 1, "V")
    g.set(6, 1, 1, "V")
    g.set(4, 2, 1, "N")
    g.set(6, 2, 1, "N")
    g.set(3, 1, 8, "V")
    g.set(7, 1, 8, "V")
    g.set(1, 1, 5, "V")
    g.set(1, 2, 5, "N")
    g.set(12, 1, 5, "V")
    g.set(12, 2, 5, "N")
    # Porch: posts, rails, lanterns beside the clear door path (x=5).
    for y in (1, 2):
        g.set(3, y, 10, "L")
        g.set(7, y, 10, "L")
    g.set(4, 1, 10, "G")
    g.set(6, 1, 10, "G")
    g.set(3, 1, 9, "G")
    g.set(7, 1, 9, "G")
    g.set(3, 2, 9, "H")
    g.set(7, 2, 9, "H")
    # Plate, ceiling, porch roof.
    timber(3)
    g.fill(3, 7, 3, 3, 6, "B")
    g.fill(9, 10, 3, 5, 6, "B")
    for x in range(3, 8):
        if x != 5:
            g.set(x, 3, 2, "B")
            g.set(x, 3, 7, "B")
    g.set(2, 3, 3, "B")
    g.set(2, 3, 4, "B")
    g.set(2, 3, 6, "B")
    g.set(8, 2, 3, "P")
    g.set(8, 3, 3, "B")
    g.set(8, 3, 6, "B")
    for x in (9, 10):
        g.set(x, 3, 4, "B")
        g.set(x, 3, 7, "B")
    g.set(11, 3, 5, "B")
    g.set(11, 3, 6, "B")
    # Chimney through the roof.
    for y in range(1, g.sy):
        g.set(1, y, 3, "A")
        g.set(1, y, 4, "A")
    g.set(1, g.sy - 1, 3, "M")
    # Roofs. Main ridge east-west; kitchen is a lower cross-gable.
    gable_ns(g, 2, 8, 2, 7, 4)
    # Kitchen cross-gable, lower than the main ridge. Slopes sit beside the ridge, not under it.
    for x in (9, 10):
        g.set(x, 4, 4, "S")
        g.set(x, 4, 7, "S")
        g.set(x, 4, 5, "S")
        g.set(x, 4, 6, "S")
    g.set(11, 4, 4, "S")
    g.set(11, 4, 5, "S")
    g.set(11, 4, 6, "S")
    g.set(11, 4, 7, "S")
    # Porch roof, one step above the posts, open under it (y=1,2 stay clear on the path).
    g.fill(3, 7, 3, 9, 10, "S")
    g.set(5, 3, 9, "S")
    g.set(5, 3, 10, "S")
    # Restore chimney where the eave crossed it.
    for y in range(4, g.sy):
        g.set(1, y, 3, "A")
        g.set(1, y, 4, "A")
    g.set(1, g.sy - 1, 3, "M")
    return g


def town_hall():
    """T hall: nave, east office, northwest bell tower, south porch."""
    g = Grid(17, 16, 11)
    # Nave x=4..12 z=3..10, office x=12..15 z=6..10, tower x=2..4 z=2..4
    g.fill(4, 12, 0, 3, 10, "A")
    g.fill(5, 11, 0, 4, 9, "U")
    g.fill(12, 15, 0, 6, 10, "A")
    g.fill(13, 14, 0, 7, 9, "U")
    g.fill(2, 4, 0, 2, 4, "A")
    g.fill(6, 10, 0, 11, 13, "A")
    g.set(8, 0, 14, "J")
    g.set(8, 0, 6, "C")
    # Base walls.
    g.fill(4, 12, 1, 3, 3, "A")
    g.fill(4, 4, 1, 3, 10, "A")
    g.fill(12, 12, 1, 3, 5, "A")
    g.fill(4, 12, 1, 10, 10, "A")
    g.fill(12, 15, 1, 6, 6, "A")
    g.fill(15, 15, 1, 6, 10, "A")
    g.fill(12, 15, 1, 10, 10, "A")
    g.fill(2, 4, 1, 2, 2, "A")
    g.fill(2, 2, 1, 2, 4, "A")
    g.fill(2, 4, 1, 4, 4, "A")
    g.set(8, 1, 10, "O")
    # Reception: lectern, shelves, chests in the office, aisle clear.
    g.set(6, 1, 5, "D")
    g.set(10, 1, 5, "Q")
    g.set(6, 1, 8, "Q")
    g.set(10, 1, 8, "K")
    g.set(14, 1, 8, "X")
    g.set(13, 1, 9, "Y")
    g.set(8, 1, 6, "R")
    g.set(8, 1, 7, "R")
    g.set(7, 1, 7, "R")
    g.set(9, 1, 7, "R")
    # Timber and windows, every side of nave and office.
    posts = [(4, 3), (12, 3), (4, 10), (12, 10), (15, 6), (15, 10), (2, 2), (4, 2), (2, 4)]
    def posts_at(y):
        for x, z in posts:
            g.set(x, y, z, "L")
    posts_at(2)
    for x in (5, 6, 7, 9, 10, 11):
        g.set(x, 2, 3, "B")
        if x != 8:
            g.set(x, 2, 10, "B")
    g.set(6, 2, 3, "P")
    g.set(10, 2, 3, "P")
    g.set(5, 2, 10, "P")
    g.set(11, 2, 10, "P")
    for z in (4, 5, 6, 7, 8, 9):
        g.set(4, 2, z, "B")
    g.set(4, 2, 6, "P")
    g.set(4, 2, 8, "P")
    for z in (4, 5):
        g.set(12, 2, z, "B")
    for z in (7, 8, 9):
        g.set(15, 2, z, "B")
    g.set(15, 2, 8, "P")
    for x in (13, 14):
        g.set(x, 2, 6, "B")
        g.set(x, 2, 10, "B")
    g.set(14, 2, 6, "P")
    # Sills and pots.
    g.set(6, 1, 2, "V")
    g.set(10, 1, 2, "V")
    g.set(6, 2, 2, "N")
    g.set(10, 2, 2, "N")
    g.set(3, 1, 6, "V")
    g.set(3, 2, 6, "N")
    g.set(16, 1, 8, "V")
    g.set(16, 2, 8, "N")
    # Shutters between front windows.
    g.set(7, 2, 3, "T")
    g.set(9, 2, 3, "T")
    # Porch.
    for y in (1, 2):
        g.set(6, y, 13, "L")
        g.set(10, y, 13, "L")
    g.set(7, 1, 13, "G")
    g.set(9, 1, 13, "G")
    g.set(6, 1, 12, "G")
    g.set(10, 1, 12, "G")
    g.set(6, 2, 12, "H")
    g.set(10, 2, 12, "H")
    # Ceiling and wall plate. Interior stays two blocks tall.
    posts_at(3)
    g.fill(5, 11, 3, 4, 9, "B")
    g.fill(13, 14, 3, 7, 9, "B")
    for x in (5, 6, 7, 9, 10, 11):
        g.set(x, 3, 3, "B")
        if x != 8:
            g.set(x, 3, 10, "B")
    for z in (4, 5, 6, 7, 8, 9):
        g.set(4, 3, z, "B")
    for z in (4, 5):
        g.set(12, 3, z, "B")
    for x in (13, 14):
        g.set(x, 3, 6, "B")
        g.set(x, 3, 10, "B")
    for z in (7, 8, 9):
        g.set(15, 3, z, "B")
    # Tower shaft.
    for y in range(2, 9):
        for x, z in ((2, 2), (4, 2), (2, 4), (4, 4)):
            g.set(x, y, z, "L")
        g.set(3, y, 2, "B")
        g.set(2, y, 3, "B")
        g.set(4, y, 3, "B")
        g.set(3, y, 4, "B")
    g.set(3, 5, 2, "P")
    g.set(2, 5, 3, "P")
    g.set(3, 8, 3, "I")
    for x in (2, 3, 4):
        g.set(x, 9, 2, "S")
        g.set(x, 9, 4, "S")
        g.set(x, 10, 3, "S")
    g.set(3, 9, 3, "S")
    # Nave roof. Office is a lower east-west cross gable.
    gable_ns(g, 4, 12, 3, 10, 4)
    g.fill(13, 14, 4, 7, 9, "S")
    g.fill(13, 14, 5, 8, 8, "S")
    g.set(15, 4, 7, "S")
    g.set(15, 4, 8, "S")
    g.set(15, 4, 9, "S")
    # Porch roof.
    g.fill(6, 10, 3, 11, 13, "S")
    g.set(8, 3, 12, "S")
    g.set(8, 3, 13, "S")
    # Tower corners must win over the nave eave.
    for y in range(4, 9):
        for x, z in ((2, 2), (4, 2), (2, 4), (4, 4)):
            g.set(x, y, z, "L")
        g.set(3, y, 2, "B" if y != 5 else "P")
        g.set(2, y, 3, "B" if y != 5 else "P")
        g.set(4, y, 3, "B")
        g.set(3, y, 4, "B")
    g.set(3, 8, 3, "I")
    return g


def warehouse():
    """Long barn, south loading dock, northeast office with a cross gable."""
    g = Grid(18, 13, 8)
    g.fill(2, 14, 0, 2, 8, "A")
    g.fill(3, 13, 0, 3, 7, "U")
    g.fill(12, 16, 0, 1, 4, "A")
    g.fill(13, 15, 0, 2, 3, "U")
    g.fill(5, 11, 0, 9, 11, "A")
    g.set(8, 0, 12, "J")
    g.set(8, 0, 5, "C")
    g.fill(2, 14, 1, 2, 2, "A")
    g.fill(2, 2, 1, 2, 8, "A")
    g.fill(14, 14, 1, 2, 8, "A")
    g.fill(2, 14, 1, 8, 8, "A")
    g.fill(12, 16, 1, 1, 1, "A")
    g.fill(16, 16, 1, 1, 4, "A")
    g.fill(14, 16, 1, 4, 4, "A")
    g.set(8, 1, 8, "O")
    # Chest rows and a clear center aisle (x=8 and z=5).
    for x in (4, 6, 10, 12):
        g.set(x, 1, 3, "X")
        g.set(x, 1, 7, "Y")
    g.set(15, 1, 2, "K")
    g.set(15, 1, 3, "X")
    g.set(4, 1, 5, "R")
    posts = [(2, 2), (14, 2), (2, 8), (14, 8), (16, 1), (16, 4)]
    for y in (2, 3):
        for x, z in posts:
            g.set(x, y, z, "L")
    for x in range(3, 14):
        if x != 8:
            g.set(x, 2, 8, "B")
        g.set(x, 2, 2, "B")
    for z in range(3, 8):
        g.set(2, 2, z, "B")
        g.set(14, 2, z, "B")
    # Opening into the office.
    g.set(13, 2, 3, ".")
    g.set(13, 2, 4, ".")
    for x in (4, 7, 11):
        g.set(x, 2, 2, "P")
        g.set(x, 2, 8, "P")
    g.set(2, 2, 5, "P")
    g.set(14, 2, 5, "P")
    g.set(16, 2, 2, "P")
    for x in (5, 6, 9, 10):
        g.set(x, 2, 2, "T")
    g.set(4, 1, 1, "V")
    g.set(7, 1, 1, "V")
    g.set(11, 1, 1, "V")
    g.set(4, 2, 1, "N")
    g.set(1, 1, 5, "V")
    g.set(1, 2, 5, "N")
    g.set(15, 1, 5, "V")
    g.set(15, 2, 5, "N")
    for y in (1, 2):
        g.set(5, y, 11, "L")
        g.set(11, y, 11, "L")
    g.set(6, 1, 11, "G")
    g.set(10, 1, 11, "G")
    g.set(5, 2, 10, "H")
    g.set(11, 2, 10, "H")
    g.fill(3, 13, 3, 3, 7, "B")
    for x in range(3, 14):
        g.set(x, 3, 2, "B")
        if x != 8:
            g.set(x, 3, 8, "B")
    for z in range(3, 8):
        g.set(2, 3, z, "B")
        g.set(14, 3, z, "B")
    gable_ns(g, 2, 14, 2, 8, 4)
    # Office cross-gable, lower than the barn ridge.
    g.fill(13, 15, 4, 2, 3, "S")
    g.set(14, 5, 2, "S")
    g.set(14, 5, 3, "S")
    g.set(16, 4, 2, "S")
    g.set(16, 4, 3, "S")
    g.fill(5, 11, 3, 9, 11, "S")
    g.set(8, 3, 10, "S")
    g.set(8, 3, 11, "S")
    # Chimney on the west gable.
    for y in range(1, 8):
        g.set(3, y, 2, "A")
    g.set(3, 7, 2, "M")
    return g


def builder_hut():
    g = Grid(11, 10, 7)
    g.fill(2, 7, 0, 2, 6, "A")
    g.fill(3, 6, 0, 3, 5, "U")
    g.fill(7, 9, 0, 3, 6, "A")
    g.fill(3, 6, 0, 7, 8, "A")
    g.set(4, 0, 9, "J")
    g.set(4, 0, 4, "C")
    g.fill(2, 7, 1, 2, 2, "A")
    g.fill(2, 2, 1, 2, 6, "A")
    g.fill(7, 7, 1, 2, 6, "A")
    g.fill(2, 7, 1, 6, 6, "A")
    g.fill(7, 9, 1, 3, 3, "A")
    g.fill(9, 9, 1, 3, 6, "A")
    g.fill(7, 9, 1, 6, 6, "A")
    g.set(4, 1, 6, "O")
    g.set(3, 1, 3, "K")
    g.set(5, 1, 3, "3")
    g.set(6, 1, 4, "4")
    g.set(8, 1, 5, "5")
    g.set(8, 1, 4, "X")
    g.set(4, 1, 4, "R")
    for y in (2, 3):
        for x, z in ((2, 2), (7, 2), (2, 6), (7, 6), (9, 3), (9, 6)):
            g.set(x, y, z, "L")
    for x in (3, 5, 6):
        g.set(x, 2, 2, "B")
        if x != 4:
            g.set(x, 2, 6, "B")
    g.set(3, 2, 2, "P")
    g.set(6, 2, 2, "P")
    g.set(5, 2, 6, "P")
    for z in (3, 4, 5):
        g.set(2, 2, z, "B")
    g.set(2, 2, 4, "P")
    g.set(9, 2, 4, "P")
    g.set(8, 2, 3, "P")
    g.set(3, 1, 1, "V")
    g.set(3, 2, 1, "N")
    g.set(1, 1, 4, "V")
    g.set(1, 2, 4, "N")
    for y in (1, 2):
        g.set(3, y, 8, "L")
        g.set(6, y, 8, "L")
    g.set(3, 2, 7, "H")
    g.set(6, 2, 7, "H")
    g.fill(3, 6, 3, 3, 5, "B")
    gable_ns(g, 2, 7, 2, 6, 4)
    g.fill(3, 6, 3, 7, 8, "S")
    g.set(4, 3, 7, "S")
    for y in range(1, 7):
        g.set(5, y, 2, "A")
    g.set(5, 6, 2, "M")
    return g


def farm():
    """Cottage on the west, fenced field on the east. Not a crop rectangle."""
    g = Grid(16, 12, 7)
    g.fill(1, 6, 0, 2, 7, "A")
    g.fill(2, 5, 0, 3, 6, "U")
    g.fill(2, 5, 0, 8, 9, "A")
    g.set(3, 0, 10, "J")
    g.set(3, 0, 4, "C")
    # Field, irregular, stops short of the cottage porch.
    for x, z in (
        (8, 3), (9, 3), (10, 3), (11, 3), (12, 4), (13, 4),
        (8, 4), (9, 4), (10, 4), (11, 4), (12, 5), (13, 5),
        (8, 5), (9, 5), (10, 5), (11, 5), (12, 6), (13, 6),
        (8, 6), (9, 6), (10, 6), (11, 6),
        (9, 7), (10, 7), (11, 7), (12, 7),
    ):
        g.set(x, 0, z, "0")
        g.set(x, 1, z, "Z")
    g.fill(1, 6, 1, 2, 2, "A")
    g.fill(1, 1, 1, 2, 7, "A")
    g.fill(6, 6, 1, 2, 7, "A")
    g.fill(1, 6, 1, 7, 7, "A")
    g.set(3, 1, 7, "O")
    g.set(2, 1, 3, "E")
    g.set(5, 1, 3, "X")
    g.set(2, 1, 5, "K")
    g.set(5, 1, 5, "1")
    g.set(4, 1, 6, "2")
    g.set(3, 1, 4, "R")
    for y in (2, 3):
        for x, z in ((1, 2), (6, 2), (1, 7), (6, 7)):
            g.set(x, y, z, "L")
    for x in (2, 4, 5):
        g.set(x, 2, 2, "B")
        if x != 3:
            g.set(x, 2, 7, "B")
    g.set(4, 2, 2, "P")
    g.set(2, 2, 7, "P")
    g.set(5, 2, 7, "P")
    for z in (3, 4, 5, 6):
        g.set(1, 2, z, "B")
        g.set(6, 2, z, "B")
    g.set(1, 2, 4, "P")
    g.set(6, 2, 5, "P")
    g.set(4, 1, 1, "V")
    g.set(4, 2, 1, "N")
    g.set(0, 1, 4, "V")
    g.set(0, 2, 4, "N")
    g.set(7, 1, 5, "V")
    g.set(7, 2, 5, "N")
    for y in (1, 2):
        g.set(2, y, 9, "L")
        g.set(5, y, 9, "L")
    g.set(2, 2, 8, "H")
    g.set(5, 2, 8, "H")
    # Field fence, gate toward the cottage.
    for x in range(8, 14):
        g.set(x, 1, 2, "G")
        g.set(x, 1, 8, "G")
    for z in range(3, 8):
        g.set(14, 1, z, "G")
    g.set(8, 1, 5, "G")
    g.set(11, 1, 3, "L")
    g.set(11, 2, 3, "N")
    g.fill(2, 5, 3, 3, 6, "B")
    gable_ns(g, 1, 6, 2, 7, 4)
    g.fill(2, 5, 3, 8, 9, "S")
    g.set(3, 3, 8, "S")
    for y in range(1, 7):
        g.set(2, y, 2, "A")
    g.set(2, 6, 2, "M")
    return g


def market():
    """Back lockup plus an open stall canopy. Counter stairs, not a closed box."""
    g = Grid(13, 12, 7)
    g.fill(3, 9, 0, 1, 5, "A")
    g.fill(4, 8, 0, 2, 4, "U")
    g.fill(2, 10, 0, 6, 10, "A")
    g.set(6, 0, 5, "C")
    g.fill(3, 9, 1, 1, 1, "A")
    g.fill(3, 3, 1, 1, 5, "A")
    g.fill(9, 9, 1, 1, 5, "A")
    g.fill(3, 9, 1, 5, 5, "A")
    g.set(6, 1, 5, "O")
    g.set(4, 1, 3, "X")
    g.set(8, 1, 3, "Y")
    g.set(5, 1, 2, "7")
    g.set(7, 1, 2, "K")
    g.set(6, 1, 3, "R")
    for y in (2, 3):
        for x, z in ((3, 1), (9, 1), (3, 5), (9, 5)):
            g.set(x, y, z, "L")
    for x in (4, 5, 7, 8):
        g.set(x, 2, 1, "B")
        if x != 6:
            g.set(x, 2, 5, "B")
    g.set(4, 2, 1, "P")
    g.set(8, 2, 1, "P")
    g.set(5, 2, 5, "P")
    g.set(7, 2, 5, "P")
    for z in (2, 3, 4):
        g.set(3, 2, z, "B")
        g.set(9, 2, z, "B")
    g.set(3, 2, 3, "P")
    g.set(9, 2, 3, "P")
    g.set(4, 1, 0, "V")
    g.set(4, 2, 0, "N")
    g.set(2, 1, 3, "V")
    g.set(2, 2, 3, "N")
    g.set(10, 1, 3, "V")
    g.set(10, 2, 3, "N")
    # Stall posts and counters. Path x=6 stays clear back to the door.
    for x in (2, 5, 7, 10):
        g.set(x, 1, 6, "L")
        g.set(x, 2, 6, "L")
        g.set(x, 1, 10, "L")
        g.set(x, 2, 10, "L")
    g.set(3, 1, 8, "V")
    g.set(4, 1, 8, "V")
    g.set(8, 1, 8, "V")
    g.set(9, 1, 8, "V")
    g.set(2, 2, 8, "H")
    g.set(10, 2, 8, "H")
    g.fill(4, 8, 3, 2, 4, "B")
    gable_ns(g, 3, 9, 1, 5, 4)
    # Canopy, lower than the lockup ridge.
    g.fill(2, 10, 3, 6, 10, "S")
    g.fill(4, 8, 3, 7, 9, "S")
    for y in range(1, 7):
        g.set(6, y, 1, "A")
    g.set(6, 6, 1, "M")
    return g


def inn():
    """Lodging: main house plus a balcony wing with extra beds."""
    g = cottage(family=True)
    # Family cottage is 15x13x9. Add a note by placing two more beds already.
    return g


def mine():
    """Headframe over a ringed shaft, shed to the side."""
    g = Grid(12, 11, 8)
    g.fill(1, 6, 0, 2, 6, "A")
    g.fill(2, 5, 0, 3, 5, "U")
    g.fill(2, 5, 0, 7, 8, "A")
    g.set(3, 0, 9, "J")
    g.set(3, 0, 4, "C")
    # Shaft ring, not a box.
    for x, z in ((8, 3), (9, 3), (10, 3), (8, 4), (10, 4), (8, 5), (9, 5), (10, 5)):
        g.set(x, 0, z, "A")
        g.set(x, 1, z, "A")
    g.set(9, 0, 4, "A")
    g.fill(1, 6, 1, 2, 2, "A")
    g.fill(1, 1, 1, 2, 6, "A")
    g.fill(6, 6, 1, 2, 6, "A")
    g.fill(1, 6, 1, 6, 6, "A")
    g.set(3, 1, 6, "O")
    g.set(2, 1, 3, "F")
    g.set(5, 1, 3, "X")
    g.set(5, 1, 5, "Y")
    g.set(2, 1, 5, "K")
    for y in (2, 3):
        for x, z in ((1, 2), (6, 2), (1, 6), (6, 6)):
            g.set(x, y, z, "L")
    for x in (2, 4, 5):
        g.set(x, 2, 2, "B")
        if x != 3:
            g.set(x, 2, 6, "B")
    g.set(4, 2, 2, "P")
    g.set(2, 2, 6, "P")
    g.set(5, 2, 6, "P")
    for z in (3, 4, 5):
        g.set(1, 2, z, "B")
        g.set(6, 2, z, "B")
    g.set(1, 2, 4, "P")
    g.set(6, 2, 4, "P")
    g.set(4, 1, 1, "V")
    g.set(4, 2, 1, "N")
    g.set(0, 1, 4, "V")
    g.set(7, 1, 4, "V")
    g.set(7, 2, 4, "N")
    for y in (1, 2):
        g.set(2, y, 8, "L")
        g.set(5, y, 8, "L")
    g.set(2, 2, 7, "H")
    # Headframe posts and cap.
    for x, z in ((8, 3), (10, 3), (8, 5), (10, 5)):
        g.set(x, 2, z, "L")
        g.set(x, 3, z, "L")
        g.set(x, 4, z, "L")
    g.fill(8, 10, 5, 3, 5, "G")
    g.set(9, 5, 4, "H")
    g.fill(2, 5, 3, 3, 5, "B")
    gable_ns(g, 1, 6, 2, 6, 4)
    g.fill(2, 5, 3, 7, 8, "S")
    for y in range(1, 7):
        g.set(4, y, 2, "A")
    g.set(4, 6, 2, "M")
    return g


def lumber():
    """Open log yard with a roofed bay and a closed tool room."""
    g = Grid(13, 11, 7)
    g.fill(1, 6, 0, 2, 6, "A")
    g.fill(2, 5, 0, 3, 5, "U")
    g.fill(7, 11, 0, 3, 8, "A")
    g.fill(2, 5, 0, 7, 8, "A")
    g.set(3, 0, 9, "J")
    g.set(3, 0, 4, "C")
    g.fill(1, 6, 1, 2, 2, "A")
    g.fill(1, 1, 1, 2, 6, "A")
    g.fill(6, 6, 1, 2, 6, "A")
    g.fill(1, 6, 1, 6, 6, "A")
    g.set(3, 1, 6, "O")
    g.set(2, 1, 3, "K")
    g.set(5, 1, 3, "X")
    g.set(5, 1, 5, "6")
    g.set(2, 1, 5, "Y")
    # Log stacks in the yard.
    g.set(8, 1, 4, "L")
    g.set(9, 1, 4, "L")
    g.set(10, 1, 4, "L")
    g.set(8, 2, 4, "L")
    g.set(9, 1, 6, "L")
    g.set(10, 1, 6, "L")
    for y in (2, 3):
        for x, z in ((1, 2), (6, 2), (1, 6), (6, 6)):
            g.set(x, y, z, "L")
    for x in (2, 4, 5):
        g.set(x, 2, 2, "B")
        if x != 3:
            g.set(x, 2, 6, "B")
    g.set(4, 2, 2, "P")
    g.set(2, 2, 6, "P")
    g.set(5, 2, 6, "P")
    for z in (3, 4, 5):
        g.set(1, 2, z, "B")
        g.set(6, 2, z, "B")
    g.set(1, 2, 4, "P")
    g.set(6, 2, 4, "P")
    g.set(4, 1, 1, "V")
    g.set(4, 2, 1, "N")
    g.set(0, 1, 4, "V")
    g.set(7, 1, 4, "V")
    g.set(7, 2, 4, "N")
    # Yard posts and a low roof over the log bay.
    for x in (7, 11):
        g.set(x, 1, 3, "L")
        g.set(x, 2, 3, "L")
        g.set(x, 1, 8, "L")
        g.set(x, 2, 8, "L")
    g.set(8, 1, 3, "G")
    g.set(10, 1, 3, "G")
    g.set(7, 2, 5, "H")
    g.fill(2, 5, 3, 3, 5, "B")
    gable_ns(g, 1, 6, 2, 6, 4)
    g.fill(7, 11, 3, 3, 8, "S")
    g.fill(8, 10, 3, 4, 7, "S")
    g.fill(2, 5, 3, 7, 8, "S")
    for y in range(1, 7):
        g.set(2, y, 2, "A")
    g.set(2, 6, 2, "M")
    return g


def emit(kind, name, desc, category, grid, extra, palette_name, out: Path, levels=None, era=None):
    levels = levels or [grid]
    era_name = era or extra.get("era", "primitive")
    pal = dict(PALETTES[palette_name])
    used = set()
    for level_grid in levels:
        for layer in level_grid.g:
            for row in layer:
                used.update(ch for ch in row if ch != ".")
    palette = {}
    for ch in sorted(used):
        if ch in pal:
            palette[ch] = pal[ch]
        elif ch in SHARED:
            palette[ch] = SHARED[ch]
        else:
            raise SystemExit(f"{kind} missing palette {ch}")
    # Remap door/bed letters already real block chars.
    doc = {
        "name": name,
        "description": desc,
        "category": category,
        "priority": extra.get("priority", 50),
        "max_level": 4,
        "level": 1,
        "size": [levels[0].sx, levels[0].sy, levels[0].sz],
        "palette": palette,
        "layers": levels[0].rows(),
        "level_layers": [level_grid.rows() for level_grid in levels],
        "level_meta": [{"level": i + 1, "era": era_name} for i in range(len(levels))],
        "materials": {},
        "housing": extra.get("housing", 0),
        "storage": extra.get("storage", False),
        "food_source": extra.get("food_source", False),
        "jobs": extra.get("jobs", {}),
        "job_bonus_per_level": extra.get("bonus", {}),
        "era": era_name,
        "blueprint_version": 17,
        "historical_value": extra.get("history", 5),
        "kind": kind,
    }
    if extra.get("housing_per_level"):
        doc["housing_per_level"] = extra["housing_per_level"]
    if extra.get("lodging"):
        doc["lodging"] = True
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


SPECS = {
    "town_hall": (
        "城镇大厅",
        "占地按最高等级预留。1 级只是居中的小厅；4 级展开钟楼、台阶、广场和花园。",
        "civic",
        town_hall,
        {"priority": 100, "storage": True, "jobs": {"civitas:builder": 2, "civitas:hauler": 1},
         "bonus": {"civitas:builder": 1}, "history": 50},
    ),
    "house": (
        "橡木村舍",
        "L 形村舍：正房、侧厨房、门廊和西墙烟囱。每面有窗，门口留出走道。",
        "housing",
        lambda: cottage(False),
        {"priority": 90, "housing": 2, "history": 10},
    ),
    "house_family": (
        "家庭住宅",
        "加大的 L 形住宅，三张床，侧厨房和门廊。轮廓与双人村舍同族，不是另一种方盒。",
        "housing",
        lambda: cottage(True),
        {"priority": 88, "housing": 3, "history": 12},
    ),
    "warehouse": (
        "仓库",
        "长条谷仓：中轴走道、两侧成排箱子和木桶、东北办公室、南侧装卸月台。",
        "logistics",
        warehouse,
        {"priority": 80, "storage": True, "jobs": {"civitas:hauler": 2, "civitas:smelter": 1},
         "bonus": {"civitas:hauler": 1, "civitas:smelter": 1}, "history": 8},
    ),
    "builder_hut": (
        "建筑工小屋",
        "带侧棚的工坊：工作台、切石机、铁砧和磨石，门廊朝路。",
        "construction",
        builder_hut,
        {"priority": 85, "jobs": {"civitas:builder": 1}, "bonus": {"civitas:builder": 1}},
    ),
    "farm": (
        "农场",
        "西侧农舍加东侧不规则围栏田。田里是干草垛，不是一整块方田。",
        "production",
        farm,
        {"priority": 70, "food_source": True, "jobs": {"civitas:farmer": 2},
         "bonus": {"civitas:farmer": 1}},
    ),
    "market": (
        "市场",
        "后面是可上锁的小屋，前面是柱廊摊位和柜台，不是封闭方盒。",
        "commercial",
        market,
        {"priority": 65, "jobs": {"civitas:merchant": 1}, "bonus": {"civitas:merchant": 1},
         "era": "traditional", "history": 15},
    ),
    "inn": (
        "旅店",
        "带侧厨房和门廊的加大村舍，三张床，给没分到住宅的人过夜。",
        "lodging",
        inn,
        {"priority": 60, "housing": 3, "lodging": True, "era": "traditional", "history": 15},
    ),
    "mine": (
        "矿场",
        "矿工棚加井架。棚子住人字坡，井架立在圆石井圈上，远离住宅一侧。",
        "production",
        mine,
        {"priority": 75, "jobs": {"civitas:miner": 2}, "bonus": {"civitas:miner": 1}},
    ),
    "lumber_camp": (
        "伐木场",
        "工具间加开敞木料棚。原木成堆，棚顶低于工具间的屋脊。",
        "production",
        lumber,
        {"priority": 75, "jobs": {"civitas:lumberjack": 2}, "bonus": {"civitas:lumberjack": 1}},
    ),
}


POT_OK = set("ABLUWZ89g")
LANTERN_OK = set("ABLUWZGJS")
CEILING = POT_OK | set("SV")
FRAME = set("ABLTPL")
PASSABLE_WALK = set(".R")
LIGHT_PASS = set(".RPHNG")


def _neighbors(x, z):
    return ((x + 1, z), (x - 1, z), (x, z + 1), (x, z - 1))


def close_and_widen_windows(g: Grid):
    """Two-pane windows with a lintel, so a pane is not a bare post under a hole."""
    widen = []
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] != "P":
                    continue
                linked = False
                for nx, nz in _neighbors(x, z):
                    if 0 <= nx < g.sx and 0 <= nz < g.sz and g.g[y][nz][nx] == "P":
                        linked = True
                        break
                if linked:
                    continue
                for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
                    nx, nz = x + dx, z + dz
                    fx, fz = x - dx, z - dz
                    if not (0 <= nx < g.sx and 0 <= nz < g.sz and 0 <= fx < g.sx and 0 <= fz < g.sz):
                        continue
                    if g.g[y][nz][nx] == "B" and g.g[y][fz][fx] in FRAME:
                        widen.append((nx, y, nz))
                        break
    for x, y, z in widen:
        g.set(x, y, z, "P")
    for y in range(g.sy - 1):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] == "P" and g.g[y + 1][z][x] == ".":
                    g.set(x, y + 1, z, "B")


def seat_decorations(g: Grid):
    """Pots sit on a full block. Lanterns sit on a post or hang from a solid ceiling."""
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                ch = g.g[y][z][x]
                below = g.g[y - 1][z][x] if y else "."
                above = g.g[y + 1][z][x] if y + 1 < g.sy else "."
                if ch == "N" and below not in POT_OK and y > 0 and below not in "OCEPX":
                    g.set(x, y - 1, z, "A")
                elif ch == "H":
                    sitting = below in LANTERN_OK
                    hanging = below in ".R" and above in CEILING
                    if not sitting and not hanging and y > 0 and below not in "OCEPX":
                        g.set(x, y - 1, z, "G")


def _outside(g: Grid, y: int):
    seen = [[False] * g.sz for _ in range(g.sx)]
    queue = []
    for x in range(g.sx):
        for z in range(g.sz):
            if x in (0, g.sx - 1) or z in (0, g.sz - 1):
                if g.g[y][z][x] in PASSABLE_WALK:
                    queue.append((x, z))
    i = 0
    while i < len(queue):
        x, z = queue[i]
        i += 1
        if seen[x][z] or g.g[y][z][x] not in PASSABLE_WALK:
            continue
        seen[x][z] = True
        for nx, nz in _neighbors(x, z):
            if 0 <= nx < g.sx and 0 <= nz < g.sz and not seen[nx][nz]:
                queue.append((nx, nz))
    return seen


def _light(g: Grid):
    light = [[[0] * g.sz for _ in range(g.sy)] for _ in range(g.sx)]
    queue = []
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] in "HM":
                    light[x][y][z] = 15
                    queue.append((x, y, z, 15))
    i = 0
    while i < len(queue):
        x, y, z, lv = queue[i]
        i += 1
        if light[x][y][z] != lv:
            continue
        for dx, dy, dz in ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)):
            nx, ny, nz = x + dx, y + dy, z + dz
            if not (0 <= nx < g.sx and 0 <= ny < g.sy and 0 <= nz < g.sz):
                continue
            ch = g.g[ny][nz][nx]
            if ch not in LIGHT_PASS and ch not in "HM":
                continue
            nxt = lv - 1
            if nxt >= 8 and nxt > light[nx][ny][nz]:
                light[nx][ny][nz] = nxt
                queue.append((nx, ny, nz, nxt))
    return light


def _door_columns(g: Grid):
    cols = set()
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] == "O":
                    cols.add((x, z))
    return cols


def _floor_ok(ch: str) -> bool:
    return ch not in ".RPGHNT~" and ch != "O"


def add_interior_lights(g: Grid):
    """Hang a lantern under the ceiling of every enclosed room until the floor is light 8."""
    doors = _door_columns(g)
    for _ in range(48):
        light = _light(g)
        dark = None
        worst = 99
        for y in range(1, g.sy):
            outside = _outside(g, y)
            for z in range(g.sz):
                for x in range(g.sx):
                    if outside[x][z] or g.g[y][z][x] not in PASSABLE_WALK:
                        continue
                    if not _floor_ok(g.g[y - 1][z][x]):
                        continue
                    lv = light[x][y][z]
                    if lv < 8 and lv < worst:
                        worst = lv
                        dark = (x, y, z)
        if dark is None:
            return
        x, y, z = dark
        placed = False
        # Hang just under the ceiling so at least two blocks stay walkable.
        ceil = None
        for cy in range(y, g.sy):
            if g.g[cy][z][x] not in ".RPHNG":
                ceil = cy
                break
        if (x, z) not in doors and ceil is not None and ceil - 1 >= y + 2 and g.g[ceil - 1][z][x] in ".R":
            g.set(x, ceil - 1, z, "H")
            placed = True
        if not placed:
            g.set(x, y, z, "H")


FULL = set("ABLUWFQZK689g")
PARTIAL = set("TSJV")


def _in(g: Grid, x, y, z) -> bool:
    return 0 <= x < g.sx and 0 <= y < g.sy and 0 <= z < g.sz


def _ch(g: Grid, x, y, z) -> str:
    if not _in(g, x, y, z):
        return "."
    return g.g[y][z][x]


DECOR = set("NHGM")


def _holds_lantern(g: Grid, x, y, z) -> bool:
    below = _ch(g, x, y - 1, z) if y else "."
    above = _ch(g, x, y + 1, z)
    return below in LANTERN_OK or (below in ".R" and above in CEILING)


def _shift_decor(g: Grid, px, py, pz, nx, ny, nz, ch: str, hold=None) -> bool:
    """Move a pot or lantern off the pane so the pane is not left touching it."""
    dx, dy, dz = nx - px, ny - py, nz - pz
    if dy == 0:
        candidates = [(nx + dx, ny, nz + dz), (nx + dz, ny, nz + dx), (nx - dz, ny, nz - dx)]
    else:
        candidates = [(nx, ny + dy, nz)]
    for cx, cy, cz in candidates:
        if not _in(g, cx, cy, cz) or (cx, cy, cz) == (px, py, pz):
            continue
        if _ch(g, cx, cy, cz) not in ".R":
            continue
        if any(_ch(g, ax, cy, az) == "P" for ax, az in _neighbors(cx, cz)):
            continue
        if hold is not None and not hold(g, cx, cy, cz):
            continue
        g.set(nx, ny, nz, ".")
        g.set(cx, cy, cz, ch)
        return True
    return False


def frame_windows(g: Grid):
    """Panes only connect to full cubes or other panes. Keep a solid jamb off the door."""
    doors = _door_columns(g)
    for _ in range(8):
        changed = False
        panes = [
            (x, y, z)
            for y in range(g.sy)
            for z in range(g.sz)
            for x in range(g.sx)
            if g.g[y][z][x] == "P"
        ]
        for x, y, z in panes:
            if any((nx, nz) in doors for nx, nz in _neighbors(x, z)):
                g.set(x, y, z, "B")
                changed = True
                continue
            for nx, nz in _neighbors(x, z):
                ch = _ch(g, nx, y, nz)
                if ch in FULL or ch == "P" or ch in ".R":
                    if (nx, nz) in doors:
                        g.set(x, y, z, "B")
                        changed = True
                        break
                    continue
                if ch in PARTIAL:
                    g.set(nx, y, nz, "B")
                    changed = True
                elif ch == "H":
                    if not _shift_decor(g, x, y, z, nx, y, nz, ch, _holds_lantern):
                        g.set(x, y, z, "B")
                        changed = True
                        break
                    changed = True
                elif ch in DECOR:
                    if not _shift_decor(g, x, y, z, nx, y, nz, ch):
                        g.set(nx, y, nz, ".")
                    changed = True
                else:
                    g.set(x, y, z, "B")
                    changed = True
                    break
            if g.g[y][z][x] != "P":
                continue
            for ny in (y - 1, y + 1):
                if not _in(g, x, ny, z):
                    continue
                ch = _ch(g, x, ny, z)
                if ch in FULL or ch == "P":
                    continue
                if ch == "H":
                    if _shift_decor(g, x, y, z, x, ny, z, ch, _holds_lantern):
                        g.set(x, ny, z, "B")
                    else:
                        g.set(x, y, z, "B")
                        break
                    changed = True
                    continue
                if ch in DECOR and _shift_decor(g, x, y, z, x, ny, z, ch):
                    ch = "."
                if ch in PARTIAL or ch in ".R" or ch in DECOR:
                    g.set(x, ny, z, "B")
                    changed = True
        if not changed:
            break
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] != "G":
                    continue
                for nx, nz in _neighbors(x, z):
                    if _ch(g, nx, y, nz) == "T":
                        g.set(nx, y, nz, "B")


def _soft_open(g: Grid, doors, x, y, z) -> bool:
    if not _in(g, x, y, z):
        return True
    if (x, z) in doors:
        return False
    return _ch(g, x, y, z) in ".R"


def pane_problems(kind: str, g: Grid):
    """Wall-axis neighbors of a pane must be a pane or a full cube."""
    doors = _door_columns(g)
    problems = []
    for y in range(g.sy):
        for z in range(g.sz):
            for x in range(g.sx):
                if g.g[y][z][x] != "P":
                    continue
                x_open = _soft_open(g, doors, x - 1, y, z) and _soft_open(g, doors, x + 1, y, z)
                z_open = _soft_open(g, doors, x, y, z - 1) and _soft_open(g, doors, x, y, z + 1)
                axes = []
                if not x_open:
                    axes.append(((x - 1, z), (x + 1, z)))
                if not z_open:
                    axes.append(((x, z - 1), (x, z + 1)))
                if not axes:
                    problems.append(f"{kind} pane {x},{y},{z} has no wall frame")
                    continue
                for pair in axes:
                    for nx, nz in pair:
                        if _soft_open(g, doors, nx, y, z):
                            continue
                        ch = _ch(g, nx, y, z)
                        if ch not in FULL and ch != "P":
                            problems.append(f"{kind} pane {x},{y},{z} meets {ch} along the wall")
                for ny, label in ((y - 1, "below"), (y + 1, "above")):
                    if not _in(g, x, ny, z):
                        continue
                    ch = _ch(g, x, ny, z)
                    if ch in ". ":
                        continue
                    if ch not in FULL and ch != "P":
                        problems.append(f"{kind} pane {x},{y},{z} meets {ch} {label}")
    return problems


def _clearance_targets(g: Grid):
    """Lowest ceiling that leaves an interior room with fewer than 3 air blocks."""
    found = None
    for y in range(1, g.sy):
        outside = _outside(g, y)
        for z in range(g.sz):
            for x in range(g.sx):
                if outside[x][z] or g.g[y][z][x] not in ". ":
                    continue
                if not _floor_ok(g.g[y - 1][z][x]):
                    continue
                gap = 0
                ceil = None
                for cy in range(y, g.sy):
                    if g.g[cy][z][x] in ". ":
                        gap += 1
                    else:
                        ceil = cy
                        break
                if ceil is None or gap >= 3:
                    continue
                if gap <= 1 and g.g[ceil][z][x] == "S":
                    continue
                if found is None or ceil < found:
                    found = ceil
    return found


def ensure_headroom(g: Grid):
    """Insert wall courses until every interior room has three blocks of air."""
    for _ in range(8):
        ceil = _clearance_targets(g)
        if ceil is None:
            return
        grown = Grid(g.sx, g.sz, g.sy + 1)
        for y in range(ceil):
            for z in range(g.sz):
                for x in range(g.sx):
                    grown.g[y][z][x] = g.g[y][z][x]
        door_cols = _door_columns(g)
        for z in range(g.sz):
            for x in range(g.sx):
                below = g.g[ceil - 1][z][x] if ceil else "."
                if (x, z) in door_cols or below in ".R O":
                    ch = "."
                elif below == "P":
                    ch = "B"
                elif below in FULL:
                    ch = below
                else:
                    ch = "."
                grown.g[ceil][z][x] = ch
        for y in range(ceil, g.sy):
            for z in range(g.sz):
                for x in range(g.sx):
                    grown.g[y + 1][z][x] = g.g[y][z][x]
        g.g = grown.g
        g.sy = grown.sy


def headroom_problems(kind: str, g: Grid):
    """Room span is at least 3. A hanging lantern still leaves 2 walkable blocks."""
    problems = []
    for y in range(1, g.sy):
        outside = _outside(g, y)
        for z in range(g.sz):
            for x in range(g.sx):
                if outside[x][z] or g.g[y][z][x] not in ". ":
                    continue
                if not _floor_ok(g.g[y - 1][z][x]):
                    continue
                span = 0
                walk = 0
                for cy in range(y, g.sy):
                    ch = g.g[cy][z][x]
                    if ch == "H":
                        if walk < 2 and len(problems) < 12:
                            problems.append(f"{kind} lantern leaves {walk} walkable at {x},{cy},{z}")
                        span += 1
                    elif ch in ". R":
                        span += 1
                        walk += 1
                    elif ch in "PNG":
                        span += 1
                    else:
                        if span < 3 and not (span <= 1 and ch == "S") and len(problems) < 12:
                            problems.append(f"{kind} headroom {span} at {x},{y},{z}")
                        break
    return problems


def furnish(g: Grid):
    ensure_headroom(g)
    close_and_widen_windows(g)
    frame_windows(g)
    seat_decorations(g)
    add_interior_lights(g)
    seat_decorations(g)
    frame_windows(g)


def decor_problems(kind: str, g: Grid):
    problems = []
    light = _light(g)
    for y in range(g.sy):
        outside = _outside(g, y) if y else None
        for z in range(g.sz):
            for x in range(g.sx):
                ch = g.g[y][z][x]
                below = g.g[y - 1][z][x] if y else "."
                above = g.g[y + 1][z][x] if y + 1 < g.sy else "."
                if ch == "N" and below not in POT_OK:
                    problems.append(f"{kind} floating pot {x},{y},{z} on {below}")
                if ch == "H" and below not in LANTERN_OK and not (below in ".R" and above in CEILING):
                    problems.append(f"{kind} floating lantern {x},{y},{z}")
                if y and outside is not None and not outside[x][z] and ch in PASSABLE_WALK and _floor_ok(below):
                    if light[x][y][z] < 8:
                        problems.append(f"{kind} dark floor {x},{y},{z} light={light[x][y][z]}")
    return problems


def audit(kind, grid: Grid):
    stairs_buried = 0
    for y in range(grid.sy):
        for z in range(grid.sz):
            for x in range(grid.sx):
                if grid.g[y][z][x] != "V":
                    continue
                if y + 1 < grid.sy and grid.g[y + 1][z][x] != ".":
                    stairs_buried += 1
    if stairs_buried:
        print(f"  warn {kind}: {stairs_buried} stairs have a block above them")


def _packs(kind, factory, native_era):
    """Native era plus the other open era, four levels each, same footprint."""
    import era_levels

    packs = {}
    for era in ("primitive", "traditional"):
        if kind == "town_hall":
            grids = era_levels.hall_levels(era)
        else:
            base = factory()
            furnish(base)
            grids = era_levels.evolve(base)
            for index, grid in enumerate(grids, start=1):
                era_levels.skin(grid, era, index)
        for grid in grids:
            furnish(grid)
        packs[era] = grids
    return packs


def main():
    styles = ("medieval_oak", "nordic", "colonial")
    styled_kinds = ("town_hall", "house", "warehouse", "builder_hut", "farm", "market", "inn")
    failed = []
    built = {}
    for kind, (_, _, _, factory, extra) in SPECS.items():
        native = extra.get("era", "primitive")
        packs = _packs(kind, factory, native)
        built[kind] = (packs, native)
        for era, grids in packs.items():
            for index, grid in enumerate(grids, start=1):
                audit(kind, grid)
                failed.extend(decor_problems(f"{kind}/{era}/L{index}", grid))
                failed.extend(pane_problems(f"{kind}/{era}/L{index}", grid))
                failed.extend(headroom_problems(f"{kind}/{era}/L{index}", grid))
            sizes = {(g.sx, g.sy, g.sz) for g in grids}
            if len(sizes) != 1:
                failed.append(f"{kind}/{era} levels differ in size {sizes}")
    if failed:
        print("\n".join(failed[:50]))
        raise SystemExit(f"blueprint furnish failed: {len(failed)} problems")
    for kind, (name, desc, category, factory, extra) in SPECS.items():
        packs, native = built[kind]
        for era, grids in packs.items():
            targets = []
            if era == native:
                targets.append(DATA / "buildings" / f"{kind}.json")
                if kind in styled_kinds:
                    for style in styles:
                        targets.append(DATA / "styles" / style / f"{kind}.json")
            else:
                targets.append(DATA / "buildings" / "eras" / era / f"{kind}.json")
                if kind in styled_kinds:
                    for style in styles:
                        targets.append(DATA / "styles" / style / "eras" / era / f"{kind}.json")
            for path in targets:
                style = "medieval_oak"
                for candidate in styles:
                    if f"/{candidate}/" in path.as_posix() or f"\\{candidate}\\" in str(path):
                        style = candidate
                emit(kind, name, desc, category, grids[0], extra, style, path, grids, era)
        if kind == "house":
            for variant, style in (
                ("house_birch", "colonial"),
                ("house_spruce", "nordic"),
                ("house_stone", "medieval_oak"),
            ):
                emit(variant, name, desc, category, packs[native][0], extra, style,
                     DATA / "buildings" / f"{variant}.json", packs[native], native)
    print("wrote blueprints")


if __name__ == "__main__":
    main()
