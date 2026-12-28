"""Check the authoring contract in docs/roadmap-assets/catalog.csv (Python 3.9+).

Pass --client-jar with the 1.21.1 client or NeoForge client-extra jar to verify
vanilla names against local resources. No network, game directory or save writes.
"""
import argparse
import csv
import json
import math
import re
import zipfile
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RESOURCES = ROOT / "src/main/resources"
DATA = RESOURCES / "data/civitas"
ASSETS = RESOURCES / "assets/civitas"
REGISTRY = ROOT / "src/main/java/com/civitas/registry/CivitasRegistry.java"
CATALOG = ROOT / "docs/roadmap-assets/catalog.csv"
ERAS = ["primitive", "traditional", "industrial", "modern"]
DIRS = [(0, 1), (0, -1), (1, 0), (-1, 0)]
TOOLS = set(("crafting_table furnace smoker blast_furnace stonecutter grindstone loom smithing_table "
             "cartography_table anvil lectern chest composter fletching_table cauldron").split())


def unique(pairs):
    result = dict(pairs)
    assert len(result) == len(pairs), "duplicate JSON key"
    return result


def read(path):
    return json.loads(path.read_text(encoding="utf8"), object_pairs_hook=unique)


def rotate(x, z, w, d, turn):
    return ((x, z), (z, w-1-x), (w-1-x, d-1-z), (d-1-z, x))[turn]


def station(kind, height, name, vanilla):
    key = kind + "_station"
    ref = "civitas:block/" + key
    states = read(ASSETS / "blockstates" / (key + ".json"))["variants"]
    assert len(states) == 4
    for index, side in enumerate(["north", "east", "south", "west"]):
        state = states["facing=" + side]
        assert state["model"] == ref and state.get("y", 0) == index * 90
    assert read(ASSETS / "models/item" / (key + ".json"))["parent"] == ref
    loot = read(DATA / "loot_table/blocks" / (key + ".json"))
    assert loot["pools"][0]["entries"] == [dict(type="minecraft:item", name="civitas:" + key)]
    for lang in ("zh_cn", "en_us"):
        label = read(ASSETS / "lang" / (lang + ".json"))["block.civitas." + key]
        assert label.strip() and (lang == "en_us" or name == label)
    model = read(ASSETS / "models/block" / (key + ".json"))
    assert model["parent"] == "minecraft:block/block" and model["textures"]["particle"]
    for texture in model["textures"].values():
        assert texture.startswith("minecraft:block/")
        if vanilla:
            assert "assets/minecraft/textures/" + texture[10:] + ".png" in vanilla, texture
    elements = model["elements"]
    assert math.ceil(max(box["to"][1] for box in elements)) == height <= 16
    for box in elements:
        assert len(box["from"]) == len(box["to"]) == 3
        assert all(0 <= start < end <= 16 for start, end in zip(box["from"], box["to"]))
        assert set(box["faces"]) == {"north", "south", "east", "west", "up", "down"}
        for side in box["faces"].values():
            assert side["texture"].startswith("#") and side["texture"][1:] in model["textures"]
    return tuple(sorted(tuple(b["from"] + b["to"]) for b in elements))


def fixtures(blocks):
    """Mirror TownStructures.isPlayerFixture for the types used in this set."""
    protected = {"chest", "barrel", "lectern", "anvil", "brewing_stand", "crafting_table",
                 "furnace", "smoker", "blast_furnace", "enchanting_table"}
    return {pos: b for pos, b in blocks.items() if b.removeprefix("minecraft:") in protected
            or b.endswith(("_door", "_bed", "_station", "_sign", "_banner"))}


def material_bill(blocks, *, delta=False):
    """Match BuildingType.requiredItemFor and collectBuildMaterials on these palettes."""
    bill = Counter()
    for block in blocks.values():
        if block.startswith("civitas:"):
            block = "minecraft:lectern"
        elif block == "minecraft:water":
            block = "minecraft:water_bucket"
        elif block == "minecraft:farmland":
            block = "minecraft:dirt"
        elif block == "minecraft:wheat":
            block = "minecraft:wheat_seeds"
        elif block == "minecraft:carrots":
            block = "minecraft:carrot"
        elif block == "minecraft:potted_poppy":
            block = "minecraft:flower_pot"
            bill["minecraft:poppy"] += 1
        assert block.startswith("minecraft:") and block != "minecraft:air"
        bill[block] += 1
    if not delta:
        assert bill["minecraft:lectern"] >= 1
    assert sum(bill.values()) == len(blocks) + list(blocks.values()).count("minecraft:potted_poppy")
    return bill


def accessible(blocks, w, d, anchor, kind):
    """Reserve door uppers and bed heads, then flood two-block-clear walking cells."""
    def at(x, y, z):
        return blocks.get((x, y, z), "").removeprefix("minecraft:")

    gate = w//2, d-1
    doors, heads, beds, targets = set(), set(), set(), set()
    for x, y, z in blocks:
        b = at(x, y, z)
        if b.endswith("_door"):
            assert y == 1 and not at(x, 2, z) and at(x, 0, z)
            assert not at(x, 1, z+1) and not at(x, 2, z+1)
            doors.add((x, z))
            gate = (x, d-1)
        if b.endswith("_bed"):
            beds.add((x, z))
            assert y == 1 and at(x, 0, z) and not at(x, 2, z)
            head = next((x+i, z+j) for i, j in DIRS if not at(x+i, y, z+j))
            assert head not in heads and at(head[0], 0, head[1]) and not at(head[0], 2, head[1])
            heads.add(head)
        if b == "water":
            # All four sides of every water surface are bounded at that height.
            assert all(at(x+i, y, z+j) for i, j in DIRS), ("spill", x, y, z)
        if b == "ladder":
            assert at(x, y, z-1)
        if b == "lantern":
            below, above = at(x, y-1, z), at(x, y+1, z)
            support = below or above
            assert support and not support.endswith("_leaves"), ("lantern support", x, y, z)
        if y == 1 and b in TOOLS:
            targets.add((x, z, b))
        if b == "chest":
            assert not at(x, y+1, z), "blocked lid"
    assert len(doors) <= 1 and gate == (w//2, d-1)
    clear = {(x, z) for x in range(w) for z in range(d)
             if at(x, 0, z) not in {"", "water"} and (x, z) not in heads and
             ((x, z) in doors or (not at(x, 1, z) or at(x, 1, z).endswith("_fence_gate")) and not at(x, 2, z))}
    assert gate in clear
    reached, queue = {gate}, [gate]
    for x, z in queue:
        for i, j in DIRS:
            p = x+i, z+j
            if p in clear and p not in reached:
                reached.add(p)
                queue.append(p)
    assert (anchor[0], anchor[2]-1) in reached, "station approach"
    assert doors <= reached
    assert all((x, z-1) in reached for x, z in doors)
    for x, z, label in list(targets) + [(x, z, "bed") for x, z in beds]:
        assert any((x+i, z+j) in reached for i, j in DIRS), ("unreachable", label, x, z)
    if kind in {"bridge", "city_gate", "waystation"}:
        assert all((w//2, z) in reached for z in range(d)), "through route"
    if kind in {"city_wall", "watchtower"}:
        ladder = [(x, y, z) for x, y, z in blocks if at(x, y, z) == "ladder"]
        x, top, z = max(ladder, key=lambda p: p[1])
        assert sorted(ladder) == [(x, k, z) for k in range(1, top+1)]
        assert any((x+i, z+j) in reached for i, j in DIRS), "ladder approach"
        assert not at(x, top+1, z) and not at(x, top+2, z)
        assert any(at(x+i, top, z+j) and not at(x+i, top+1, z+j) and not at(x+i, top+2, z+j)
                   for i, j in DIRS), "ladder exit"


def connected(blocks):
    """Every component must have a face-connected path to ground."""
    queue = [p for p in blocks if p[1] == 0]
    floating = set(blocks).difference(queue)
    for x, y, z in queue:
        for p in [(x+i, y, z+j) for i, j in DIRS] + [(x, y+1, z), (x, y-1, z)]:
            if p in floating:
                floating.remove(p)
                queue.append(p)
    assert not floating, ("detached", len(floating), [(p, blocks[p]) for p in sorted(floating)[:2]])


def inspect(row, specs, vanilla, geometries, models, errors, totals):
    kind = row["kind"]
    data = read(DATA / "buildings" / (kind + ".json"))
    assert data["name"] == row["name"] and data["kind"] == kind
    assert data["open_plot"] and data["blueprint_version"] == 27
    assert data["category"] in {"logistics", "food", "production", "civic", "commercial", "transport"}
    assert data["storage"] == (kind == "warehouse_branch")
    assert data["housing"] == 0 and not data["jobs"] and not data["job_bonus_per_level"]
    assert data["materials"] == {} and data["level"] == 1
    w, h, d = data["size"]
    assert (w, d) == (int(row["width"]), int(row["depth"]))
    origin = int(row["origin_x"]), 0, int(row["origin_z"])
    anchor = int(row["station_x"]), 1, int(row["station_z"])
    for key, coord in [("origin", origin), ("anchor", anchor)]:
        assert data[key] == dict(zip("xyz", coord))
    palette = data["palette"]
    assert {b for b in palette.values() if not b.startswith("minecraft:")} == {"civitas:" + kind + "_station"}
    assert palette["$"] == "civitas:" + kind + "_station"
    assert all(len(k) == 1 and k not in "._ C" for k in palette)
    if vanilla:
        for block in palette.values():
            if block.startswith("minecraft:"):
                assert "assets/minecraft/blockstates/" + block[10:] + ".json" in vanilla, block
    shape = station(kind, specs[kind], row["station_name"], vanilla)
    assert shape not in models, "duplicate station geometry"
    models.add(shape)
    layers = data["level_layers"]
    assert len(layers) == data["max_level"] == 4 and data["layers"] == layers[0]
    assert data["era"] == ERAS[0] and data["level_meta"] == [dict(level=i+1, era=e) for i,e in enumerate(ERAS)]
    used, previous = set(), {}
    for level, grid in enumerate(layers, 1):
        try:
            assert len(grid) == h and all(len(layer) == d for layer in grid)
            assert all(len(line) == w for layer in grid for line in layer)
            raw = {(x, y, z): glyph for y, layer in enumerate(grid)
                   for z, line in enumerate(layer) for x, glyph in enumerate(line) if glyph != "."}
            used.update(raw.values())
            blocks = {p: palette[glyph] for p, glyph in raw.items()}
            assert [p for p, glyph in raw.items() if glyph == "$"] == [anchor]
            assert origin in blocks and (anchor[0], 0, anchor[2]) in blocks
            geom = (w, d, frozenset(blocks))
            assert geom not in geometries, "duplicate structural occupancy"
            geometries.add(geom)
            assert previous.setdefault("fixtures", fixtures(blocks)) == fixtures(blocks), "protected fixture moved"
            # A pair of lantern posts at the far end of the dock uses vertical spruce fences.
            for (x, y, z), block in blocks.items():
                if y != 1 or x not in {0, w-1} and z not in {0, d-1}:
                    continue
                if block.endswith(("_fence", "_fence_gate", "_wall")):
                    assert kind == "dock" and z == 0 and x in {7, 11} and (
                        blocks[x, 3, z] == "minecraft:lantern"), "unwanted boundary fence"
            counts = Counter(blocks.values())
            if kind == "quarry":
                assert counts["minecraft:stonecutter"] == 4
                assert all(counts["minecraft:" + b] for b in ("stone", "stone_bricks", "stone_brick_slab"))
                assert not counts["minecraft:water"] and not counts["minecraft:lava"]
            bill = material_bill(blocks)
            if vanilla:
                for item in bill:
                    assert "assets/minecraft/models/item/" + item[10:] + ".json" in vanilla, item
            totals[kind, level] = bill
            for face in range(4):
                rw, rd = (w, d) if face % 2 == 0 else (d, w)
                def turn(p):
                    x, y, z = p
                    a, b = rotate(x, z, w, d, face)
                    assert 0 <= a < rw and 0 <= b < rd and 0 <= y < h
                    assert rotate(a, b, rw, rd, -face % 4) == (x, z)
                    return a, y, b
                rotated = {turn(p): block for p, block in blocks.items()}
                assert len(rotated) == len(blocks) and rotated[turn(anchor)] == palette["$"]
                fixed = rw, rd, turn(origin), turn(anchor)
                assert previous.setdefault(face, fixed) == fixed
            connected(blocks)
            accessible(blocks, w, d, anchor, kind)
        except Exception as exc:
            errors.append(f"{kind} L{level} {type(exc).__name__} {exc}")
    assert used == set(palette), "unused palette entries"


def main():
    if not __debug__:
        raise SystemExit("Run without -O")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client-jar", type=Path)
    parser.add_argument("--materials", type=Path, help="optional full per-level quantities as CSV")
    args = parser.parse_args()
    vanilla = None
    if args.client_jar:
        with zipfile.ZipFile(args.client_jar) as jar:
            vanilla = set(jar.namelist())
            assert "assets/minecraft/blockstates/stone.json" in vanilla
    with CATALOG.open(encoding="utf8") as source:
        rows = list(csv.DictReader(source))
    assert len(rows) == len({r["kind"] for r in rows}) == 41
    pairs = re.findall(r'\{"([a-z_]+)", "(\d+)"\}', REGISTRY.read_text(encoding="utf8"))
    specs = {key: int(h) for key, h in pairs}
    assert len(pairs) == len(specs)
    assert {k + "_station" for k in specs} == {
        p.stem + ("" if p.stem == "police_station" else "_station")
        for p in (DATA / "buildings").glob("*.json")}
    errors, geometries, models, totals = [], set(), set(), {}
    for row in rows:
        try:
            inspect(row, specs, vanilla, geometries, models, errors, totals)
        except Exception as exc:
            errors.append(f"{row['kind']} {type(exc).__name__} {exc}")
    if errors:
        raise SystemExit("\n".join(errors))
    if args.materials:
        with args.materials.open("w", newline="", encoding="utf8") as target:
            writer = csv.writer(target, lineterminator="\n")
            writer.writerow(["kind", "level", "era", "item", "count"])
            for (kind, level), bill in totals.items():
                for item, count in sorted(bill.items()):
                    writer.writerow([kind, level, ERAS[level-1], item, count])
    print(f"PASS {len(models)} stations, {len(geometries)} levels, {len(totals)*4} rotations, "
          f"{len(specs)} registered types, vanilla jar={'checked' if vanilla else 'not provided'}")


if __name__ == "__main__":
    main()
