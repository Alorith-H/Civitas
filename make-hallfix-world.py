# -*- coding: utf-8 -*-
"""Create run/saves/HallFix as a fresh noise world with the fixed seed."""
from __future__ import annotations

import shutil
from pathlib import Path

import nbtlib
from nbtlib import Byte, Int, Long, String

SAVES = Path(__file__).resolve().parent / "run" / "saves"
SEED_FILE = Path(__file__).resolve().parent / "FORCE_WORLD_SEED.txt"
QUICKPLAY_FILE = Path(__file__).resolve().parent / "FORCE_QUICKPLAY_WORLD.txt"
DEFAULT_SEED = 20060824
WORLD_NAME = "HallFix"


def read_seed() -> int:
    if SEED_FILE.exists():
        text = SEED_FILE.read_text(encoding="utf-8").strip()
        if text:
            return int(text)
    return DEFAULT_SEED


def main() -> None:
    seed = read_seed()
    src = SAVES / "TEST" / "level.dat"
    if not src.exists():
        raise SystemExit(f"missing template level.dat: {src}")
    dest = SAVES / WORLD_NAME
    if dest.exists():
        shutil.rmtree(dest)
    dest.mkdir(parents=True)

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
    data["WorldGenSettings"]["seed"] = Long(seed)
    data["SpawnX"] = Int(0)
    data["SpawnY"] = Int(80)
    data["SpawnZ"] = Int(0)
    if "Player" in data:
        del data["Player"]
    nbt.save(dest / "level.dat")
    (dest / "DIM-1").mkdir(exist_ok=True)
    (dest / "DIM1").mkdir(exist_ok=True)

    QUICKPLAY_FILE.write_text(WORLD_NAME, encoding="utf-8")
    SEED_FILE.write_text(str(seed), encoding="utf-8")
    check = nbtlib.load(dest / "level.dat")
    print("world", WORLD_NAME)
    print("seed", int(check["Data"]["WorldGenSettings"]["seed"]))
    print("generator", check["Data"]["WorldGenSettings"]["dimensions"]["minecraft:overworld"]["generator"]["type"])
    print("quickplay", QUICKPLAY_FILE.read_text(encoding="utf-8"))


if __name__ == "__main__":
    main()
