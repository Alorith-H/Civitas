"""Cross-check the medieval levels, packaged mod, and optional RoadmapAssetsSmoke reports.

Python 3.9+. No network or saves required. Each --client-run points at a separate
isolated game directory with logs/latest.log and exactly one result-*.txt.
"""
import argparse
import csv
import re
from collections import Counter
from pathlib import Path
from zipfile import ZipFile

from audit_roadmap_assets import ASSETS, CATALOG, DATA, DIRS, RESOURCES, material_bill, read


def expand(origin, allowed, directions, limit=None):
    seen = set(origin)
    queue = [(p, 0) for p in seen]
    for pos, distance in queue:
        if distance == limit:
            continue
        for delta in directions:
            other = tuple(a+b for a, b in zip(pos, delta))
            if other in allowed and other not in seen:
                seen.add(other)
                queue.append((other, distance+1))
    return seen


def ground_lighting(grid, palette):
    """Match the validator's luminous range for these palettes at enclosed accessible ground cells."""
    w, d = len(grid[0][0]), len(grid[0])
    blocks = {(x, y, z): palette.get(c, '').removeprefix('minecraft:') for y, layer in enumerate(grid)
              for z, row in enumerate(layer) for x, c in enumerate(row)}
    lamps = {p for p, b in blocks.items() if b in {'lantern', 'sea_lantern', 'shroomlight', 'glowstone', 'torch', 'campfire'}}
    transparent = {p for p, b in blocks.items() if not b or b.startswith('potted_')
                   or b.endswith(('glass', '_pane', '_fence', '_wall', '_carpet'))}
    lit = expand(lamps, transparent, [(x, 0, z) for x, z in DIRS]+[(0, -1, 0), (0, 1, 0)], 7)
    air = {(x, z) for (x, y, z), b in blocks.items() if y == 1 and (not b or b.endswith('_carpet'))}
    outside = expand({p for p in air if p[0] in (0, w-1) or p[1] in (0, d-1)}, air, DIRS)
    doors = {(x, z) for (x, y, z), b in blocks.items() if y == 1 and b.endswith('_door')}
    clear = {(x, z) for x, z in air if not blocks[x, 2, z] and blocks[x, 0, z] not in {'', 'water'}}
    starts = {(x, z) for x, z in clear if z == d-1}
    reached = expand(starts, clear | doors, DIRS)
    dark = {(x, z) for x, z in (clear-outside) if (x, 1, z) not in lit}
    assert not dark & reached, ('unlit enclosed walk', sorted(dark & reached))
    return len(dark)


def check_jar(path, kinds):
    files = list((DATA/'buildings').rglob('*.json')) + list((DATA/'styles').rglob('*.json'))
    files += list((RESOURCES/"civitas-legacy").rglob("*.json"))
    files += [ASSETS/'lang'/lang for lang in ('zh_cn.json', 'en_us.json')]
    for key in kinds:
        name = key + ('.json' if key == 'police_station' else '_station.json')
        files.extend(ASSETS/folder/name for folder in ('blockstates', 'models/item', 'models/block'))
        loot = DATA/'loot_table/blocks'/name
        if key == 'police_station' and not loot.exists():
            print('NOTE R230 has no police_station loot table. No new drop behaviour in the level conversion.')
        else:
            files.append(loot)
    with ZipFile(path) as jar:
        assert jar.testzip() is None, 'bad JAR entry'
        assert not any('Roadmap' in name and 'Smoke' in name for name in jar.namelist()), 'smoke in release'
        for name in ('block/StationBlock', 'registry/CivitasRegistry$StationSpecs', 'town/SitePlots'):
            assert 'com/civitas/'+name+'.class' in jar.namelist(), name
        for p in files:
            key = p.relative_to(RESOURCES).as_posix()
            assert jar.read(key) == p.read_bytes(), key
    print('PASS package', len(files), 'resources byte-for-byte, no roadmap smoke classes')


def check_run(folder, expected):
    report, = folder.glob('result-*.txt')
    header, *lines = report.read_text(encoding='utf8').splitlines()
    assert re.fullmatch(r'PASS roadmap-(queue|assets) kinds=64 cases=1024 replies=992 overviews=32 errors=0', header), header
    found = {}
    for line in lines:
        m = re.fullmatch(r'civitas:([\w/]+) f=([0-3]) L([1-4]) steps=(\d+) lights=([1-9]\d*) reachable=([1-9]\d*) click=CONSUME', line)
        assert m, line
        key = (m[1], int(m[2]), int(m[3]))
        assert key not in found, key
        found[key] = int(m[4])
    assert found == expected, 'missing or obsolete level / facing / step count'
    text = (folder/'logs/latest.log').read_text(encoding='utf8')
    assert 'loaded 64 building types from data packs' in text, 'incomplete data pack'
    failed = {re.sub(r'_level[234]$', '', key) for key in re.findall(
        r'Blueprint civitas:([\w/]+) (?:failed validation|has legacy validator findings)', text)}
    targets = {k for k, f, n in expected}
    assert not failed & targets, sorted(failed & targets)
    for line in text.splitlines():
        if 'civitas:' in line and re.search('Unable to (load|bake)|Missing (textures|model)|[Ff]ailed to (load|parse)', line):
            raise AssertionError(line)
    print(header, 'verified against JSON and client log')
    print('Outside scope, still loaded despite legacy findings:', ', '.join(sorted(failed)) or 'none')


def check_quarry(folder, quantities):
    reports = {p.stem[7:]: p.read_text(encoding='utf8') for p in folder.glob('result-*.txt')}
    assert len(reports) == 2, 'expected one initial and one restart report'
    first, = [k for k, text in reports.items() if 'restart fixture ready' in text]
    restart, = [text for k, text in reports.items() if k != first]
    assert reports[first].startswith(f'PASS roadmap-quarry player work={sum(quantities)} restart fixture ready {first}\n')
    for level, amount in enumerate(quantities, 1):
        assert f'L{level} charged={amount} stock=0 sentinel=1\n' in reports[first]
        assert f'L{level} stone=4 bricks=2 slabs=4\n' in reports[first]
    assert restart.startswith('PASS roadmap-quarry RESTART L4') and 'L4 stone=4 bricks=2 slabs=4' in restart
    print('PASS player work consumption by level', quantities, 'and vanilla recipes on all 4 cutters + restart')


def main():
    if not __debug__:
        raise SystemExit('Run without -O')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mod-jar', type=Path)
    parser.add_argument('--client-run', action='append', type=Path, default=[])
    parser.add_argument('--quarry-run', type=Path, help='directory with both quarry reports')
    parser.add_argument('--materials', type=Path, help='write full and upgrade item counts for all 64 designs')
    args = parser.parse_args()
    with CATALOG.open(encoding='utf8') as f:
        kinds = [r['kind'] for r in csv.DictReader(f)]
    files = sorted((DATA/'buildings').rglob('*.json')) + sorted((DATA/'styles').rglob('builder_hut.json'))
    primary = {p.stem for p in (DATA/'buildings').glob('*.json')}
    assert len(set(kinds)) == 41 and set(kinds) <= primary
    assert len(primary) == 57 and len(files) == 64
    expected, enclosed = {}, Counter()
    bills, quantities = [], []
    for file in files:
        kind = file.relative_to(DATA).with_suffix("").as_posix().removeprefix("buildings/")
        previous = {}
        data = read(file)
        assert data['open_plot'] and len(data['level_layers']) == 4
        for n, grid in enumerate(data['level_layers'], 1):
            blocks = {(x, y, z): data['palette'][c] for y, layer in enumerate(grid)
                      for z, row in enumerate(layer) for x, c in enumerate(row) if c != '.'}
            full = material_bill(blocks)
            change = material_bill({p: b for p, b in blocks.items() if b != previous.get(p)}, delta=True)
            previous = blocks
            if kind == 'quarry':
                quantities.append(sum(change.values()))
            for item, count in sorted(full.items()):
                bills.append([kind, data['name'], n, ['I','II','III','IV'][n-1], item, count, change[item]])
            try:
                dark = ground_lighting(grid, data['palette'])
            except Exception as exc:
                raise RuntimeError((kind, n)) from exc
            if dark:
                enclosed[kind] += dark
            for f in range(4):
                expected[kind, f, n] = len(blocks)
    print('PASS 256 levels, accessible enclosed ground lighting. Other unlit ground cells:', dict(enclosed))
    if args.mod_jar:
        check_jar(args.mod_jar, primary)
    for folder in args.client_run:
        check_run(folder, expected)
    if args.quarry_run:
        check_quarry(args.quarry_run, quantities)
    if args.materials:
        with args.materials.open('w', encoding='utf-8-sig', newline='') as f:
            writer = csv.writer(f, lineterminator='\n')
            writer.writerow(['kind', '建筑', '等级', '等级标识', '原版物品', '本级整图数量', '从上级升级新增数量（首级为初建）'])
            writer.writerows(bills)


if __name__ == '__main__':
    main()
