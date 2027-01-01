"""Restore a terminal food comparison separately from its unmodified construction source."""
import argparse
import json
from pathlib import Path
import re
import tempfile

import acceptance
import nugget_audit
import pack_save
import restore_saves

COMPARISONS = {
    631: ('c2c8615bc6c70ac5cf0607bc56459d05245bd2051f3790907e672af7164d59dc', 1580),
    632: ('910f1789ae4fc986d598a4c837534e37b7aae296a2d5d04e165bdb5bf7f865ba', 1300),
}
BOX = (132, 69, 176)


def verify(folder, parent):
    import nbtlib

    world, source, files, previous, steps, _ = acceptance.inspect_start(parent, after_lantern=True, after_nuggets=True)
    game = folder / 'game'
    save = game / 'saves' / source.name
    identity = files[-2].read_text(encoding='utf8').strip()
    if steps not in COMPARISONS:
        raise ValueError('wrong meal comparison parent')
    pack_save.verify_world(save, identity, steps)
    proof = json.loads((folder / 'report.json').read_text(encoding='utf8'))
    cfg = dict(hall_meals=True, rations=True, rate=20, ticks=COMPARISONS[steps][1])
    if steps == 632:
        cfg.update(split_meals=True, meal_feedback=True)
    if (proof['world_id'] != world or proof['status'] != 'PASS' or proof['config'] != cfg
            or [p['stage'] for p in proof['phases']] != ['delivery', 'restart']):
        raise ValueError('not the fed charter comparison')
    proof.update(previous_steps=steps, previous_result=previous, source=str(source))
    proof['config']['start_copy'] = str(parent)
    first, second = proof['phases']
    for phase in proof['phases']:
        log = folder / (phase['stage'] + '.log')
        rate, = re.findall(r'TEST RATE target=(\S+) actual=(\S+) restored=(\S+)', acceptance.log_text(log))
        target, actual, restored = map(float, rate)
        if (target != 20 or restored != 20 or not 19 <= actual <= 21
                or phase['closed'] != dict(steps=steps, grant=-1, treasury=0, wages=0, residents=3)
                or 'bread=5 stored=0 deadline=177435' not in phase['result']
                or (game / f"result-{phase['id']}.txt").read_text().strip() != phase['result']):
            raise ValueError('wrong food receipt or tick rate')
        acceptance.check_rations(game, proof, phase, world, first['id'], log)
        acceptance.check_meal_copy(game, proof, phase, log)

    town, = nbtlib.load(save / 'data/civitas_towns.dat')['data']['towns']
    crew = {p.split('=')[0] for p in files[-1].read_text().splitlines()[0].split()[2:]}
    inventory = nugget_audit._items(save, BOX, crew)
    original = nugget_audit._items(source, BOX, crew)
    if (len(crew) != 3 or inventory['minecraft:bread'] or original['minecraft:bread']
            or any(inventory[item] != original[item] for item in (
                'minecraft:torch', 'minecraft:iron_nugget', 'minecraft:iron_ingot', 'minecraft:lantern'))
            or any(not 70 <= c['hunger'] <= 100 or c['lowSatisfactionSince'] != -1 or c['satisfaction'] != 35
                   for c in town['citizens'])
            or sum(c['wageArrears'] for c in town['citizens']) != 3250
            or sum(c['savings'] for c in town['citizens']) != 82005):
        raise ValueError('unreconciled meals or wages')
    return [int(c['hunger']) for c in town['citizens']]


def restore(step=631):
    digest, _ = COMPARISONS[step]
    key = f'{step}-fed'
    archive = restore_saves.ARCHIVE.with_name(f'charter-v27-{key}.tar.xz')
    parent = restore_saves.restore() / str(step) / 'survival-start' / 'report.json'
    base = acceptance.BUILD / 'acceptance'
    target = base / key
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        restore_saves.unpack(archive, digest, (key,), Path(tmp))
        staged = Path(tmp) / key
        hunger = verify(staged / 'survival-start', parent)
        if target.is_symlink() or target.exists() and (
                not target.is_dir() or any(p.is_symlink() for p in target.rglob('*'))
                or restore_saves.contents(staged) != restore_saves.contents(target)):
            raise ValueError('existing meal comparison preserved')
        if not target.exists():
            staged.rename(target)
    return target / 'survival-start', hunger


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--step', type=int, choices=sorted(COMPARISONS), default=631)
    folder, hunger = restore(parser.parse_args().step)
    print(folder, 'hunger', hunger, 'bread remaining 0')
