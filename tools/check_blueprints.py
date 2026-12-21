"""Static checks that mirror the hard blueprint rules, including every level."""
import json
from pathlib import Path

ROOT = Path("src/main/resources/data/civitas")
BLOCKING = set("KFXDYQ34567")  # crafting, furnace, chest, lectern, bookshelf, bell, tools


def check_layers(data, layers, label):
    sx, sy, sz = data["size"]
    prefix = (label + " ") if label else ""
    errors = []
    if len(layers) != sy:
        errors.append(prefix + "height")
    palette = set(data["palette"])
    anchor = data.get("anchor")
    doors = []
    for y, layer in enumerate(layers):
        if len(layer) != sz:
            errors.append(f"{prefix}depth y={y}")
            continue
        for z, row in enumerate(layer):
            if len(row) != sx:
                errors.append(f"{prefix}width y={y} z={z} {len(row)}")
                continue
            for x, ch in enumerate(row):
                if ch in ". ":
                    continue
                if ch == "C":
                    errors.append(f"{prefix}legacy C character at {x},{y},{z}")
                if ch not in palette:
                    errors.append(f"{prefix}char {ch} at {x},{y},{z}")
                if ch == "O":
                    doors.append((x, y, z))
    if not anchor or not all(k in anchor for k in ("x", "y", "z")):
        errors.append(prefix + "missing functional anchor")
    elif not (0 <= anchor["x"] < sx and 0 <= anchor["y"] < sy and 0 <= anchor["z"] < sz):
        errors.append(prefix + "anchor outside blueprint")
    if not doors:
        errors.append(f"{prefix}no door")
    for x, y, z in doors:
        if y + 1 < sy and layers[y + 1][z][x] not in ". ":
            errors.append(f"{prefix}door blocked above {x},{y},{z} by {layers[y + 1][z][x]}")
        for dx, dz in ((0, 1), (0, -1), (1, 0), (-1, 0)):
            nx, nz = x + dx, z + dz
            if 0 <= nx < sx and 0 <= nz < sz and layers[y][nz][nx] in BLOCKING:
                errors.append(f"{prefix}furniture blocks door at {nx},{nz}")
    glass = {"P"}
    sides = {"N": False, "S": False, "W": False, "E": False}
    for layer in layers:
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
        errors.append(prefix + "windows missing " + ",".join(missing))
    return errors


files = list(ROOT.rglob("*.json"))
failed = 0
for path in files:
    if path.name == "pack.json" or "jobs" in path.parts or "planning" in path.parts:
        continue
    data = json.loads(path.read_text(encoding="utf-8"))
    if "layers" not in data:
        continue
    errors = []
    if "era" not in data or "level" not in data:
        errors.append("missing era or level")
    meta = data.get("level_meta") or []
    if data.get("max_level", 1) > 1 and len(meta) != data["max_level"]:
        errors.append("level_meta count")
    for entry in meta:
        if "era" not in entry or "level" not in entry:
            errors.append("level_meta entry missing era or level")
    errors.extend(check_layers(data, data["layers"], ""))
    for index, layers in enumerate(data.get("level_layers") or [], start=1):
        errors.extend(check_layers(data, layers, f"L{index}"))
    if errors:
        failed += 1
        print(path.relative_to(ROOT), errors[:8])
print("failed", failed, "of", len(files))
