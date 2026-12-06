#!/usr/bin/env python3
"""Validate Civitas building JSON blueprints: size, cores, rectangle layers."""
from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "src" / "main" / "resources" / "data" / "civitas" / "buildings"


def main() -> int:
    errors = 0
    for path in sorted(ROOT.glob("*.json")):
        data = json.loads(path.read_text(encoding="utf-8"))
        layers = data["layers"]
        size_y = len(layers)
        size_z = len(layers[0])
        size_x = len(layers[0][0])
        declared = data.get("size")
        if declared != [size_x, size_y, size_z]:
            print(f"FAIL {path.name}: size {declared} != {size_x}x{size_y}x{size_z}")
            errors += 1
            continue
        cores = 0
        for y, layer in enumerate(layers):
            if len(layer) != size_z:
                print(f"FAIL {path.name}: layer {y} depth {len(layer)} != {size_z}")
                errors += 1
            for z, row in enumerate(layer):
                if len(row) != size_x:
                    print(f"FAIL {path.name}: layer {y} row {z} width {len(row)} != {size_x}")
                    errors += 1
                cores += row.count("C")
        if cores != 1:
            print(f"FAIL {path.name}: expected 1 core, found {cores}")
            errors += 1
            continue
        print(f"OK   {path.name} {size_x}x{size_y}x{size_z}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
