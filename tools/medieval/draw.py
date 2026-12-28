"""Author v27 layouts from the frozen R230 survey. Coordinates here are (x, z, y).
Only copy the floor plan and service positions. Roof courses, framed walls, exterior
work areas and level-specific details are drawn in the individual workshops.
"""
import json
import string
from itertools import product
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "src/main/resources"
SURVEY = ROOT / "civitas-legacy/r230"
DATA = ROOT / "data/civitas"
DIRS = ((1, 0), (-1, 0), (0, 1), (0, -1))


def span(a, b):
    return range(a, b + 1)


def rect(a, b, n, s):
    return product(span(a, b), span(n, s))


def decode(d, i=0):
    return {(x, z, y): d["palette"][c].removeprefix("minecraft:")
            for y, layer in enumerate(d["level_layers"][i])
            for z, row in enumerate(layer) for x, c in enumerate(row) if c not in ". _"}


class Plot:
    def __init__(self, data, path, tier):
        self.k = data["kind"]
        self.description = data["description"]
        self.path, self.t = path, tier
        self.w, _, self.d = data["size"]
        self.ax, self.az = (data["anchor"][k] for k in "xz")
        self.old = decode(data)
        self.v = {}
        self.post = self.pick("oak_log", "spruce_log", "dark_oak_log", "dark_oak_log")
        self.wall = self.pick("oak_planks", "stripped_birch_log", "white_terracotta", "calcite")
        self.stone = self.pick("cobblestone", "stone_bricks", "stone_bricks", "polished_andesite")
        self.wood = self.pick("oak_planks", "spruce_planks", "oak_planks", "dark_oak_planks")
        self.tile = self.pick("spruce_planks", "dark_oak_planks", "bricks", "deepslate_tiles")
        self.trim = self.pick("spruce_slab", "dark_oak_slab", "brick_slab", "deepslate_tile_slab")
        self.cap = self.pick("oak_log", "dark_oak_log", "stone_bricks", "chiseled_stone_bricks")
        self.inlay = self.pick("oak_planks", "spruce_planks", "terracotta", "yellow_terracotta")
        self.window = "glass" if tier < 4 else "yellow_stained_glass"

    def pick(self, *palette):
        return palette[self.t-1]

    def put(self, x, z, y, m):
        assert 0 <= x < self.w and 0 <= z < self.d and y >= 0, (self.k, x, z, y)
        if m:
            self.v[x, z, y] = m
        else:
            self.v.pop((x, z, y), None)

    def at(self, x, z, y):
        return self.v.get((x, z, y), "")

    def post_at(self, x, z, lo, hi, m=None):
        for y in span(lo, hi):
            self.put(x, z, y, m or self.post)

    def pad(self, a, b, n, s, y, m):
        for x, z in rect(a, b, n, s):
            self.put(x, z, y, m)

    def rim(self, a, b, n, s, y, m):
        for x, z in rect(a, b, n, s):
            if x in (a, b) or z in (n, s):
                self.put(x, z, y, m)

    def survey(self, top=3):
        for (x, z, y), m in self.old.items():
            if y <= top:
                self.put(x, z, y, "glass" if m == "glass_pane" else m)

    def frame(self, a, b, n, s, top=4, bays=4):
        """Timber bents sit on a masonry sill. Never move the threshold or a fixture."""
        for x, z in rect(a, b, n, s):
            if x not in (a, b) and z not in (n, s):
                continue
            along, width = (x-a, b-a) if z in (n, s) else (z-n, s-n)
            stud = along in (0, width) or (self.t >= 2 and min(along, width-along) % bays == 0)
            for y in span(1, top):
                m = self.at(x, z, y)
                if "glass" in m:
                    self.put(x, z, y, self.window if y > 2 else "glass")
                elif m.endswith(("_planks", "_log", "_concrete", "_terracotta")) or m in (
                        "bricks", "cobblestone", "stone_bricks", "smooth_stone") or y >= 4 and not m:
                    material = self.stone if y == 1 else self.post if stud or y == top else self.wall
                    if y == 3 and self.t == 4 and abs(2*along-width) <= 1:
                        material = self.cap
                    self.put(x, z, y, material)

    def roof(self, a, b, n, s, h=5, shape="gable", axis="z", tile=None, slope=1):
        """Rafters and stepped eaves. hip, half-hip and gable may intersect at valleys."""
        tile = tile or self.tile
        for x, z in rect(a, b, n, s):
            u, v = min(x-a, b-x), min(z-n, s-z)
            mid = abs(2*x-a-b)
            if axis == "x":
                u, v, mid = v, u, abs(2*z-n-s)
            run = min(u, v) if shape == "hip" else min(u, v+2) if shape == "half" else u
            rise = (run+slope-1)//slope
            top = h + rise
            edge = v == 0 and shape != "hip"
            if edge:
                for y in range(h, top):
                    if y == h or mid <= 1:
                        m = self.post
                    elif mid <= 4 and self.t >= 2:
                        m = self.window
                    else:
                        m = self.wall
                    if not self.at(x, z, y):
                        self.put(x, z, y, m)
            if rise and not self.at(x, z, top-1):
                self.put(x, z, top-1, tile)
            self.put(x, z, top, self.post if edge and self.t > 1 else tile)
            if mid <= 1 and run == u and self.t >= 2 and shape != "hip":
                self.put(x, z, top+1, self.cap if v == 0 and self.t >= 3 else self.trim)

    def peak(self, x, z):
        return max((y for i, j, y in self.v if (i, j) == (x, z)), default=-1)

    def flue(self, x, z, start, height, double=False):
        for i in range(1 + double):
            self.post_at(x+i, z, start, height-1, "bricks" if self.t >= 2 else self.stone)
            self.put(x+i, z, height, self.cap if self.t >= 3 else self.stone)
            if self.t >= 3:
                self.put(x+i, z, height+1, "brick_wall")

    def turret(self, x, z, base, neck=2, tile=None):
        """Three-wide illuminated ridge vent with four timber uprights and finial."""
        for i, j in rect(x-1, x+1, z-1, z+1):
            self.put(i, j, base, self.stone)
            self.post_at(i, j, base+1, base+neck, self.post if i != x and j != z else self.window)
        self.roof(x-1, x+1, z-1, z+1, base+neck+1, "hip", tile=tile)
        self.put(x, z, base+neck+3, self.cap)
        if self.t >= 4:
            self.put(x, z, base+neck+4, "stone_brick_wall")

    def lamp(self, x, z, y=3):
        if not self.at(x, z, y+1):
            self.put(x, z, y+1, self.post)
        self.put(x, z, y, "lantern")

    def close_joints(self, low=5):
        # A shallow pocket between two stepped roofs is a joint, not an attic floor.
        for y in range(low, max(y for x, z, y in self.v)):
            air = {(x, z) for x, z in rect(0, self.w-1, 0, self.d-1) if not self.at(x, z, y)}
            queue = [(x, z) for x, z in air if x in (0, self.w-1) or z in (0, self.d-1)]
            air.difference_update(queue)
            for x, z in queue:
                for dx, dz in DIRS:
                    p = x+dx, z+dz
                    if p in air:
                        queue.append(p)
                        air.remove(p)
            for x, z in sorted(air):
                if self.at(x, z, y-1) not in ("", "lantern", "torch", "potted_poppy", "chest") and (self.at(x, z, y+1) or self.at(x, z, y+2)):
                    self.put(x, z, y, self.post)


def encode(d, grids, description):
    blocks = {m for grid in grids for m in grid.values()}
    symbols = {v.removeprefix("minecraft:"): k for k, v in d["palette"].items()
               if v.removeprefix("minecraft:") in blocks}
    chars = iter(c for c in string.ascii_letters+string.digits+"!#%&()*+,-/:;<=>?@[]^{}~"
                 if c not in symbols.values() and c not in "C$")
    for m in sorted(blocks - symbols.keys()):
        symbols[m] = next(chars)
    w, h, depth = d["size"]
    h = max(h, 1 + max(y for grid in grids for x, z, y in grid))
    layers = [[["".join(symbols.get(grid.get((x, z, y)), ".") for x in range(w))
                for z in range(depth)] for y in range(h)] for grid in grids]
    palette = {k: m if ":" in m else "minecraft:"+m for m, k in sorted(symbols.items(), key=lambda p: p[1])}
    d.update(size=[w, h, depth], blueprint_version=27, open_plot=True, description=description, palette=palette,
             layers=layers[0], level_layers=layers)
    return d


def build(draw, kinds, check=False):
    for file in sorted(SURVEY.rglob("*.json")):
        if file.stem not in kinds:
            continue
        rel = file.relative_to(SURVEY)
        d = json.loads(file.read_text(encoding="utf8"))
        grids = []
        for tier in range(1, 5):
            g = Plot(d, rel, tier)
            description = draw(g)
            for (x, z, y), m in list(g.v.items()):
                if m == "lantern" and not g.at(x, z, y-1) and not g.at(x, z, y+1):
                    # Tie suspended lights to the nearest roof course.
                    higher = [j for j in range(y+2, y+9) if g.at(x, z, j)]
                    if higher:
                        g.post_at(x, z, y+1, min(higher)-1)
            g.close_joints(low=3)
            assert g.at(g.ax, g.az, 1) == g.old[g.ax, g.az, 1]
            grids.append(g.v)
        result = encode(d, grids, description)
        target = DATA / rel
        if check:
            assert result == json.loads(target.read_text(encoding="utf8")), rel
        else:
            target.write_text(json.dumps(result, ensure_ascii=False, indent=2)+"\n", encoding="utf8")
