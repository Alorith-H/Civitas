"""Static checks that mirror the hard blueprint rules."""
import json
from pathlib import Path

ROOT = Path("src/main/resources/data/civitas")
BLOCKING = set("KFXDYQ34567")  # crafting, furnace, chest, lectern, bookshelf, bell, tools
files = list(ROOT.rglob("*.json"))
failed = 0
for path in files:
    if path.name == "pack.json" or "jobs" in path.parts or "planning" in path.parts:
        continue
    data = json.loads(path.read_text(encoding="utf-8"))
    if "layers" not in data:
        continue
    layers = data["layers"]
    sx, sy, sz = data["size"]
    errors = []
    if len(layers) != sy:
        errors.append("height")
    palette = set(data["palette"])
    cores = 0
    doors = []
    for y, layer in enumerate(layers):
        if len(layer) != sz:
            errors.append(f"depth y={y}")
            continue
        for z, row in enumerate(layer):
            if len(row) != sx:
                errors.append(f"width y={y} z={z} {len(row)}")
                continue
            for x, ch in enumerate(row):
                if ch in ". ":
                    continue
                if ch == "C":
                    cores += 1
                    continue
                if ch not in palette:
                    errors.append(f"char {ch} at {x},{y},{z}")
                if ch == "O":
                    doors.append((x, y, z))
    if cores != 1:
        errors.append(f"cores={cores}")
    if not doors:
        errors.append("no door")
    for x, y, z in doors:
        if y + 1 < sy and layers[y + 1][z][x] not in ". ":
            errors.append(f"door blocked above {x},{y},{z} by {layers[y + 1][z][x]}")
        for dx, dz in ((0, 1), (0, -1), (1, 0), (-1, 0)):
            nx, nz = x + dx, z + dz
            if 0 <= nx < sx and 0 <= nz < sz and layers[y][nz][nx] in BLOCKING:
                errors.append(f"furniture blocks door at {nx},{nz}")
    # every side of the enclosed mass should show a window somewhere
    glass = {"P"}
    sides = {"N": False, "S": False, "W": False, "E": False}
    for y, layer in enumerate(layers):
        for z, row in enumerate(layer):
            for x, ch in enumerate(row):
                if ch not in glass:
                    continue
                if z == 0 or (z > 0 and layer[z - 1][x] in ". "):
                    sides["N"] = True
                if z == sz - 1 or (z + 1 < sz and layer[z + 1][x] in ". "):
                    sides["S"] = True
                if x == 0 or (x > 0 and row[x - 1] in ". "):
                    sides["W"] = True
                if x == sx - 1 or (x + 1 < sx and row[x + 1] in ". "):
                    sides["E"] = True
    missing = [k for k, ok in sides.items() if not ok]
    if missing:
        errors.append("windows missing " + ",".join(missing))
    if errors:
        failed += 1
        print(path.relative_to(ROOT), errors)
print("failed", failed, "of", len(files))
