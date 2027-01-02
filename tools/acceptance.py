"""Offline acceptance runner. No Gradle or game installation needed for --tag fast."""
import argparse
import concurrent.futures
import ctypes
import datetime
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / 'build'
CASES = json.loads(Path(__file__).with_suffix('.json').read_text(encoding='utf8'))
WORLD = 'aee1e945-0d8e-43aa-ae31-a384f0e1e0d2'


def linux_memory_mb(meminfo=Path('/proc/meminfo'), cgroup=Path('/sys/fs/cgroup')):
    """Use the tighter of the host and cgroup limits. Unknown means serial."""
    try:
        line = next(s for s in meminfo.read_text().splitlines() if s.startswith('MemAvailable:'))
        available = int(line.split()[1]) * 1024
        for limit, usage in [('memory.max', 'memory.current'),
                             ('memory/memory.limit_in_bytes', 'memory/memory.usage_in_bytes')]:
            if (cgroup / limit).is_file():
                cap = (cgroup / limit).read_text().strip()
                if cap != 'max':
                    available = min(available, int(cap) - int((cgroup / usage).read_text()))
                break
        # Zero is reserved for an unknown limit, not a full cgroup.
        return max(1, available // 1048576)
    except (OSError, StopIteration, IndexError, ValueError):
        return 0


def memory_mb():
    if os.name == 'nt':
        data = (ctypes.c_ulonglong * 8)()
        data[0] = ctypes.sizeof(data)
        if ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(data)):
            return data[2] // 1048576
    if sys.platform.startswith('linux'):
        return linux_memory_mb()
    return 0


def run(cmd, log, deadline, cwd=ROOT):
    with log.open('wb') as out:
        proc = subprocess.Popen(cmd, cwd=cwd, stdout=out, stderr=subprocess.STDOUT,
                                env=dict(os.environ, PYTHONOPTIMIZE='0', GRADLE_USER_HOME=str(ROOT / '.gradle-home'),
                                         PYTHONUTF8='1'))
        try:
            code = proc.wait(timeout=max(0, deadline - time.monotonic()))
        except BaseException:
            if proc.poll() is None:
                if os.name == 'nt':
                    subprocess.run(['taskkill', '/PID', str(proc.pid), '/T', '/F'],
                                   stdout=out, stderr=out)
                if proc.poll() is None:
                    proc.kill()
            proc.wait()
            raise
        if code:
            raise RuntimeError(f'exit {code}, see {log.name}')


def log_text(path):
    """Decode a game log: UTF-8 on Linux, the console code page (GBK) on Windows."""
    data = Path(path).read_bytes()
    for encoding in ('utf-8', 'gbk'):
        try:
            return data.decode(encoding)
        except UnicodeDecodeError:
            pass
    return data.decode('utf-8', errors='replace')


def argfile(path, args, encoding='utf8'):
    def quote(value):
        return '"' + str(value).replace('\\', '\\\\').replace('"', '\\"') + '"'
    path.write_text('\n'.join(map(quote, args)), encoding=encoding)
    return '@' + str(path)


def logic(folder, deadline, tests=ROOT / 'src/logic/java'):
    ai = ROOT / 'src/main/java/com/civitas/ai'
    files = [p for p in ai.rglob('*.java') if 'mc' not in p.relative_to(ai).parts]
    classes = folder / 'classes'
    classes.mkdir()
    run(['javac', '--release', '21', '-encoding', 'UTF-8', '-classpath', str(classes),
         '-d', str(classes), argfile(folder / 'sources', files + list(tests.rglob('*.java')))],
        folder / 'compile.log', deadline)
    run(['java', '-ea', '-cp', str(classes), 'com.civitas.ai.core.LogicCoreTests'],
        folder / 'logic.log', deadline, folder)


def prepare(folder, deadline, jobs):
    gradle = os.environ.get('CIVITAS_GRADLE')
    if gradle:
        args = [gradle]
    elif os.name == 'nt':
        args = [str(ROOT / 'gradlew.bat')]
    else:
        # The checked-in wrapper may not have an executable bit.
        args = ['sh', str(ROOT / 'gradlew')]
    args += ['--offline', '--no-daemon', '--console=plain']
    # The checked-in minecraft_home property shadows build.gradle's env fallback.
    home = os.environ.get('CIVITAS_MC_HOME') or os.environ.get('MINECRAFT_HOME')
    if home:
        args.append('-Pminecraft_home=' + home)
    if 'regression' in jobs:
        args += ['logicCore', 'regression', 'needActivity']
    if any('scenario' in CASES[j] for j in jobs):
        args += ['-PconstructionSmoke=true', '-PisolatedGameDir=' + folder.relative_to(ROOT).as_posix(),
                 'exportSmokeLaunch']
    run(args, folder / 'gradle.log', deadline)
    if 'hall-order' in jobs:
        # Pinned source, no caller-supplied archive, game or executable. The same
        # opt-in driver is compiled against the old and current production classes.
        from zipfile import ZipFile
        source = folder / 'r237'
        archive = folder / 'r237.zip'
        revision = '4ae8df4ced23064d335963dde1c5e1168aac30b9'
        run(['git', 'archive', '--format=zip', '-o', str(archive), revision,
             'src/main', 'gradle', 'gradlew', 'gradlew.bat', 'settings.gradle', 'gradle.properties',
             'build.gradle', 'libs.list'], folder / 'archive.log', deadline)
        with ZipFile(archive) as files:
            files.extractall(source)
        driver = Path('src/smoke/java/com/civitas/HallOrderSmoke.java')
        (source / driver).parent.mkdir(parents=True)
        shutil.copy2(ROOT / driver, source / driver)
        historic = [a for a in args if a not in ('regression', 'needActivity', 'logicCore')
                    and not a.startswith('-PisolatedGameDir=')]
        historic.append('-PisolatedGameDir=build/history')
        run(historic, folder / 'r237.log', deadline, source)


def snapshot(world):
    return {p: (p.stat().st_size, p.stat().st_mtime_ns) for p in world.rglob('*') if p.is_file()}


def lantern_history(src, proof, world, identity, *, after_hall=False):
    """Verify the original delivery or a closed continuation that preserved its receipt."""
    phases = proof['phases']
    original = proof['config'].get('lantern')
    rate = proof['config'].get('rate')
    unfinished = dict(residents=3, treasury=0, wages=0, grant=-1)

    def closed_ok(phase):
        closed = phase['closed']
        base = {k: closed[k] for k in ('steps', 'residents', 'treasury', 'wages', 'grant')}
        if after_hall:
            return (base['steps'] == 1153 and base['grant'] == 500000
                    and 1 <= base['residents'] <= 3)
        return base == dict(steps=closed['steps'], **unfinished)

    # Delivery/reload stays at 20 TPS. No-new-supply after-lantern/after-nuggets may observe at 120.
    if ('start_copy' not in proof['config'] or rate not in (20, 120) or original and rate != 20
            or any(not closed_ok(p) for p in phases)
            or rate == 20 and any(not 19 <= p['tps']['actual'] <= 21 for p in phases)
            or rate == 120 and any(p['tps']['target'] != 120 or p['tps']['restored'] != 20 for p in phases)):
        raise ValueError('invalid supplied charter ledger or speed')
    markers = list(src.glob('lantern-delivery-*.txt'))
    if len(markers) != 1:
        raise ValueError('expected one lantern receipt')
    line = markers[0].read_text(encoding='utf8').strip()
    parts = line.split()
    if (len(parts) != 5 or parts[:3] != [world, *identity.split()] or not 0 < int(parts[4]) < phases[-1]['closed']['steps']
            or markers[0].name != f'lantern-delivery-{uuid.UUID(parts[3])}.txt'):
        raise ValueError('foreign lantern history')
    if original:
        if (phases[0]['id'] != parts[3] or phases[0]['closed']['steps'] != proof['previous_steps']
                or proof['previous_result'].split()[3:6] != parts[:3]):
            raise ValueError('changed lantern origin')
        for p in phases:
            if (src / f"result-{uuid.UUID(p['id'])}.txt").read_text(encoding='utf8').splitlines()[0] != p['result']:
                raise ValueError('changed lantern result')
            replay = dict(p)
            check_lantern(src, proof, replay, world, parts[3], src.parent / (p['stage'] + '.log'))
            if replay['lantern_kiln'] != p['lantern_kiln']:
                raise ValueError('changed lantern kiln')
    elif after_hall:
        if (proof.get('external_raw_iron') != 1
                or not 0 < int(parts[4]) < 1153
                or phases[-1]['closed']['steps'] != 1153
                or 'LANTERN offered raw=' in log_text(src.parent / 'restart.log')):
            raise ValueError('lost or repeated lantern delivery')
    elif (proof.get('lantern_receipt') != line or proof.get('external_raw_iron') != 1
          or not int(parts[4]) < proof['previous_steps'] < phases[-1]['closed']['steps']
          or 'LANTERN offered raw=' in log_text(src.parent / 'restart.log')):
        raise ValueError('lost or repeated lantern delivery')
    return markers[0], parts[3]


def inspect_start(path, *, after_lantern=False, after_nuggets=False, after_hall=False):
    """Default to unassisted worlds. Only read-only replay may infer the supply history."""
    prior = Path(path).resolve(strict=True)
    base = (BUILD / 'acceptance').resolve()
    if not prior.is_relative_to(base) or prior.parts[-2:] != ('survival-start', 'report.json'):
        raise ValueError('expected a local survival-start report')
    proof = json.loads(prior.read_text(encoding='utf8'))
    phases = proof['phases']
    config = proof['config']
    supplied = bool(config.get('lantern') or config.get('after_lantern'))
    topped_up = bool(config.get('nuggets') or config.get('after_nuggets'))
    stages = ['restart'] if 'start_copy' in config else ['stop', 'restart']
    if config.get('lantern'):
        stages = ['delivery', 'restart']
    if (proof['status'] != 'PASS' or proof['name'] != 'survival-start' or config.get('flower_meal')
            or config.get('seed_handoff') or config.get('rations')
            or after_lantern is not None and (supplied != after_lantern or topped_up != after_nuggets)
            or topped_up and not config.get('after_lantern')
            or supplied and (config.get('stop_at_campfire') or config.get('lantern') and config.get('after_lantern'))
            or config['scenario'] != 'survival-loop' or 'source' in config
            or [p['stage'] for p in phases] != stages
            or after_hall and (not supplied or not topped_up
                               or config.get('stop_at_glass') or config.get('stop_at_campfire'))):
        raise ValueError('expected an accepted charter world')
    src = prior.parent / 'game'
    if (any(any(src.glob(f'{name}-*.txt')) for name in ('flower-delivery', 'seed-handoff', 'ration-delivery'))
            or not supplied and any(src.glob('lantern-delivery-*.txt'))):
        raise ValueError('supplied charter is not an unassisted source')
    world = str(uuid.UUID(proof.get('world_id', phases[0]['id'])))
    token = str(uuid.UUID(phases[-1]['id']))
    if (('start_copy' not in config and world != phases[0]['id']) or token == world
            or any(p['tps']['restored'] != 20 or p['tps']['target'] != config['rate'] for p in phases)):
        raise ValueError('invalid charter identities or tick rates')
    save = src / 'saves' / ('SurvivalLoop-' + world)
    files = [src / f'{name}-{world}.txt' for name in ('result', 'loop', 'founding')]
    stop, identity, founding = (p.read_text(encoding='utf8').strip() for p in files)
    result = (src / f'result-{token}.txt').read_text(encoding='utf8').splitlines()[0]
    prefix = f'PASS SURVIVAL RESTART {world} {identity} '
    if supplied:
        marker, delivery = lantern_history(src, proof, world, identity, after_hall=after_hall)
        files.insert(0, marker)
        if config.get('lantern'):
            prefix = f'PASS LANTERN RESTART {world} {delivery} '
    from nugget_audit import history
    files[1:1] = history(src, proof, world, identity)
    if (not identity or not stop.startswith(f'PASS SURVIVAL STOP restart fixture ready {world} {identity} ')
            or not founding.startswith(identity + ' ') or not result.startswith(prefix)
            or result != phases[-1]['result'] or not (save / 'level.dat').is_file()):
        raise ValueError('unverified charter checkpoint')
    steps, total = map(int, result[len(prefix):].split('/'))
    initial, original_total = map(int, stop.rsplit(' ', 1)[1].split('/'))
    warehouse_marker = None
    if after_hall:
        if (total != 1153 or original_total != total or steps != total
                or not 0 < initial < total
                or founding.splitlines()[-1] != str(initial)
                or 'start_copy' not in config):
            raise ValueError('expected matching v27 completed hall receipts')
        closed = phases[-1].get('closed', {})
        if closed.get('steps') != 1153 or closed.get('grant') != 500000:
            raise ValueError('expected closed completed hall with founding grant')
        if config.get('after_hall'):
            warehouse_marker = src / f'warehouse-{world}.txt'
            if not warehouse_marker.is_file() or not phases[-1].get('warehouse'):
                raise ValueError('expected after-hall warehouse receipt on source')
            if warehouse_marker.read_text(encoding='utf8').splitlines()[0].strip() != phases[-1]['warehouse']:
                raise ValueError('after-hall warehouse identity mismatch')
    elif (total != 1153 or original_total != total or not 0 < initial <= steps < total
            or founding.splitlines()[-1] != str(initial)
            or 'start_copy' not in config and phases[0]['result'] != stop):
        raise ValueError('expected matching v27 founding and unfinished hall receipts')
    if not after_hall and 'closed' in phases[-1]:
        saved = phases[-1]['closed']['steps']
        if not steps <= saved < total:
            raise ValueError('expected an unfinished closed charter without rollback')
        steps = saved
    if config.get('stop_at_glass'):
        from glass_audit import checkpoint
        if (config.get('lantern') or config.get('stop_at_campfire') or 'start_copy' not in config
                or 'closed' not in phases[-1] or proof.get('previous_steps', 0) <= 0):
            raise ValueError('invalid glass checkpoint origin')
        check = checkpoint(save, prior.parent / 'restart.log', identity.split()[1], proof['previous_steps'], steps)
        if phases[-1].get('glass') != check:
            raise ValueError('saved furnace differs from glass checkpoint')
    if config.get('stop_at_campfire'):
        from kelp_audit import verify_checkpoint
        closed = phases[-1].get('closed', {})
        if closed.get('steps') != steps or not 0 < proof.get('previous_steps', 0) < steps:
            raise ValueError('missing closed cooking checkpoint')
        check = verify_checkpoint(save, prior.parent / 'restart.log', proof['previous_steps'], steps)
        if phases[-1].get('cooking') != check:
            raise ValueError('saved cooking slots differ from checkpoint')
    # Keep warehouse_marker off files so lantern/nugget slices stay stable.
    if warehouse_marker is not None:
        proof = dict(proof)
        proof['_warehouse_marker'] = str(warehouse_marker)
    return world, save, files, result, steps, proof


def copy_start(path, game, record, *, after_lantern=False, after_nuggets=False, after_hall=False):
    """Only import a closed, verifiable charter run. Never copy fixture controls."""
    if after_lantern is None or after_nuggets and not after_lantern:
        raise ValueError('copy requires explicit supply history')
    if after_hall and not (after_lantern and after_nuggets):
        raise ValueError('after-hall requires prior lantern and nugget history')
    world, save, files, result, steps, proof = inspect_start(path, after_lantern=after_lantern,
                                                             after_nuggets=after_nuggets,
                                                             after_hall=after_hall)
    if proof['config'].get('stop_at_glass'):
        record['glass_source'] = proof['phases'][-1]['glass']
    if after_nuggets:
        from nugget_audit import read_receipts
        lines, count = read_receipts(files[1:-3])
        record.update(nugget_receipt=lines, external_iron_nuggets=count)
    if after_lantern:
        record.update(lantern_receipt=files[0].read_text(encoding='utf8').strip(), external_raw_iron=1)
    before = snapshot(save)
    shutil.copytree(save, game / 'saves' / save.name)
    for p in files:
        shutil.copyfile(p, game / p.name)
    warehouse = proof.get('_warehouse_marker')
    if warehouse:
        marker = Path(warehouse)
        shutil.copyfile(marker, game / marker.name)
    if snapshot(save) != before:
        raise ValueError('reference in use')
    record.update(source=str(save), world_id=world, previous_result=result, previous_steps=steps)
    return world, save.name


def audit_kelp(path):
    from kelp_audit import audit
    return audit_continuation(path, 'kelp', audit)


def audit_glass(path):
    from glass_audit import audit
    return audit_continuation(path, 'glass', audit)


def audit_nuggets(path):
    from nugget_audit import audit
    return audit_continuation(path, 'nuggets', audit)


def audit_continuation(path, resource, audit):
    """Verify the same charter, crew and supply history for read-only continuation audits."""
    world, dest, receipts, result, steps, proof = inspect_start(path, after_lantern=None)
    if 'start_copy' not in proof['config'] or 'closed' not in proof['phases'][-1]:
        raise ValueError('expected a closed survival-start continuation')
    supplied = bool(proof['config'].get('after_lantern'))
    # Shared snapshots store portable links relative to this report. An absolute
    # link from a local run still resolves as-is. inspect_start checks containment.
    base = path.resolve().parent
    original, source, prior, previous, initial, _ = inspect_start(base / proof['config']['start_copy'],
                                                                after_lantern=supplied,
                                                                after_nuggets=bool(proof['config'].get('after_nuggets')))
    inherited = receipts[:1] + receipts[2:] if proof['config'].get('nuggets') else receipts
    if (original != world or source.resolve() == dest.resolve() or source.resolve() != (base / proof['source']).resolve()
            or previous != proof['previous_result']
            or not supplied and previous.split()[3:6] != result.split()[3:6]
            or supplied and [p.read_bytes() for p in inherited] != [p.read_bytes() for p in prior]
            or initial != proof['previous_steps'] or steps <= initial):
        raise ValueError(f'unrelated or non-progressing {resource} copy')
    if receipts[-1].read_bytes() != prior[-1].read_bytes():
        raise ValueError('changed founding receipt')
    ids = receipts[-1].read_text(encoding='utf8').splitlines()[0].split()
    crew = {str(uuid.UUID(v.split('=')[0])) for v in ids[2:]}
    if len(crew) != 3 or len(ids) != 5:
        raise ValueError('invalid founding crew')
    before = snapshot(source), snapshot(dest)
    counts = audit(source, dest, ids[1], crew, path.parent / 'restart.log')
    if before != (snapshot(source), snapshot(dest)):
        raise ValueError(f'charter changed during {resource} audit')
    return dict(counts, start=initial, end=steps)


SHOP_FLOORS = {'market': (399, 1125, 218, 36), 'bakery': (99, 421, 39, 60)}


def copy_shop(path, kind, game, record):
    """Continue only a closed, approved v27 shop floor. Never import other game controls."""
    prior = Path(path).resolve(strict=True)
    base = (BUILD / 'acceptance').resolve()
    name = f'shop-{kind}-ground'
    if not prior.is_relative_to(base) or prior.parts[-2:] != (name, 'report.json'):
        raise ValueError('expected a local shop floor report')
    proof = json.loads(prior.read_text(encoding='utf8'))
    if (proof['status'] != 'PASS' or proof['name'] != name or proof['config']['scenario'] != name
            or [p['stage'] for p in proof['phases']] != ['stop', 'restart']):
        raise ValueError('expected a completed shop floor restart')
    stop, restart = proof['phases']
    world, second = (str(uuid.UUID(p['id'])) for p in proof['phases'])
    src = prior.parent / 'game'
    save = src / 'saves' / ('ShopBuild-' + world)
    receipt = src / 'shop-proof.txt'
    if (world == second or world != stop['id'] or second != restart['id']
            or stop['tps']['target'] != 120 or restart['tps']['target'] != 20
            or not 19 <= restart['tps']['actual'] <= 21 or any(p['tps']['restored'] != 20 for p in proof['phases'])
            or not (save / 'level.dat').is_file() or save.resolve() != save
            or receipt.is_symlink() or any(p.is_symlink() for p in save.rglob('*'))):
        raise ValueError('invalid shop world or timing')
    parts = receipt.read_text(encoding='utf8').split()
    end, total, wood, stone = SHOP_FLOORS[kind]
    if (len(parts) != 11 or parts[0] != world or parts[6] != kind or not end - 6 <= int(parts[5]) < end
            or any(str(uuid.UUID(parts[i])) != parts[i] for i in (1, 2))
            or any(int(parts[i]) < 0 for i in (3, 8, 9, 10))
            or int(parts[4]) != wood + 2 * (int(parts[9]) + int(parts[10])) or int(parts[7]) != stone):
        raise ValueError('invalid carried shop batch')
    for phase, uid, label, progress in ((stop, world, 'STOP restart fixture ready', parts[5]),
                                        (restart, second, 'RESTART', end)):
        evidence = src / f'result-{uid}.txt'
        if evidence.is_symlink():
            raise ValueError('shop receipt must be a local file')
        result = evidence.read_text(encoding='utf8').strip()
        if (phase['result'] != result or not result.startswith(f'PASS SHOP-BUILD {label} {world} {kind}-ground ')
                or f' steps={progress}/{total} ' not in result):
            raise ValueError('unverified shop receipt')
    if (f' boards={parts[4]}={wood}+0+0+{int(parts[4])-wood} ' not in restart['result']
            or f' cobble={stone}={stone}+0+0 ' not in restart['result']):
        raise ValueError('unsettled shop floor')
    before = snapshot(save)
    shutil.copytree(save, game / 'saves' / save.name, ignore=shutil.ignore_patterns('session.lock'))
    shutil.copyfile(receipt, game / receipt.name)
    if snapshot(save) != before:
        raise ValueError('reference in use')
    record.update(source=str(save), world_id=world, previous_result=restart['result'], previous_steps=end)
    return save.name


def copy_farm(case, game, record):
    src = BUILD / case['source'] / 'r208-farm/game'
    if 'checkpoint' in case:
        prior = Path(case['checkpoint']).resolve(strict=True)
        if not prior.is_relative_to((BUILD / 'acceptance').resolve()) or prior.name != 'report.json':
            raise ValueError('expected a local acceptance case report')
        proof = json.loads(prior.read_text(encoding='utf8'))
        if proof['status'] != 'PASS' or proof['name'] not in ('farm-day', 'farm-produce', 'farm-reload'):
            raise ValueError('expected a successful farm case')
        src = prior.parent / 'r208-farm/game'
        token = str(uuid.UUID(proof['phases'][-1]['id']))
        if not (src / f'result-{token}.txt').read_text(encoding='utf8').startswith('PASS SURVIVAL RESTART ' + WORLD):
            raise ValueError('unverified checkpoint')
    record['source'] = str(src)
    save = src / 'saves' / ('SurvivalLoop-' + WORLD)
    if not (save / 'level.dat').is_file():
        raise FileNotFoundError(f'local reference unavailable: {save}')
    marker = 'result-' + WORLD + '.txt'
    if not (src / marker).read_text(encoding='utf8').startswith('PASS SURVIVAL STOP restart fixture ready ' + WORLD):
        raise ValueError('invalid survival restart marker')
    receipt = src / 'farm-production.txt'
    if receipt.exists() == bool(case.get('assist')):
        raise ValueError('wrong farm phase')
    if receipt.exists() and not any(p.read_text(encoding='utf8').startswith('PASS SURVIVAL RESTART ' + WORLD)
                                    for p in src.glob('result-*.txt')):
        raise ValueError('missing accepted production result')
    before = snapshot(save)
    shutil.copytree(save, game / 'saves' / save.name)
    for p in src.glob('*.txt'):
        if p.name != 'farm-mayor-fixture.txt' and (not p.name.startswith('result-') or p.name == marker):
            shutil.copyfile(p, game / p.name)
    if before != snapshot(save):
        raise ValueError('source changed during copy')
    if case.get('assist'):
        (game / 'farm-mayor-fixture.txt').touch()
    watch = game / f'watch-{WORLD}.txt'
    fields = watch.read_text(encoding='utf-8-sig').split()
    fields[3] = str(case['ticks'])
    fields[fields.index('depot') + 1] = str(case['rate'])
    watch.write_text(' '.join(fields) + '\n', encoding='utf8')
    return save.name


def copy_stalled_farm(path, game, record):
    return copy_growth(path, game, record, completed=False)


def copy_growth(path, game, record, *, completed, harvest=False):
    # Construction failures and accepted harvests have separate entry points.
    # Neither flat fixture can be used as an ordinary survival checkpoint.
    path = Path(path).resolve(strict=True)
    base = (BUILD / 'acceptance').resolve()
    if not path.is_relative_to(base) or path.parts[-2:] != ('farm-growth', 'report.json'):
        raise ValueError('expected a local farm-growth case report')
    proof = json.loads(path.read_text(encoding='utf8'))
    if proof['name'] != 'farm-growth' or proof['status'] != ('PASS' if completed else 'FAIL'):
        raise ValueError('wrong growth phase')
    phase = proof['phases'][-1]
    marker = 'FAIL java.lang.AssertionError: construction stopped '
    token = str(uuid.UUID(phase['id']))
    previous = str(uuid.UUID(proof.get('world_id', token)))
    root = path.parent / 'game'
    receipt = (root / f'result-{token}.txt').read_text(encoding='utf8')
    result = receipt.splitlines()[0]
    if result != phase['result']:
        raise ValueError('growth receipt mismatch')
    if completed:
        if (phase['stage'] != 'run' or not result.startswith('PASS FARM-GROWTH RUN ')
                or ' GROWTH receipt farm=' not in receipt or phase['tps']['restored'] != 20):
            raise ValueError('missing completed harvest receipt')
    elif harvest:
        if (not re.fullmatch(r'FAIL java\.lang\.AssertionError: natural growth timeout (?:[0-9]|[1-4][0-9]|5[0-5])', result)
                or 'GROWTH after roof ' not in receipt or 'steps=952/952' not in receipt
                or phase['tps']['restored'] != 20):
            raise ValueError('missing matching harvest timeout')
    elif not result.startswith(marker) or not result[len(marker):].isdigit():
        raise ValueError('missing matching construction failure')
    source = root / 'saves' / ('LumberAi-' + previous)
    if not (source / 'level.dat').is_file() or not source.resolve().is_relative_to(base):
        raise ValueError('no saved growth world')
    before = snapshot(source)
    shutil.copytree(source, game / 'saves' / source.name)
    if snapshot(source) != before:
        raise ValueError('reference in use')
    if completed:
        (game / 'growth-proof.txt').write_text(receipt, encoding='utf8')
    record.update(source=str(source), world_id=previous, previous_result=result)
    return previous, source.name


def check_lantern(game, record, phase, world, delivery, log):
    if phase.get('result', '').startswith('FAIL '):
        raise ValueError(phase['result'])
    previous = record['previous_steps']
    identity = record['previous_result'].split()[3:6]
    parts = (game / f'lantern-delivery-{delivery}.txt').read_text(encoding='utf8').split()
    if len(parts) != 5 or parts != identity + [delivery, str(previous)] or parts[0] != world:
        raise ValueError('foreign lantern receipt')
    reload = phase['stage'] == 'restart'
    prefix = f"PASS LANTERN {phase['stage'].upper()} {world} {delivery} "
    match = re.fullmatch(re.escape(prefix) + r'(\d+)/1153', phase.get('result', ''))
    if (not match or not 19 <= phase.get('tps', {}).get('actual', 0) <= 21
            or (phase['id'] == delivery) == reload
            or not (previous < int(match[1]) < 1153 if reload else int(match[1]) == previous)):
        raise ValueError('missing normal-speed lantern progress')
    messages = log_text(log)
    pending = re.findall(r'LANTERN pending raw=1 kiln=(BlockPos\{[^}]+\}) restart=(true|false)', messages)
    if len(pending) != 1 or pending[0][1] != str(reload).lower():
        raise ValueError('missing pending iron')
    kiln = pending[0][0]
    if (messages.count('LANTERN offered raw=') != int(not reload)
            or messages.count('Iron loaded ') != int(not reload)
            or messages.count('Iron collected ') != int(reload)):
        raise ValueError('missing or repeated iron transaction')
    # Older receipts predate the reminder check. Keep them importable.
    if record.get('config', {}).get('single_lantern_request'):
        outstanding = (messages.partition('SURVIVAL lantern confirmed ')[0] if reload
                       else messages.partition('LANTERN offered raw=1')[2])
        if '×1（制作灯笼' in outstanding:
            raise ValueError('repeated lantern request after delivery')
    if messages.count('SURVIVAL lantern confirmed ') != int(reload):
        raise ValueError('missing, premature or repeated lantern confirmation')
    if reload:
        if (kiln != record['phases'][0]['lantern_kiln']
                or f'Iron collected {kiln} minecraft:iron_ingot count=1' not in messages):
            raise ValueError('different iron furnace')
    elif ('铁锭或粗铁 ×1（制作灯笼' not in messages.partition('LANTERN offered raw=1')[0]
          or 'LANTERN offered raw=1 ' not in messages or f'Iron loaded {kiln} ' not in messages):
        raise ValueError('missing requested iron')
    phase['lantern_kiln'] = kiln
    return prefix


def check_meal_copy(game, record, phase, log):
    """This short food check may not replace any iron receipt or advance the blocked worksite."""
    parent = record['config']['start_copy']
    world, save, files, result, steps, _ = inspect_start(parent, after_lantern=True, after_nuggets=True)
    if (world != record['world_id'] or str(save) != record['source'] or result != record['previous_result']
            or steps != record['previous_steps'] or steps != phase['closed']['steps'] or steps != phase['ration_steps']
            or any((game / p.name).read_bytes() != p.read_bytes() for p in files)
            or {p.name for p in game.glob('*-delivery-*.txt') if not p.name.startswith('ration-')}
            != {p.name for p in files[:-3]} or len(list(game.glob('ration-delivery-*.txt'))) != 1):
        raise ValueError('changed supply history or construction during meal check')
    messages = log_text(log)
    fed = re.findall(r'MEALS verified day=(\d+) steps=(\d+) remaining=0 hunger=\[(\d+), (\d+), (\d+)\]', messages)
    if (len(fed) != 1 or int(fed[0][0]) != phase['ration_day'] or int(fed[0][1]) != steps
            or any(not 70 <= int(n) <= 100 for n in fed[0][2:]) or 'NUGGETS offered' in messages
            or 'LANTERN offered' in messages or phase['stage'] == 'restart' and (
                phase['ration_day'] <= record['phases'][0]['ration_day'] or 'SURVIVAL ration request' in messages)):
        raise ValueError('unverified meal recovery or replay')
    phase['meal_hunger'] = list(map(int, fed[0][2:]))


def check_rations(game, record, phase, world, delivery, log):
    lines = (game / f'ration-delivery-{delivery}.txt').read_text(encoding='utf8').splitlines()
    parts = lines[0].split() if len(lines) == 1 else []
    if (len(parts) != 6 or parts[:3] != record['previous_result'].split()[3:6]
            or parts[0] != world or parts[3] != delivery):
        raise ValueError('foreign ration delivery')
    loaves, deadline = map(int, parts[4:])
    cfg = record.get('config', {})
    meal_check = cfg.get('hall_meals')
    split = bool(cfg.get('split_meals'))
    first = int(split)
    kind = 'MEALS' if meal_check else 'RATIONS'
    prefix = f"PASS {kind} {phase['stage'].upper()} {world} {delivery} bread={loaves} stored=0 deadline={deadline} "
    match = re.fullmatch(re.escape(prefix) + r'day=(\d+) (\d+)/1153', phase.get('result', ''))
    if not match or not 1 <= loaves <= 6 or not record['previous_steps'] <= int(match[2]) < 1153:
        raise ValueError('invalid ration receipt')
    day = int(match[1])
    messages = log_text(log)
    offers = re.findall(r'RATIONS offered bread=(\d+) deadline=(\d+) day=(\d+) '
                        r'box=BlockPos\{x=(-?\d+), y=(-?\d+), z=(-?\d+)\}', messages)
    meals = re.findall(r'Founding ration worker=(\S+) hall=(\S+) hunger=(\d+)->(\d+) remaining=(\d+)', messages)
    if phase['stage'] == 'delivery':
        if (phase['id'] != delivery or not 0 < day < deadline or len(offers) != 1
                or tuple(map(int, offers[0][:2])) != (loaves - first, deadline) or int(offers[0][2]) >= day
                or len(meals) != loaves or messages.count('Founding ration worker=') != loaves
                or messages.count('RATIONS offered bread=') != 1):
            raise ValueError('missing or repeated ration offer or meal')
        notice = messages.partition('RATIONS offered bread=')[0]
        box = ', '.join(offers[0][3:])
        if split:
            partial = re.findall(r'RATIONS first bread=1 requested=(\d+) deadline=(\d+) day=(\d+) '
                                 r'box=BlockPos\{x=(-?\d+), y=(-?\d+), z=(-?\d+)\}', notice)
            before, _, rest = notice.partition('RATIONS first bread=')
            if (not meal_check or loaves < 2 or len(partial) != 1 or messages.count('RATIONS first bread=') != 1
                    or tuple(map(int, partial[0][:2])) != (loaves, deadline) or partial[0][3:] != offers[0][3:]
                    or not 0 < int(partial[0][2]) < int(offers[0][2]) or 'Founding ration worker=' in before
                    or rest.count('Founding ration worker=') != 1
                    or not any('SURVIVAL ration request ' in line and
                               f'请将面包×{loaves} 放入市政厅工地箱 ({box})' in line for line in before.splitlines())):
                raise ValueError('missing partial handoff or wrong initial request')
            notice = rest.partition('Founding ration worker=')[2]
            if '以下为还需补送的数量' not in notice or messages.count('SURVIVAL ration request ') != 2:
                raise ValueError('missing or repeated remaining request')
        elif 'RATIONS first bread=' in messages:
            raise ValueError('unexpected partial handoff')
        if ('Founding ration worker=' in notice or not any(
                'SURVIVAL ration request ' in line and f'请将面包×{loaves - first} 放入' in line
                and f'工地箱 ({box})' in line for line in notice.splitlines())):
            raise ValueError('missing or mismatched ration request')
        if cfg.get('meal_feedback') or split:
            last = messages.rpartition('Founding ration worker=')[2]
            receipt = f'SURVIVAL ration confirmed [Civitas] 开工口粮已补齐，市政厅工地箱 ({box}) 还剩面包×0。'
            if messages.count('SURVIVAL ration confirmed ') != 1 or receipt not in last:
                raise ValueError('missing, repeated or premature meal confirmation')
        crew = (game / f'founding-{world}.txt').read_text(encoding='utf8').splitlines()[0].split()
        workers = {entry.split('=')[0] for entry in crew[2:]}
        if crew[:2] != parts[1:3] or len(workers) != 3:
            raise ValueError('foreign ration crew')
        balances = [0] * first + list(range(loaves - first - 1, -1, -1))
        for left, (worker, hall, before, after, stock) in zip(balances, meals):
            if (worker not in workers or hall != parts[2] or int(before) >= 70
                    or int(after) != min(100, int(before) + 45) or int(stock) != left):
                raise ValueError('unbalanced ration consumption')
        record['ration_receipt'] = lines[0]
    elif (phase['id'] == delivery or record['ration_receipt'] != lines[0]
          or (day >= deadline if meal_check else day <= deadline)
          or 'RATIONS offered bread=' in messages or 'Founding ration worker=' in messages
          or 'SURVIVAL ration confirmed ' in messages or 'RATIONS first bread=' in messages):
        raise ValueError('replayed supply or missed emigration deadline')
    phase.update(ration_day=day, ration_steps=int(match[2]))
    return prefix


def check_seed_handoff(game, record, phase, world, log):
    token = phase['id']
    receipt = game / f'seed-handoff-{token}.txt'
    lines = receipt.read_text(encoding='utf8').splitlines() if receipt.exists() else []
    parts = lines[0].split() if len(lines) == 1 else []
    if (len(parts) != 6 or parts[0] != world or parts[:3] != record['previous_result'].split()[3:6]
            or parts[3] == parts[4]):
        raise ValueError('missing or foreign seed receipt')
    donor, grower = parts[3:5]
    initial = int(parts[5])
    if not 2 <= initial <= 9:
        raise ValueError('expected one natural seed batch')
    batch = initial - 1
    prefix = f'PASS SEED {world} {token} '
    match = re.fullmatch(re.escape(prefix) + r'sent=(\d+) picked=(\d+) fed=(\d+) retained=1\+1 stored=0 crops=3',
                         phase.get('result', ''))
    if not match or not 0 < int(match[1]) < int(match[2]) or int(match[3]) != batch:
        raise ValueError('invalid seed transfer result')
    trial = 'SEED trial ' + lines[0] + ' step='
    messages = log_text(log)
    if messages.count(trial) != 1:
        raise ValueError('missing or repeated seed trial')
    moves = re.findall(r'(?:Seed deposit|Seed pickup|Compost fed seed) worker=[^\r\n]+',
                       messages.split(trial, 1)[1])
    if (len(moves) != batch + 2
            or moves[0] != f'Seed deposit worker={donor} count={batch} retained=1'
            or moves[1] != f'Seed pickup worker={grower} count={batch} held={batch + 1}'):
        raise ValueError('unbalanced deposit or pickup')
    for held, move in zip(range(batch, 0, -1), moves[2:]):
        if not re.fullmatch(re.escape(f'Compost fed seed worker={grower}') + rf' stage=[0-6] held={held} reserve=1', move):
            raise ValueError('invalid compost feed or depleted reserve')
    record['seed_transfer'] = dict(initial=initial, transferred=batch, consumed=batch, retained=2)
    return prefix


def check_flower_receipt(game, record, phase, world, delivery):
    """Validate the actual batch, including materials carried across the restart."""
    receipt = game / f'flower-delivery-{delivery}.txt'
    lines = receipt.read_text(encoding='utf8').splitlines() if receipt.is_file() else []
    if len(lines) != 1:
        raise ValueError('expected one real delivery')
    parts = lines[0].split()
    if (len(parts) != 8 or parts[0] != world or parts[3] != delivery
            or parts[4] not in ('minecraft:poppy', 'minecraft:dandelion')
            or not record['previous_steps'] <= int(parts[5]) < 1153
            or parts[6:] != ['minecraft:bone_meal', '1']
            or record['previous_result'].split()[3:6] != parts[:3]):
        raise ValueError('incorrect flower delivery')
    stage = phase['stage']
    expected = f'PASS FLOWER {stage.upper()} {world} {delivery} {parts[1]} {parts[2]} {parts[5]}->'
    pattern = re.escape(expected) + r'(\d+) meal=1 ' + re.escape(parts[4]) + r'=(\d+)\+(\d+)\+(\d+)'
    match = re.fullmatch(pattern, phase.get('result', ''))
    if not match:
        raise ValueError('incomplete flower accounting')
    steps, placed, held, stored = map(int, match.groups())
    batch = 3 if parts[4] == 'minecraft:poppy' else 2
    if not 0 < placed <= steps - int(parts[5]) or steps > 1153 or placed + held + stored != batch:
        raise ValueError('incorrect flower stock or progress')
    if stage == 'delivery':
        record['delivery'] = lines[0]
    elif (record['delivery'] != lines[0] or steps < record['phases'][0]['flower_steps']
          or placed < record['phases'][0]['flower_placed']):
        raise ValueError('delivery changed or progress rolled back on reload')
    phase.update(flower_steps=steps, flower_placed=placed, flower_held=held, flower_stored=stored)
    return expected


def check_closed_charter(launch, launcher, game, folder, deadline, stage, world, minimum, *, after_hall=False):
    """Require a separate read of the final on-disk town after the client has exited."""
    cp = str((launcher / 'mods/civitas.jar').resolve()) + os.pathsep + launch['auditCp']
    args = ['-Xmx256m', '-cp', cp, 'com.civitas.FoundingSaveAudit', world, str(minimum)]
    if after_hall:
        args.append('after-hall')
    log = folder / (stage + '-audit.log')
    command = argfile(folder / (stage + '-audit.args'), args, 'mbcs' if os.name == 'nt' else 'utf8')
    try:
        run([launch['java'], command], log, deadline, game)
    except RuntimeError as exc:
        error = re.search(r'java\.lang\.AssertionError: ([^\r\n]+)', log_text(log))
        if error:
            raise ValueError('closed charter: ' + error[1]) from exc
        raise
    lines = [line for line in log_text(log).splitlines() if line.startswith('CHARTER SAVED ')]
    residents = r'(1|2|3)' if after_hall else r'(3)'
    match = re.fullmatch(r'CHARTER SAVED ' + re.escape(world)
                         + r' steps=(\d+) residents=' + residents
                         + r' treasury=(\d+) wages=(\d+) grant=(-1|500000)'
                         + (r'(?: ledger=(\d+))?' if after_hall else r''),
                         lines[0]) if len(lines) == 1 else None
    if not match:
        raise ValueError('missing or ambiguous closed charter audit')
    groups = match.groups()
    steps, residents, treasury, wages, grant = map(int, groups[:5])
    if (not minimum <= steps <= 1153 or grant != (500000 if steps == 1153 else -1)
            or (not after_hall and treasury + wages != max(0, grant))
            or after_hall and (steps != 1153 or grant != 500000)):
        raise ValueError('inconsistent closed charter audit')
    closed = dict(steps=steps, residents=residents, treasury=treasury, wages=wages, grant=grant)
    if after_hall and groups[5] is not None:
        closed['ledger'] = int(groups[5])
    return closed


def client(folder, deadline, case, record):
    launcher = folder.parent / 'prepare'
    launch = json.loads((launcher / 'launch.json').read_text(encoding='utf8'))
    farm = case['scenario'] == 'survival-loop' and 'source' in case
    if not farm:
        result_name, world_prefix = {
            'roadmap-queue': ('roadmap-queue', 'RoadmapAssets-'),
            'roadmap-assets': ('roadmap-assets', 'RoadmapAssets-'),
            'survival-loop': ('SURVIVAL', 'SurvivalLoop-'),
            'hall-supply': ('HALL-SUPPLY', 'ShopBuild-'),
            'hall-solo': ('HALL-SUPPLY', 'ShopBuild-'),
            'hall-ground': ('HALL-SUPPLY', 'ShopBuild-'),
            'hall-fitout': ('HALL-SUPPLY', 'ShopBuild-'),
            'hall-order': ('HALL-ORDER', 'HallOrder-'),
            'hall-scaffold': ('HALL-SUPPLY', 'ShopBuild-'),
            'hall-complete': ('HALL-SUPPLY', 'ShopBuild-'),
            'hall-frame': ('HALL-SUPPLY', 'ShopBuild-'),
            'shop-meal': ('NATURAL-MEAL', 'ShopBuild-'),
            'shop-return': ('WHEAT-RETURN', 'ShopBuild-'),
            'shop-market': ('SHOP-BUILD', 'ShopBuild-'),
            'shop-market-walls': ('SHOP-WALLS', 'ShopBuild-'),
            'shop-bakery-walls': ('SHOP-WALLS', 'ShopBuild-'),
            'shop-market-ground': ('SHOP-BUILD', 'ShopBuild-'),
            'shop-bakery-ground': ('SHOP-BUILD', 'ShopBuild-'),
            'shop-bakery': ('SHOP-BUILD', 'ShopBuild-'),
            'citizen-gathering': ('CITIZEN-GATHERING', 'CitizenGatheringAi-'),
            'gather-work': ('GATHER-WORK', 'CitizenGatheringAi-'),
            'farm-seeds': ('FARM-SEEDS', 'LumberAi-'),
            'farm-water': ('FARM-WATER', 'LumberAi-'),
            'farm-growth': ('FARM-GROWTH', 'LumberAi-'),
            'farm-market': ('FARM-MARKET', 'LumberAi-'),
            'farm-relief': ('FARM-RELIEF', 'LumberAi-'),
            'farm-reopen': ('FARM-REOPEN', 'LumberAi-'),
            'farm-arrival': ('FARM-ARRIVAL', 'LumberAi-'),
            'farm-chain': ('FARM-CHAIN', 'LumberAi-'),
            'farm-site': ('FARM-SITE', 'LumberAi-'),
            'farm-field': ('FARM-FIELD', 'LumberAi-'),
            'farm': ('FARM', 'LumberAi-'),
        }[case['scenario']]
    game = folder / ('r208-farm/game' if farm else 'game')
    record['game'] = str(game)
    temp = game / 'tmp'
    temp.mkdir(parents=True)
    shutil.copytree(launcher / 'mods', game / 'mods')
    world = copy_farm(case, game, record) if farm else None
    survival = case['scenario'] == 'survival-loop' and not farm
    shop = case['scenario'] in ('shop-market', 'shop-bakery', 'shop-meal', 'shop-return',
                                'shop-market-ground', 'shop-bakery-ground', 'shop-market-walls', 'shop-bakery-walls',
                                'hall-supply', 'hall-solo', 'hall-ground', 'hall-fitout', 'hall-complete', 'hall-frame', 'hall-scaffold')
    (game / 'options.txt').write_text(
        'version:3955\nlang:zh_cn\nrenderDistance:6\nsimulationDistance:8\nonboardAccessibility:false\nguiScale:2\nsoundCategory_master:0.0\n'
        + ('maxFps:10\nenableVsync:false\ngraphicsMode:0\n' if survival or shop else ''),
        encoding='utf8')
    previous = WORLD if farm else None
    if 'stalled' in case:
        previous, world = copy_stalled_farm(case['stalled'], game, record)
    if 'harvest' in case:
        previous, world = copy_growth(case['harvest'], game, record, completed=False, harvest=True)
    stages = ['restart'] if farm else ['stop', 'restart']
    if 'shop_copy' in case:
        world = copy_shop(case['shop_copy'], case['scenario'].split('-')[1], game, record)
    if 'start_copy' in case:
        previous, world = copy_start(case['start_copy'], game, record,
                                     after_lantern=bool(case.get('after_lantern')),
                                     after_nuggets=bool(case.get('after_nuggets')),
                                     after_hall=bool(case.get('after_hall')))
        stages = ['delivery', 'restart'] if any(case.get(k) for k in ('flower_meal', 'rations', 'lantern')) else ['restart']
        if 'glass_source' in record and (len(stages) != 1 or case.get('seed_handoff') or case.get('nuggets')):
            raise ValueError('complete the saved glass batch before any controlled delivery')
    if case['scenario'] in ('farm-arrival', 'farm-reopen'):
        import hashlib
        import zipfile
        archive = ROOT / '测试存档/R361/farm-chain.zip'
        digest = 'c6e73ca76f1c4232857d5c8b33cae2eac6a936575af16a8d12052029ac364fde'
        if case['scenario'] == 'farm-reopen':
            archive = ROOT / '测试存档/R362/arrival.zip'
            digest = 'aadbaa543f4bfa3eb4afdccc1a7b45b482cb231463518f35667d4fb8b520793b'
        if hashlib.sha256(archive.read_bytes()).hexdigest() != digest:
            raise ValueError(f'wrong {archive.parent.name} archive')
        with zipfile.ZipFile(archive) as source:
            source.extractall(game)
        previous = 'e4b4673f-07bc-406a-a8da-c8de6f47575c'
        world = world_prefix + previous
        stages = ['run']
    if case['scenario'] in ('farm-chain', 'farm-site', 'farm-field', 'farm-growth', 'farm-water', 'farm-seeds', 'gather-work', 'roadmap-queue', 'roadmap-assets'):
        stages = ['run']
    if 'accepted' in case:
        previous, world = copy_growth(case['accepted'], game, record, completed=True)
        stages = ['stop', 'restart'] if case['scenario'] == 'farm-market' else ['restart']
    for stage in stages:
        if case['scenario'] == 'hall-order':
            if stage == 'stop':
                source = launcher / 'r237' / 'build/history'
                game = folder / 'r237-game'
                temp = game / 'tmp'
                temp.mkdir(parents=True)
                shutil.copytree(source / 'mods', game / 'mods')
                shutil.copy2(folder / 'game/options.txt', game / 'options.txt')
                launch = json.loads((source / 'launch.json').read_text(encoding='utf8'))
            else:
                original = game / 'saves' / world
                initial = snapshot(original)
                game = folder / 'game'
                temp = game / 'tmp'
                shutil.copytree(original, game / 'saves' / world, ignore=shutil.ignore_patterns('session.lock'))
                launch = json.loads((launcher / 'launch.json').read_text(encoding='utf8'))
        token = str(uuid.uuid4())
        args = launch['args'].copy()
        args[args.index('--gameDir') + 1] = str(game)
        jvm = [s for s in launch['jvm'] if not s.startswith(('-Dcivitas.smoke', '-Xmx',
               '-Djava.io.tmpdir=', '-Djna.tmpdir=', '-Dorg.lwjgl.system.SharedLibraryExtractPath=',
               '-Dio.netty.native.workdir='))]
        jvm += [f"-Xmx{case['heap_mb']}m", '-XX:+UseSerialGC', '-XX:ActiveProcessorCount=3', '-Dcivitas.smoke=' + token,
                '-Dcivitas.smokeScenario=' + case['scenario']]
        for key in ['java.io.tmpdir', 'jna.tmpdir', 'org.lwjgl.system.SharedLibraryExtractPath',
                    'io.netty.native.workdir']:
            jvm.append(f'-D{key}={temp}')
        if 'accepted' in case:
            jvm.append('-Dcivitas.growthReload=true')
            if case['scenario'] == 'farm-market' and stage == 'restart':
                jvm.append('-Dcivitas.mealStop=' + record['phases'][0]['id'])
        if 'harvest' in case:
            jvm.append('-Dcivitas.continueHarvest=true')
        if case.get('hoe_planks'):
            jvm.append('-Dcivitas.supplyHoePlanks=true')
        if survival:
            jvm.append('-Dcivitas.survivalStart=true')
            if 'start_copy' in case:
                ticks = case['ticks']
                if case.get('stop_at_glass'):
                    jvm.append('-Dcivitas.stopAtGlass=true')
                if case.get('stop_at_campfire'):
                    jvm.append('-Dcivitas.stopAtCampfire=true')
                if case.get('nuggets'):
                    jvm.append('-Dcivitas.supplyNuggets=true')
                    if case.get('next_lantern'):
                        jvm.append('-Dcivitas.nextLantern=true')
                if case.get('lantern'):
                    delivery = token if stage == 'delivery' else record['phases'][0]['id']
                    jvm.append('-Dcivitas.lanternDelivery=' + delivery)
                if case.get('rations'):
                    delivery = token if stage == 'delivery' else record['phases'][0]['id']
                    jvm.append('-Dcivitas.rationDelivery=' + delivery)
                    if case.get('hall_meals'):
                        jvm.append('-Dcivitas.checkHallMeals=true')
                        if case.get('split_meals'):
                            jvm.append('-Dcivitas.splitHallMeals=true')
                if case.get('seed_handoff'):
                    jvm.append('-Dcivitas.seedHandoff=true')
                if case.get('flower_meal'):
                    delivery = token if stage == 'delivery' else record['phases'][0]['id']
                    jvm.append('-Dcivitas.flowerDelivery=' + delivery)
                    if stage == 'restart':
                        ticks = 1200
                jvm += [f"-Dcivitas.startTicks={ticks}", f"-Dcivitas.startRate={case['rate']}",
                        f"-Dcivitas.startSteps={record['previous_steps']}"]
                if case.get('after_hall'):
                    jvm.append('-Dcivitas.afterHall=true')
        if 'shop_copy' in case:
            jvm.append('-Dcivitas.shopFloor=' + record['world_id'])
        if previous:
            jvm.append('-Dcivitas.resume=' + previous)
        if previous or 'shop_copy' in case:
            args += ['--quickPlaySingleplayer', world]
        command = jvm + ['-cp', launch['cp'], launch['main']] + args
        log = folder / (stage + '.log')
        phase = {'stage': stage, 'id': token, 'start': time.time(), 'log': str(log)}
        record.setdefault('phases', []).append(phase)
        result = game / f'result-{token}.txt'
        try:
            run([launch['java'], argfile(folder / (stage + '.args'), command, 'mbcs' if os.name == 'nt' else 'utf8')], log, deadline, game)
        finally:
            phase['end'] = time.time()
            if result.exists():
                phase['result'] = result.read_text(encoding='utf8').splitlines()[0][:240]
            if log.exists():
                rates = re.findall(r'TEST RATE target=(\S+) actual=(\S+) restored=(\S+)',
                                   log_text(log))
                if rates:
                    phase['tps'] = dict(zip(('target', 'actual', 'restored'), map(float, rates[-1])))
        expected = 'PASS SURVIVAL RESTART ' + WORLD if farm else f'PASS {result_name} {stage.upper()} '
        if case['scenario'] in ('roadmap-queue', 'roadmap-assets'):
            expected = f'PASS {result_name} kinds=64 cases=1024 replies=992 overviews=32 errors=0'
        if case['scenario'] == 'hall-order' and stage == 'restart':
            if snapshot(original) != initial:
                raise ValueError('R237 source world changed')
            expected += previous + ' R237 copies=4 skipped=0'
        if (survival or shop or case['scenario'] == 'farm-relief') and stage == 'restart':
            expected += previous + ' '
        if case.get('rations'):
            expected = check_rations(game, record, phase, previous, delivery, log)
        if case.get('lantern'):
            expected = check_lantern(game, record, phase, previous, delivery, log)
        if case.get('seed_handoff'):
            expected = check_seed_handoff(game, record, phase, previous, log)
        if case.get('flower_meal'):
            expected = check_flower_receipt(game, record, phase, previous, delivery)
        if shop:
            if stage == 'stop':
                expected += 'restart fixture ready ' + token + ' '
            expected += case['scenario'].removeprefix('shop-') + ' '
        rate = 20 if shop and stage == 'restart' else case.get('rate')
        if rate is not None and (phase.get('tps', {}).get('restored') != 20 or phase['tps']['target'] != rate):
            raise ValueError(phase.get('result', 'missing TPS restoration'))
        if shop and stage == 'restart' and not 19 <= phase['tps']['actual'] <= 21:
            raise ValueError('shop restart outside normal speed')
        # Supplied no-new-delivery continues may run at 120 TPS; only enforce the 19–21 band at normal speed.
        if case.get('after_lantern') and case.get('rate', 20) == 20 and not 19 <= phase['tps']['actual'] <= 21:
            raise ValueError('supplied charter restart outside normal speed')
        if not phase.get('result', '').startswith(expected):
            raise ValueError(phase.get('result', 'missing result'))
        if stage == 'run' and not previous:
            world = world_prefix + token
        if stage == 'stop':
            if 'restart fixture ready ' + token not in phase['result']:
                raise ValueError('missing restart marker')
            if 'shop_copy' in case:
                previous = token
            elif 'accepted' not in case:
                previous, world = token, world_prefix + token
        if not (game / 'saves' / world / 'level.dat').exists():
            raise ValueError('missing world')
        if survival:
            minimum = record.get('previous_steps', 0)
            if len(record['phases']) > 1:
                minimum = max(minimum, record['phases'][-2]['closed']['steps'])
            if case.get('flower_meal'):
                minimum = max(minimum, phase['flower_steps'])
            elif not case.get('seed_handoff'):
                progress = re.search(r' (\d+)/1153$', phase['result'])
                if not progress or int(progress[1]) < minimum:
                    raise ValueError('missing or rolled-back charter progress')
                minimum = int(progress[1])
            phase['closed'] = check_closed_charter(launch, launcher, game, folder, deadline, stage,
                                                    world.removeprefix('SurvivalLoop-'), minimum,
                                                    after_hall=bool(case.get('after_hall')))
            if case.get('after_hall'):
                marker = game / f'warehouse-{previous}.txt'
                if not marker.is_file():
                    raise ValueError('missing after-hall warehouse receipt')
                lines = marker.read_text(encoding='utf8').splitlines()
                if not lines or not re.fullmatch(
                        r'[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}',
                        lines[0].strip()):
                    raise ValueError('invalid after-hall warehouse identity')
                phase['warehouse'] = lines[0].strip()
                if len(lines) > 1:
                    phase['warehouse_progress'] = lines[1].strip()
                if phase['closed']['grant'] != 500000 or phase['closed']['steps'] != 1153:
                    raise ValueError('after-hall closed charter lost founding grant')
                # When continuing a prior after-hall warehouse, long runs must advance it
                # unless the store was already COMPLETE (then hut approval is the next gate).
                try:
                    src_proof = json.loads(Path(case['start_copy']).read_text(encoding='utf8'))
                    prior_line = src_proof['phases'][-1].get('warehouse_progress', '')
                    now_line = lines[1] if len(lines) > 1 else ''
                    prior_match = re.search(r'(\d+)/1225', prior_line)
                    now_match = re.search(r'(\d+)/1225', now_line)
                    prior_complete = 'status=COMPLETE' in prior_line
                    now_complete = 'status=COMPLETE' in now_line
                    if (prior_match and now_match and case.get('ticks', 0) > 2000
                            and not (prior_complete and now_complete)
                            and int(now_match[1]) <= int(prior_match[1])):
                        raise ValueError('after-hall warehouse did not advance '
                                         + prior_match[1] + ' -> ' + now_match[1])
                    if (prior_complete and now_complete and case.get('ticks', 0) > 2000
                            and not re.search(r'huts=[1-9]', now_line)):
                        raise ValueError('after-hall builder_hut not approved after warehouse complete')
                    if (prior_match and src_proof['phases'][-1].get('warehouse')
                            and phase.get('warehouse') != src_proof['phases'][-1].get('warehouse')):
                        raise ValueError('after-hall warehouse identity changed')
                except (KeyError, TypeError, OSError, IndexError):
                    pass
            if case.get('hall_meals'):
                check_meal_copy(game, record, phase, log)
            elif case.get('nuggets') or case.get('after_nuggets'):
                from nugget_audit import history
                identity = (game / f'loop-{previous}.txt').read_text(encoding='utf8').strip()
                history(game, record, previous, identity)
            if case.get('stop_at_glass'):
                from glass_audit import checkpoint
                site = (game / f'loop-{previous}.txt').read_text(encoding='utf8').split()[1]
                phase['glass'] = checkpoint(game / 'saves' / world, log, site, record['previous_steps'],
                                            phase['closed']['steps'])
            if 'glass_source' in record:
                from glass_audit import check_collection
                if phase['closed']['steps'] <= record['previous_steps']:
                    raise ValueError('no new construction after glass reload')
                phase['glass_collection'] = check_collection(log_text(log).splitlines(),
                                                             record['glass_source'])
            if case.get('stop_at_campfire'):
                from kelp_audit import verify_checkpoint
                phase['cooking'] = verify_checkpoint(game / 'saves' / world, log, record['previous_steps'],
                                                     phase['closed']['steps'])


def execute(root, name, config, action):
    folder = root / name
    folder.mkdir()
    record = dict(name=name, config=config, start=time.time(), status='PASS')
    try:
        action(folder, time.monotonic() + config['timeout'], record)
    except subprocess.TimeoutExpired as exc:
        record.update(status='TIMEOUT', error=str(exc)[:300])
    except Exception as exc:
        record.update(status='FAIL', error=str(exc)[:300])
    record['seconds'] = round(time.time() - record['start'], 2)
    (folder / 'report.json').write_text(json.dumps(record, indent=2), encoding='utf8')
    print(name, record['status'], record['seconds'], record.get('error', ''), flush=True)
    return record


def check(folder, deadline, record):
    name = record['name']
    if name == 'logic':
        logic(folder, deadline)
    elif name in ('assets', 'blueprints'):
        script = 'audit_era_assets' if name == 'assets' else 'check_blueprints'
        log = folder / 'audit.log'
        run([sys.executable, 'tools/' + script + '.py'], log, deadline)
        if name == 'blueprints' and not re.search(r'failed 0 of [1-9]\d*\s*$', log.read_text(encoding='utf8')):
            raise ValueError(log.read_text(encoding='utf8').splitlines()[-1])
    else:
        client(folder, deadline, record['config'], record)


def game_config(name, args):
    cfg = CASES[name].copy()
    if name.endswith('-walls'):
        cfg['shop_copy'] = str(args.shop_copies[name].resolve())
    if name == 'survival-start' and args.continue_start:
        cfg.update(start_copy=str(args.continue_start.resolve()), rate=args.start_rate or 20,
                   ticks=args.start_ticks or 24000, timeout=3000,
                   condition='unassisted survival charter copy, natural day cycle, hall must progress')
        if args.after_hall:
            rate = args.start_rate or 120
            # Prefer a long 120 TPS sample when continuing an already-approved warehouse.
            cfg.update(after_lantern=True, after_nuggets=True, after_hall=True, rate=rate,
                       ticks=args.start_ticks or (48000 if rate == 120 else 3200),
                       timeout=max(cfg.get('timeout', 3000), 5400 if rate == 120 else 1800),
                       condition='completed hall, mayor UI warehouse approval/resume, real construction, no new delivery')
        if args.after_nuggets:
            # No new supply: allow 120 TPS observation; default longer at 120 than the 20 TPS 3200-tick sample.
            rate = args.start_rate or 20
            cfg.update(after_lantern=True, after_nuggets=True,
                       ticks=args.start_ticks or (12000 if rate == 120 else 3200),
                       condition='supplied charter, prior raw iron and nugget deficit, no new delivery')
        if args.supply_next_lantern:
            cfg.update(after_lantern=True, after_nuggets=True, nuggets=True, next_lantern=True,
                       ticks=args.start_ticks or 2400,
                       condition='controlled charter, preserve all deliveries and supply only the next lantern deficit')
        if args.supply_lantern_nuggets:
            cfg.update(after_lantern=True, nuggets=True, ticks=args.start_ticks or 2400,
                       condition='controlled charter, previous raw iron and one requested nugget shortfall')
        if args.after_lantern:
            rate = args.start_rate or 20
            cfg.update(after_lantern=True,
                       ticks=args.start_ticks or (12000 if rate == 120 else 4200),
                       condition='supplied charter, one previous raw iron, no further deliveries')
        if args.stop_at_glass:
            cfg.update(stop_at_glass=True, condition=cfg['condition'] + ', save during glass smelting')
        if args.stop_at_campfire:
            cfg.update(stop_at_campfire=True, condition='unassisted charter progress, save while cooking kelp')
        if args.check_seed_handoff:
            cfg.update(seed_handoff=True, ticks=args.start_ticks or 9000, rate=args.start_rate or 120,
                       condition='unassisted crop plot copy, observe real hauler seeds through compost')
        if args.check_hall_meals:
            cfg.update(after_lantern=True, after_nuggets=True, hall_meals=True, rations=True,
                       meal_feedback=True, split_meals=args.split_hall_meals,
                       ticks=args.start_ticks or 1600,
                       condition='requested bread after iron deliveries, recover and reopen before emigration deadline')
        if args.supply_rations:
            cfg.update(rations=True, ticks=args.start_ticks or 3200,
                       condition='controlled charter copy, requested bread once, reload past migration deadline')
        if args.supply_lantern_iron:
            cfg.update(lantern=True, single_lantern_request=True, ticks=args.start_ticks or 3200,
                       condition='controlled charter copy, requested raw iron once, reload during smelting')
        if args.supply_flower_meal:
            cfg.update(flower_meal=True, ticks=args.start_ticks or 3200,
                       condition='controlled charter copy, one requested bone meal, no delivery on restart')
    if name == 'farm-growth' and args.continue_growth:
        cfg['stalled'] = str(args.continue_growth.resolve())
        if args.supply_hoe_planks:
            cfg.update(hoe_planks=True, condition='flat construction copy, four spruce planks only on hoe request')
    if name == 'farm-growth' and args.continue_harvest:
        cfg.update(harvest=str(args.continue_harvest.resolve()),
                   condition='finished flat farm after growth timeout, resample all 56 plots, no supplies')
    if name == 'farm-growth' and args.reload_growth:
        cfg.update(accepted=str(args.reload_growth.resolve()), rate=20, timeout=240,
                   condition='completed flat farm, normal restart, 600 ticks, no new supplies')
    if name == 'farm-growth' and args.market_growth:
        cfg.update(accepted=str(args.market_growth.resolve()), rate=20, timeout=480, scenario='farm-market',
                   condition='harvest copy, instant bakery and market, controlled hunger, existing wheat and savings')
    if name == 'farm-reload' and args.resume:
        cfg['checkpoint'] = str(args.resume.resolve())
    if args.timeout:
        cfg['timeout'] = args.timeout
    return cfg


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--list', action='store_true')
    parser.add_argument('--audit-nuggets', type=Path, help='read-only replay of a requested nugget handoff')
    parser.add_argument('--audit-glass', type=Path, help='verify prior furnace slots and first pickup after restart')
    parser.add_argument('--audit-kelp', type=Path, help='read-only replay of a closed kelp continuation')
    parser.add_argument('--case', action='append', choices=CASES, default=[])
    parser.add_argument('--tag', action='append', default=[],
                        choices=sorted({t for c in CASES.values() for t in c['tags']}))
    parser.add_argument('--retry', type=Path)
    parser.add_argument('--continue-shop', type=Path, action='append', default=[],
                        help='continue a PASS shop-market-ground or shop-bakery-ground report on a copy')
    parser.add_argument('--continue-start', type=Path, help='continue an accepted survival-start in a fresh copy')
    parser.add_argument('--after-hall', action='store_true',
                        help='continue a completed 1153/1153 hall: mayor UI warehouse approval and real construction')
    parser.add_argument('--after-nuggets', action='store_true', help='retain all prior deliveries, no new supply')
    parser.add_argument('--supply-next-lantern', action='store_true',
                        help='retain previous nugget receipts and supply one newly requested lantern deficit')
    parser.add_argument('--supply-lantern-nuggets', action='store_true',
                        help='separate copy with previous raw iron, give only the next requested nugget deficit')
    parser.add_argument('--after-lantern', action='store_true', help='retain a prior lantern delivery, no new supply')
    parser.add_argument('--start-ticks', type=int, help='server ticks in the charter copy (default 24000)')
    parser.add_argument('--start-rate', type=int, choices=[20, 120], help='charter copy TPS (default 20)')
    parser.add_argument('--stop-at-glass', action='store_true',
                        help='save after progress during a charter glass batch, no new deliveries')
    parser.add_argument('--stop-at-campfire', action='store_true',
                        help='save an unassisted continuation after progress while real kelp is cooking')
    parser.add_argument('--supply-lantern-iron', action='store_true',
                        help='supply one requested raw iron and reload its furnace at 20 TPS')
    parser.add_argument('--check-hall-meals', action='store_true',
                        help='verify requested bread and immediate reload after prior nugget handoffs at 20 TPS')
    parser.add_argument('--split-hall-meals', action='store_true',
                        help='give one loaf first and wait for the updated request before delivering the rest')
    parser.add_argument('--supply-rations', action='store_true',
                        help='give the requested bread once in a pre-emigration copy and test the old deadline')
    parser.add_argument('--check-seed-handoff', action='store_true',
                        help='unassisted copy with three live crops, track spare seeds from hauler to compost')
    parser.add_argument('--supply-flower-meal', action='store_true',
                        help='in a charter copy deliver one bone meal on an actual flower request and reload')
    growth = parser.add_mutually_exclusive_group()
    growth.add_argument('--continue-growth', type=Path, help='diagnose a stalled farm-growth case in a new copy')
    growth.add_argument('--continue-harvest', type=Path, help='resample all plots after a verified growth timeout')
    growth.add_argument('--reload-growth', type=Path, help='restart a verified harvest at 20 TPS in a new copy')
    growth.add_argument('--market-growth', type=Path, help='test a bakery and paid meal on an accepted growth copy')
    parser.add_argument('--supply-hoe-planks', action='store_true',
                        help='supply four spruce planks only after the farmer requests them in a growth copy')
    parser.add_argument('--resume', type=Path, help='copy a PASS farm case report into farm-reload')
    parser.add_argument('--workers', type=int, choices=[1, 2], default=2)
    parser.add_argument('--timeout', type=int, help='override individual client timeout in seconds')
    args = parser.parse_args()
    for name, audit in (('audit_kelp', audit_kelp), ('audit_glass', audit_glass), ('audit_nuggets', audit_nuggets)):
        path = getattr(args, name)
        if path is None:
            continue
        if any(k != name and v != parser.get_default(k) for k, v in vars(args).items()):
            parser.error(f"--{name.replace('_', '-')} runs alone and never starts a client")
        try:
            print(json.dumps(audit(path.resolve(strict=True))))
        except (ValueError, OSError, KeyError, IndexError, TypeError, EOFError) as exc:
            parser.error(str(exc))
        return 0
    if args.list:
        print(json.dumps(CASES, indent=2))
        return 0
    if args.timeout is not None and args.timeout < 1:
        parser.error('timeout must be positive')
    args.shop_copies = {}
    for path in args.continue_shop:
        name = path.parent.name
        if name not in {f'shop-{k}-ground' for k in SHOP_FLOORS} or path.name != 'report.json':
            parser.error('--continue-shop requires a shop floor report.json')
        job = name.removesuffix('-ground') + '-walls'
        if job in args.shop_copies:
            parser.error('duplicate shop floor')
        args.shop_copies[job] = path
    jobs = set(args.case) | set(args.shop_copies)
    if args.continue_start:
        jobs.add('survival-start')
    if args.resume:
        jobs.add('farm-reload')
    if args.continue_growth or args.continue_harvest or args.reload_growth or args.market_growth:
        jobs.add('farm-growth')
    if args.retry:
        try:
            old = json.loads(args.retry.read_text(encoding='utf8'))
            for job in old['results']:
                if job['status'] == 'PASS' or job['name'] not in CASES:
                    continue
                jobs.add(job['name'])
                cfg = job.get('config', {})
                if job['name'].endswith('-walls') and 'shop_copy' in cfg:
                    args.shop_copies.setdefault(job['name'], Path(cfg['shop_copy']))
                if job['name'] == 'survival-start' and 'start_copy' in cfg and not args.continue_start:
                    args.continue_start = Path(cfg['start_copy'])
                    args.supply_flower_meal |= bool(cfg.get('flower_meal'))
                    args.check_hall_meals |= bool(cfg.get('hall_meals'))
                    args.split_hall_meals |= bool(cfg.get('split_meals'))
                    args.supply_rations |= bool(cfg.get('rations') and not cfg.get('hall_meals'))
                    args.supply_lantern_iron |= bool(cfg.get('lantern'))
                    args.supply_next_lantern |= bool(cfg.get('next_lantern'))
                    args.supply_lantern_nuggets |= bool(cfg.get('nuggets') and not cfg.get('next_lantern'))
                    args.after_hall |= bool(cfg.get('after_hall'))
                    args.after_nuggets |= bool(cfg.get('after_nuggets') and not cfg.get('next_lantern')
                                              and not cfg.get('hall_meals') and not cfg.get('after_hall'))
                    args.after_lantern |= bool(cfg.get('after_lantern') and not cfg.get('nuggets')
                                               and not cfg.get('after_nuggets') and not cfg.get('after_hall'))
                    args.check_seed_handoff |= bool(cfg.get('seed_handoff'))
                    args.stop_at_glass |= bool(cfg.get('stop_at_glass'))
                    args.stop_at_campfire |= bool(cfg.get('stop_at_campfire'))
                    if args.start_ticks is None:
                        args.start_ticks = int(cfg['ticks'])
                    if args.start_rate is None:
                        args.start_rate = int(cfg['rate'])
                if job['name'] == 'farm-growth' and not (args.continue_growth or args.continue_harvest or args.reload_growth or args.market_growth):
                    if cfg.get('scenario') == 'farm-market':
                        args.market_growth = Path(cfg['accepted'])
                    elif 'accepted' in cfg:
                        args.reload_growth = Path(cfg['accepted'])
                    elif 'harvest' in cfg:
                        args.continue_harvest = Path(cfg['harvest'])
                    elif 'stalled' in cfg:
                        args.continue_growth = Path(cfg['stalled'])
                        args.supply_hoe_planks |= bool(cfg.get('hoe_planks'))
                if job['name'] == 'farm-reload' and not args.resume and 'checkpoint' in cfg:
                    args.resume = Path(cfg['checkpoint'])
            if not jobs:
                parser.error('nothing to retry')
        except (ValueError, OSError, KeyError, TypeError) as exc:
            parser.error(str(exc))
    args.check_hall_meals |= args.split_hall_meals
    nugget_modes = sum((args.supply_lantern_nuggets, args.after_nuggets, args.supply_next_lantern))
    nugget_deliveries = args.supply_lantern_nuggets or args.supply_next_lantern
    if args.after_hall and (
            not args.continue_start
            or args.start_rate not in (None, 20, 120)
            or nugget_modes or args.after_lantern or args.supply_lantern_iron or args.supply_rations
            or args.supply_flower_meal or args.check_seed_handoff or args.check_hall_meals
            or args.stop_at_campfire or args.stop_at_glass):
        parser.error('--after-hall requires its own completed-hall --continue-start without deliveries')
    if args.check_hall_meals and (nugget_modes or not args.continue_start or args.start_rate not in (None, 20)
            or args.after_lantern or args.supply_lantern_iron or args.supply_rations or args.supply_flower_meal
            or args.check_seed_handoff or args.stop_at_campfire or args.stop_at_glass or args.after_hall):
        parser.error('--check-hall-meals requires its own supplied normal-speed continuation')
    if nugget_modes and (
            not args.continue_start
            or nugget_modes != 1
            or args.after_lantern or args.supply_lantern_iron or args.supply_rations or args.supply_flower_meal
            or args.check_seed_handoff or args.stop_at_campfire or args.stop_at_glass or args.after_hall):
        parser.error('nugget cases require a separate continuation without other supply modes')
    if nugget_deliveries and args.start_rate not in (None, 20):
        parser.error('nugget deliveries require a separate normal-speed continuation')
    if args.after_nuggets and args.start_rate not in (None, 20, 120):
        parser.error('--after-nuggets allows only 20 or 120 TPS')
    if args.after_lantern and (not args.continue_start or args.start_rate not in (None, 20, 120) or args.stop_at_campfire
                               or args.supply_lantern_iron or args.supply_rations or args.supply_flower_meal
                               or args.check_seed_handoff or args.after_hall):
        parser.error('--after-lantern requires a separate --continue-start without deliveries')
    if args.stop_at_glass:
        if (not args.continue_start or args.stop_at_campfire or args.supply_lantern_iron or args.supply_rations
                or args.check_seed_handoff or args.supply_flower_meal):
            parser.error('--stop-at-glass requires its own --continue-start without new deliveries')
        if importlib.util.find_spec('nbtlib') is None:
            parser.error('--stop-at-glass requires nbtlib 2.0.4 to verify the saved furnace')
    if args.stop_at_campfire and (not args.continue_start or args.supply_lantern_iron or args.supply_rations
                                  or args.check_seed_handoff or args.supply_flower_meal):
        parser.error('--stop-at-campfire requires an unassisted --continue-start')
    if args.stop_at_campfire and importlib.util.find_spec('nbtlib') is None:
        parser.error('--stop-at-campfire requires nbtlib 2.0.4 to verify the saved cooking slots')
    if args.supply_hoe_planks and not args.continue_growth:
        parser.error('--supply-hoe-planks requires --continue-growth')
    if args.supply_lantern_iron and (not args.continue_start or args.start_rate not in (None, 20)
                                     or args.check_seed_handoff or args.supply_flower_meal or args.supply_rations):
        parser.error('--supply-lantern-iron requires its own normal-speed --continue-start copy')
    if args.supply_rations and (not args.continue_start or args.check_seed_handoff or args.supply_flower_meal):
        parser.error('--supply-rations requires its own --continue-start copy')
    if args.check_seed_handoff and (not args.continue_start or args.supply_flower_meal):
        parser.error('--check-seed-handoff requires its own --continue-start copy')
    if args.supply_flower_meal and (not args.continue_start or args.start_rate not in (None, 20)):
        parser.error('--supply-flower-meal requires --continue-start at 20 TPS')
    if (args.start_ticks is not None or args.start_rate is not None) and not args.continue_start:
        parser.error('start settings require --continue-start')
    if args.start_ticks is not None and not 100 <= args.start_ticks <= 48000:
        parser.error('--start-ticks must be 100..48000')
    if args.start_rate not in (None, 20, 120):
        parser.error('--start-rate must be 20 or 120')
    tags = set(args.tag or ([] if jobs else ['fast']))
    jobs.update(k for k, v in CASES.items() if tags.intersection(v['tags']))
    if any(name.endswith('-walls') and name not in args.shop_copies for name in jobs):
        parser.error('shop walls require --continue-shop for each floor')
    root = BUILD / 'acceptance' / (datetime.datetime.now().strftime('%Y%m%d-%H%M%S-') + uuid.uuid4().hex[:8])
    root.mkdir(parents=True)
    print(root, flush=True)
    results = []
    report = dict(results=results, requested=args.workers, workers=0, jobs=sorted(jobs))

    def save():
        (root / 'report.json').write_text(json.dumps(report, indent=2), encoding='utf8')
        lines = [f"Workers {report['workers']} of {args.workers}, available MB {report.get('free_mb', '-')}"]
        for r in results:
            lines.append(f"{r['status']} {r['name']} {r['seconds']}s {r.get('error', '')}")
            lines.append(f"  {r.get('source', '')} {r['config']}")
            for phase in r.get('phases', []):
                lines.append(f"  {phase['log']} TPS {phase.get('tps', 'unmeasured')} {phase.get('result', '')}")
        (root / 'summary.txt').write_text('\n'.join(lines), encoding='utf8')

    # Short probes should report before a multi-day growth test on one worker.
    configs = {name: game_config(name, args) for name in jobs if 'scenario' in CASES[name]}
    games = sorted(configs, key=lambda name: (configs[name]['timeout'], name))
    for name in sorted(jobs - set(games) - {'regression'}):
        results.append(execute(root, name, CASES[name], check))
        save()
    if games or 'regression' in jobs:
        prep = execute(root, 'prepare', CASES['regression'], lambda f, d, r: prepare(f, d, jobs))
        results.append(prep)
        if 'regression' in jobs:
            results.append(dict(prep, name='regression'))
        free = memory_mb()
        if games and args.workers == 2 and free < 4200:
            # The single-use Gradle JVM may still be releasing its heap.
            time.sleep(5)
            free = memory_mb()
        report['free_mb'] = free
        count = report['workers'] = min(args.workers, len(games), 2 if free >= 3400 else 1)
        if prep['status'] != 'PASS' or 0 < free < 2250:
            for name in games:
                results.append(dict(name=name, config=configs[name], status='SKIP', seconds=0,
                                    error='build failed' if prep['status'] != 'PASS' else 'insufficient RAM'))
        elif games:
            print(f'Free {free} MB, running {count} clients', flush=True)
            with concurrent.futures.ThreadPoolExecutor(count) as pool:
                tasks = []
                for name in games:
                    cfg = configs[name]
                    cfg['heap_mb'] = 1024 if count == 2 and free < 4200 else 1280
                    tasks.append(pool.submit(execute, root, name, cfg, check))
                for task in concurrent.futures.as_completed(tasks):
                    results.append(task.result())
                    save()
    save()
    states = {r['status'] for r in results}
    return 3 if 'TIMEOUT' in states else 1 if 'FAIL' in states else 4 if 'SKIP' in states else 0


if __name__ == '__main__':
    sys.exit(main())
