"""Stage a portable copy of a completed shared charter continuation for manual review."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import tarfile
import uuid

import acceptance
import restore_saves


EVENTS = (
    'SURVIVAL physical v27 ', 'SURVIVAL time=', 'SURVIVAL verified ', 'SURVIVAL glass kiln=',
    'Compost gathered kelp ', 'Ration gathered kelp ', 'Compost fed kelp ', 'Founding campfire worker=',
    'Founding meal worker=', 'Founding meal invitation ', 'Founding ration worker=',
    'Glass loaded ', 'Glass collected ', 'NEWACCESS place ', 'NEWACCESS remove ', 'NEWACCESS resume ',
    'NUGGETS offered ', 'NUGGETS installed ', 'NUGGETS next step=', 'SURVIVAL lantern confirmed ',
    'SURVIVAL ration request [Civitas] 开工口粮告急',
    'Fittings 1 minecraft:lantern paid=', 'Fittings 4 minecraft:torch paid=',
    'Charcoal loaded ', 'Charcoal collected ', 'Fittings 4 minecraft:stick paid=',
    'Hall sand ', 'SURVIVAL sand break ', 'SURVIVAL sand blast ', 'TEST RATE target=',
)


def verify_world(save, identity, step):
    import nbtlib

    def as_uuid(tag):
        return str(uuid.UUID(bytes=b''.join(int(i).to_bytes(4, 'big', signed=True) for i in tag)))

    level = nbtlib.load(save / 'level.dat')['Data']
    town, = nbtlib.load(save / 'data/civitas_towns.dat')['data']['towns']
    hall, = town['buildings']
    if (str(level['LevelName']) != save.name or tuple(level['Player']['UUID']) != (0, 0, 0, 1)
            or tuple(town['founder']) != (0, 0, 0, 1) or len(town['citizens']) != 3
            or [as_uuid(town['id']), as_uuid(hall['id'])] != identity.split()
            or (hall['blueprintVersion'], hall['placed'], hall['total']) != (27, step, 1153)
            or (town['treasuryYuan'], town['wageExpense'], town['foundingGrant']) != (0, 0, -1)):
        raise ValueError('world does not match the closed offline test town')


def pack(report):
    report = report.resolve(strict=True)
    folder = report.parent
    world, save, receipts, result, step, proof = acceptance.inspect_start(report, after_lantern=None)
    cfg, phase = proof['config'], proof['phases'][-1]
    parent = proof['previous_steps']
    if (not cfg.get('after_lantern') or parent not in restore_saves.STEPS or step <= parent
            or phase.get('closed') != dict(steps=step, residents=3, treasury=0, wages=0, grant=-1)):
        raise ValueError('expected a closed continuation of a shared supplied save')
    root = restore_saves.restore()
    prior = root / str(parent) / 'survival-start' / 'report.json'
    origin, source, markers, previous, _, _ = acceptance.inspect_start(
        prior, after_lantern=True, after_nuggets=bool(cfg.get('after_nuggets')))
    inherited = receipts[:1] + receipts[2:] if cfg.get('nuggets') else receipts
    if (origin != world or previous != proof['previous_result'] or save.resolve() == source.resolve()
            or (folder / cfg['start_copy']).resolve() != prior.resolve()
            or (folder / proof['source']).resolve() != source.resolve()
            or any(a.read_bytes() != b.read_bytes() for a, b in zip(inherited, markers, strict=True))):
        raise ValueError('not a continuation of this shared checkpoint')
    if any(p.is_symlink() for p in (folder / 'game', save.parent, save, *save.rglob('*'), *receipts,
                                     folder / 'restart.log')):
        raise ValueError('linked game files cannot be shared')
    before = acceptance.snapshot(save)
    verify_world(save, receipts[-2].read_text(encoding='utf8').strip(), step)
    if cfg.get('nuggets'):
        acceptance.audit_nuggets(report)

    # Only simulation events and receipts are portable. No client options, launcher or raw logs.
    lines = [line for line in acceptance.log_text(folder / 'restart.log').splitlines()
             if line.partition('[Civitas/]: ')[2].startswith(EVENTS)]
    if sum('TEST RATE target=' in line for line in lines) != 1:
        raise ValueError('missing or repeated tick rate record')
    cfg['start_copy'] = f'../../{parent}/survival-start/report.json'
    proof['source'] = f'../../{parent}/survival-start/game/saves/{save.name}'
    proof['game'], phase['log'] = 'game', 'restart.log'
    # Preserve the fields used by the runner. A future new field must be reviewed
    # before inclusion, even if it carries no recognizable local path.
    keys = {'name', 'config', 'start', 'status', 'game', 'lantern_receipt', 'external_raw_iron',
            'nugget_receipt', 'external_iron_nuggets', 'source', 'world_id', 'previous_result', 'previous_steps', 'phases', 'seconds', 'glass_source'}
    cfg_keys = {'tags', 'timeout', 'scenario', 'rate', 'condition', 'start_copy', 'ticks',
                'after_lantern', 'nuggets', 'after_nuggets', 'next_lantern', 'heap_mb', 'stop_at_glass'}
    phase_keys = {'stage', 'id', 'start', 'log', 'end', 'result', 'tps', 'closed', 'glass', 'glass_collection'}
    if proof.keys() - keys or cfg.keys() - cfg_keys or phase.keys() - phase_keys:
        raise ValueError('unreviewed report fields')
    files = {'report.json': (json.dumps(proof, ensure_ascii=False, indent=2) + '\n').encode(),
             'restart.log': ('\n'.join(lines) + '\n').encode()}
    for receipt in receipts:
        files['game/' + receipt.name] = receipt.read_bytes()
    files[f"game/result-{phase['id']}.txt"] = (result + '\n').encode()
    for name, data in files.items():
        if re.search(r'/workspace/|/home/|/tmp/|[a-z]:\\|https?://|password|token|bearer|@', data.decode(), re.I):
            raise ValueError(f'non-portable data in {name}')

    for f in before:
        name = f.relative_to(save).as_posix()
        if name in ('session.lock', 'icon.png', 'serverconfig/readme.txt') or name.endswith('.dat_old'):
            continue
        if not (source / name).is_file() and not re.fullmatch(r'(entities|region|poi)/r\.-?\d+\.-?\d+\.mca', name):
            raise ValueError(f'unreviewed world entry: {name}')
        files['game/saves/' + save.name + '/' + name] = f.read_bytes()
    if before != acceptance.snapshot(save):
        raise ValueError('world changed during export')
    output = acceptance.BUILD / f'charter-v27-{step}.tar.xz'
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode='w:xz', format=tarfile.USTAR_FORMAT) as archive:
        for name, data in sorted(files.items()):
            entry = tarfile.TarInfo(f'{step}/survival-start/{name}')
            entry.size = len(data)
            archive.addfile(entry, io.BytesIO(data))
    payload = buffer.getvalue()
    if output.is_symlink():
        raise ValueError('linked output')
    if not output.exists():
        with output.open('xb') as out:
            out.write(payload)
    elif output.read_bytes() != payload:
        raise ValueError(f'preserved different archive at {output}')
    return output, hashlib.sha256(payload).hexdigest()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('report', type=Path)
    try:
        path, digest = pack(parser.parse_args().report)
        print(digest, path)
    except (OSError, KeyError, ValueError, ImportError) as error:
        parser.error(str(error))
