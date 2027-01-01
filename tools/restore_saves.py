"""Restore the offline charter test saves under build/acceptance, never into a player profile."""
import hashlib
from pathlib import Path, PurePosixPath
import tarfile
import tempfile
import time

import acceptance


ARCHIVE = acceptance.ROOT / '测试存档' / 'charter-v27.tar.xz'
SHA256 = 'cb744c30a80900c1ea38e3dae34e0e539bda6a790b9081ee5e434295268330ea'
BASE_STEPS = (490, 494, 509, 511, 535)
ADDITIONS = {
    561: '6a46b043b7b76421d7af60171bb80f57513c63f6b16cd4eff858c1bea6133124',
    584: 'bdbcfb1b26f1e49882d8608c70a262fd1ef55cdc435750ef699493376bc747f8',
    612: 'ae40a69a200a71c088f5f1f73e0610b7d8f3e2ba44eb6f1ac821c293c84c06c8',
    627: '713e44e1f587e857d43b098751a642fa3f75edbe609aa91331895dd0c9e70aba',
    628: 'ec92c153e666146c723c580ffcb0d5fcb0e62b30306d7ebb6c63bb94ce6d9f43',
    631: '55540178532444f60100ba260f2044f28aa36ca93959af07805a5141b9a221ca',
    632: '66a462a868f1e304b4eec8f6a05be029611278f47a13e386da44fe853a9e1db8',
    633: '3f1f18819526c6a6e0ae753670519c6ec306e03e5d6824fda9e3943895baa823',
    634: 'e18cfcfb1a91483832c6a4da82fddaf598925449cbc502b7b4d845383c5b6051',
    663: '99cdaa28be108eb265e3164c29bc80853a699474aa792bb711429ac8070fb4ea',
    666: '51e67b318b42ccd89ef45247edb931dc39203738b1761f7ce0e146eef147f7ed',
    678: 'b53771dbc3b595a84ff295d636358c6f9305a117f12e1ee9c2601e2459bfbddf',
    694: '4cd53d89630e08e823547f70d89a4ce42b3e60406d735ab3d11026dce819016e',
    704: 'fc4f96f4a033636847ccee81bbcca83cd057b71094274923cc38af9cd1508868',
    710: '1b4d16ea340a72ae934b749de785e6b24b89bad63733e501e0ecd9c1afece284',
    719: '615fa02121ba75b81b743fb142bd747d6f0495f12a559c8fc46ca2e271335b33',
    724: 'f4dcbec810d7304ba906d036656d7f77155e5111d3d3087b18e8f8c9c196cf2b',
    726: 'efdcf2eaaf5bf3bba0944f7bed6ec6e72a13a068928c8be2b2cac27a65292904',
    727: 'c5bae6f745e8f40496588deb16114d7acf9a2ef2b60a5c82bafa0db9c4b5f5ef',
    728: 'b0f759336c5400ae8b49d88e2a5445866d6cdc55a8b06297cbbb6f8f36f7dfc4',
    729: 'ade170b43058973f101e02087ceebabe5ea88dfe200b4dcbf2bbc223db375e9a',
    740: 'ba14ebcb9b2910e506aa59a71da0b320717357e33cfcc33512acf08a21cc74df',
    756: 'ba18f8861d5ae30d2bc59d82964868792d24ea6b2005f9c937d85f2e974d3cd6',
    772: '203e32770989a047004353c559f7e0cbd0d8e9350595ee78688b8ad0dd5b8b0a',
    794: '60abb02169dac7d4693d9a924985cf32253ae4466dbaa5dd392aed0102c4e4ee',
    803: 'cf44eb832d3e4849100eb87baf77ad727892eac13e6d4fc73e7d6ec8b1ff6d52',
    813: 'ffdd15a632e440ee88dcd183b7095caf70c82c4b477f570f2cbb1f96116afef3',
    856: '09153907ccae7a76ca15bdfeefa490fec1b3f343e06949fb6558f9341fd072f2',
    924: '6097aed01cafa661b5abd93b490e08a092a71024c750a16ddd8487d961255b81',
    980: 'a69253efedf9374fc14eeaa18fa1b3a6fb0cbbd1f13cbdc2db4b43528657020d',
    1084: '72f71c88debb4a40df14e5fd49eb102c084437b23d3eafd910861b4b5202410a',
    1119: '811954cfd5f0503ce91da684a30d9da4b76cfdbf64290695f8a123605d8a177a',
}
STEPS = (*BASE_STEPS, *ADDITIONS)


def check_reports(folder):
    identities = set()
    history = {}
    for steps in STEPS:
        report = folder / str(steps) / 'survival-start' / 'report.json'
        world, save, files, result, saved, proof = acceptance.inspect_start(report, after_lantern=None)
        if bool(proof['config'].get('after_lantern') or proof['config'].get('lantern')) != (steps != 490):
            raise ValueError(f'wrong supply history at {steps}')
        identities.add(world)
        phase = proof['phases'][-1]
        ledger = dict(steps=steps, residents=3, treasury=0, wages=0, grant=-1)
        rate = proof['config'].get('rate', 20)
        # Delivery/reload archives stay near 20 TPS. No-new-supply continues may record 120.
        if rate == 20:
            speed_ok = 19 <= phase['tps']['actual'] <= 21
        elif rate == 120:
            speed_ok = (phase['tps'].get('target') == 120
                        and phase['tps'].get('restored') == 20)
        else:
            speed_ok = False
        if saved != steps or phase['closed'] != ledger or not speed_ok:
            raise ValueError(f'wrong charter state at {steps}')
        history[steps] = (report, save, tuple(f.read_bytes() for f in files), result, proof)
    # The original 490 checkpoint predates this bundle. All other snapshots
    # must have a packaged parent, including both sibling branches from 494.
    for step, (report, _, receipts, _, proof) in history.items():
        if step == 490:
            continue
        parent = proof['previous_steps']
        if parent not in history or parent >= step:
            raise ValueError(f'missing earlier snapshot for {step}')
        prior, source, original, previous, _ = history[parent]
        # The first raw iron and each later nugget delivery add exactly one receipt.
        # Every other import must carry all existing receipts byte for byte.
        inherited = receipts
        if proof['config'].get('lantern'):
            inherited = receipts[1:]
        elif proof['config'].get('nuggets'):
            inherited = receipts[:1] + receipts[2:]
        if (proof['config']['start_copy'] != f'../../{parent}/survival-start/report.json'
                or proof['source'] != f'../../{parent}/survival-start/game/saves/{source.name}'
                or (report.parent / proof['config']['start_copy']).resolve() != prior.resolve()
                or proof['previous_result'] != previous or inherited != original
                or (parent == 490) != bool(proof['config'].get('lantern'))):
            raise ValueError(f'broken charter history at {step}')
    if len(identities) != 1:
        raise ValueError('unrelated charter saves')


def unpack(path, expected, steps, staged):
    with path.open('rb') as source:
        if hashlib.sha256(source.read()).hexdigest() != expected:
            raise ValueError('test archive differs from the committed version')
        source.seek(0)
        with tarfile.open(fileobj=source, mode='r:xz') as archive:
            for member in archive:
                name = PurePosixPath(member.name)
                if (not member.isfile() or name.is_absolute() or '..' in name.parts
                        or '\\' in member.name or ':' in member.name or not name.parts
                        or name.parts[0] not in {str(n) for n in steps}):
                    raise ValueError(f'unexpected test archive entry: {member.name}')
                target = staged.joinpath(*name.parts)
                target.parent.mkdir(parents=True, exist_ok=True)
                with archive.extractfile(member) as data, target.open('xb') as output:
                    output.write(data.read())


def contents(root):
    return {p.relative_to(root): hashlib.sha256(p.read_bytes()).digest()
            for p in root.rglob('*') if p.is_file()}


def _rename(source, target):
    # Windows scanners can hold freshly extracted files for a moment; retry the move.
    for attempt in range(20):
        try:
            source.rename(target)
            return
        except PermissionError:
            if attempt == 19:
                raise
            time.sleep(0.1)


def restore():
    base = acceptance.BUILD / 'acceptance'
    target = base / 'charter-v27'
    if base.is_symlink() or acceptance.BUILD.is_symlink() or target.is_symlink():
        raise ValueError('refusing a linked destination')
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as scratch:
        staged = Path(scratch) / target.name
        unpack(ARCHIVE, SHA256, BASE_STEPS, staged)
        for step, digest in ADDITIONS.items():
            unpack(ARCHIVE.with_name(f'charter-v27-{step}.tar.xz'), digest, (step,), staged)
        check_reports(staged)
        if target.exists():
            if not target.is_dir() or any(p.is_symlink() for p in target.rglob('*')):
                raise ValueError('unsafe existing test folder')
            # Verify every existing snapshot before publishing even one new step.
            # A partially edited, emptied or renamed directory must not be replaced.
            missing = {str(step) for step in ADDITIONS if not (target / str(step)).exists()}
            expected = {p: sha for p, sha in contents(staged).items() if p.parts[0] not in missing}
            if contents(target) != expected:
                raise ValueError(f'local changes preserved; move {target} aside to restore a fresh copy')
            for name in sorted(missing):
                _rename(staged / name, target / name)
        else:
            _rename(staged, target)
    return target


if __name__ == '__main__':
    restored = restore()
    for step in STEPS:
        print(step, restored / str(step) / 'survival-start' / 'report.json')
