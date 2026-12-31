"""Restore the offline charter test saves under build/acceptance, never into a player profile."""
import hashlib
from pathlib import Path, PurePosixPath
import tarfile
import tempfile

import acceptance


ARCHIVE = acceptance.ROOT / '测试存档' / 'charter-v27.tar.xz'
SHA256 = 'cb744c30a80900c1ea38e3dae34e0e539bda6a790b9081ee5e434295268330ea'
STEPS = (490, 494, 509, 511, 535)


def check_reports(folder):
    identities = set()
    for steps in STEPS:
        report = folder / str(steps) / 'survival-start' / 'report.json'
        world, _, _, _, saved, proof = acceptance.inspect_start(report, after_lantern=steps != 490)
        identities.add(world)
        phase = proof['phases'][-1]
        ledger = dict(steps=steps, residents=3, treasury=0, wages=0, grant=-1)
        if saved != steps or phase['closed'] != ledger or not 19 <= phase['tps']['actual'] <= 21:
            raise ValueError(f'wrong charter state at {steps}')
    if len(identities) != 1:
        raise ValueError('unrelated charter saves')


def restore():
    base = acceptance.BUILD / 'acceptance'
    target = base / 'charter-v27'
    if base.is_symlink() or acceptance.BUILD.is_symlink() or target.is_symlink():
        raise ValueError('refusing a linked destination')
    base.mkdir(parents=True, exist_ok=True)
    with ARCHIVE.open('rb') as source:
        if hashlib.sha256(source.read()).hexdigest() != SHA256:
            raise ValueError('test archive differs from the committed version')
        source.seek(0)
        with tempfile.TemporaryDirectory(dir=base) as scratch, tarfile.open(fileobj=source, mode='r:xz') as archive:
            staged = Path(scratch) / target.name
            for member in archive:
                name = PurePosixPath(member.name)
                if (not member.isfile() or name.is_absolute() or '..' in name.parts
                        or '\\' in member.name or ':' in member.name or not name.parts
                        or name.parts[0] not in {str(n) for n in STEPS}):
                    raise ValueError(f'unexpected test archive entry: {member.name}')
                path = staged.joinpath(*name.parts)
                path.parent.mkdir(parents=True, exist_ok=True)
                with archive.extractfile(member) as data, path.open('xb') as output:
                    output.write(data.read())
            check_reports(staged)
            if target.exists():
                if not target.is_dir() or any(p.is_symlink() for p in target.rglob('*')):
                    raise ValueError('unsafe existing test folder')
                def contents(root):
                    return {p.relative_to(root): hashlib.sha256(p.read_bytes()).digest()
                            for p in root.rglob('*') if p.is_file()}
                if contents(target) != contents(staged):
                    raise ValueError(f'local changes preserved; move {target} aside to restore a fresh copy')
            else:
                staged.rename(target)
    return target


if __name__ == '__main__':
    restored = restore()
    for step in STEPS:
        print(step, restored / str(step) / 'survival-start' / 'report.json')
