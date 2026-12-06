# -*- coding: utf-8 -*-
"""Create run/saves/HallFix as an ore-bearing superflat (random seed)."""
from __future__ import annotations

import random
import shutil
import time
from pathlib import Path

import nbtlib
from nbtlib import Byte, Compound, Int, List, Long, String

SAVES = Path(__file__).resolve().parent / "run" / "saves"
SEED_FILE = Path(__file__).resolve().parent / "FORCE_WORLD_SEED.txt"
QUICKPLAY_FILE = Path(__file__).resolve().parent / "FORCE_QUICKPLAY_WORLD.txt"
WORLD_NAME = "HallFix"

# Bottom → top. Ore seams so mining still yields coal/iron/copper/gold/redstone/lapis/diamond.
ORE_FLAT_LAYERS: list[tuple[str, int]] = [
    ("minecraft:bedrock", 1),
    ("minecraft:deepslate", 6),
    ("minecraft:deepslate_diamond_ore", 1),
    ("minecraft:deepslate", 3),
    ("minecraft:deepslate_lapis_ore", 1),
    ("minecraft:deepslate", 3),
    ("minecraft:deepslate_redstone_ore", 1),
    ("minecraft:deepslate", 4),
    ("minecraft:deepslate_gold_ore", 1),
    ("minecraft:deepslate", 4),
    ("minecraft:deepslate_copper_ore", 1),
    ("minecraft:deepslate", 4),
    ("minecraft:deepslate_iron_ore", 1),
    ("minecraft:deepslate", 4),
    ("minecraft:deepslate_coal_ore", 1),
    ("minecraft:stone", 12),
    ("minecraft:iron_ore", 1),
    ("minecraft:stone", 4),
    ("minecraft:coal_ore", 1),
    ("minecraft:stone", 4),
    ("minecraft:copper_ore", 1),
    ("minecraft:stone", 4),
    ("minecraft:gold_ore", 1),
    ("minecraft:stone", 3),
    ("minecraft:dirt", 3),
    ("minecraft:grass_block", 1),
]


def surface_y() -> int:
    return sum(height for _, height in ORE_FLAT_LAYERS)


def main() -> None:
    src = SAVES / "CivitasWarm" / "level.dat"
    if not src.exists():
        src = SAVES / "TEST" / "level.dat"
    if not src.exists():
        raise SystemExit("missing template level.dat (CivitasWarm or TEST)")

    dest = SAVES / WORLD_NAME
    if dest.exists():
        shutil.rmtree(dest)
    dest.mkdir(parents=True)

    seed = random.getrandbits(63)
    nbt = nbtlib.load(src)
    data = nbt["Data"]
    data["LevelName"] = String(WORLD_NAME)
    data["allowCommands"] = Byte(1)
    data["GameType"] = Int(1)
    data["Difficulty"] = Byte(0)
    data["Time"] = Long(1000)
    data["DayTime"] = Long(1000)
    data["raining"] = Byte(0)
    data["thundering"] = Byte(0)
    data["rainTime"] = Int(200000)
    data["thunderTime"] = Int(200000)
    data["clearWeatherTime"] = Int(200000)
    data["SpawnX"] = Int(0)
    data["SpawnY"] = Int(surface_y())
    data["SpawnZ"] = Int(0)
    data["SpawnAngle"] = nbtlib.Float(0.0)
    if "Player" in data:
        del data["Player"]

    layers = List[Compound](
        tuple(
            Compound({"block": String(block), "height": Int(height)})
            for block, height in ORE_FLAT_LAYERS
        )
    )
    flat_settings = Compound({
        "biome": String("minecraft:plains"),
        "features": Byte(0),
        "lakes": Byte(0),
        "layers": layers,
        "structure_overrides": List[String](),
    })
    overworld = Compound({
        "type": String("minecraft:overworld"),
        "generator": Compound({
            "type": String("minecraft:flat"),
            "settings": flat_settings,
        }),
    })
    wgs = data["WorldGenSettings"]
    wgs["seed"] = Long(seed)
    wgs["bonus_chest"] = Byte(0)
    wgs["generate_features"] = Byte(0)
    wgs["dimensions"]["minecraft:overworld"] = overworld

    nbt.save(dest / "level.dat")
    (dest / "DIM-1").mkdir(exist_ok=True)
    (dest / "DIM1").mkdir(exist_ok=True)

    QUICKPLAY_FILE.write_text(WORLD_NAME, encoding="utf-8")
    if SEED_FILE.exists():
        SEED_FILE.unlink()

    check = nbtlib.load(dest / "level.dat")
    gen = check["Data"]["WorldGenSettings"]["dimensions"]["minecraft:overworld"]["generator"]
    print("world", WORLD_NAME)
    print("seed", int(check["Data"]["WorldGenSettings"]["seed"]), "(random, not pinned)")
    print("generator", gen["type"])
    print("surface_y", surface_y())
    print("ore_layers", len(ORE_FLAT_LAYERS))
    print("quickplay", QUICKPLAY_FILE.read_text(encoding="utf-8"))
    print("created_at", time.strftime("%Y-%m-%d %H:%M:%S"))


if __name__ == "__main__":
    main()
