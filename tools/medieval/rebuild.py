"""Reproduce all v27 blueprints or check the in-tree assets against their drawings."""
import argparse
from draw import build, SURVEY
import homes
import cottages
import commons
import guilds


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    kinds = set()
    for module in (homes, cottages, commons, guilds):
        assert not kinds.intersection(module.KINDS)
        kinds.update(module.KINDS)
        build(module.draw, module.KINDS, args.check)
    files = list(SURVEY.rglob("*.json"))
    assert len(kinds) == 57 and len(files) == 64 and kinds == {f.stem for f in files}
    print(f"OK {len(kinds)} kinds, {len(files)} drawings, {len(files)*4} layouts")


if __name__ == "__main__":
    main()
