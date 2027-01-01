"""Each controlled client can deliver one shortage. Keep earlier deliveries as immutable receipts."""
import re
import uuid

from kelp_audit import POS, block_name, log_text


OFFER = re.compile(r'NUGGETS offered step=(\d+) held=(\d+) count=(\d+) torches=(\d+) box=' + POS + ' target=' + POS + '$')
CRAFT = re.compile(r'Fittings 1 minecraft:lantern paid=\{([^{}]*)\} maker=([a-f0-9-]+)$')
TORCH = re.compile(r'Fittings 4 minecraft:torch paid=\{([^{}]*)\} maker=([a-f0-9-]+)$')
CHARCOAL = re.compile(r'Charcoal loaded ' + POS + r' log=minecraft:(oak|birch)_log fuel=minecraft:(stick x2|oak_log x1)$')
COLLECTED = re.compile(r'Charcoal collected ' + POS + '$')
STICKS = re.compile(r'Fittings 4 minecraft:stick paid=\{minecraft:(?:oak|spruce|birch)_planks=2\} maker=([a-f0-9-]+)$')
PLACED = re.compile(r'NUGGETS installed step=(\d+) target=' + POS + r' remaining=0 torches=(\d+) replies=1$')


def replay(text, crew, step, held, count, torches):
    """Join one real chest transfer, one vanilla recipe, the confirmation and the physical check."""
    def once(label, pattern):
        hits = [(n, pattern.search(row)) for n, row in enumerate(lines) if label in row]
        if len(hits) != 1 or not hits[0][1]:
            raise ValueError('missing or repeated ' + label)
        return hits[0]

    lines = text.splitlines()
    start, offer = once('NUGGETS offered ', OFFER)
    paid, recipe = once(' minecraft:lantern paid=', CRAFT)
    ack, confirmation = once('SURVIVAL lantern confirmed ', re.compile(r'SURVIVAL lantern confirmed (.+)$'))
    end, installed = once('NUGGETS installed ', PLACED)
    opening = tuple(map(int, offer.groups()))
    closing = tuple(map(int, installed.groups()))
    position = ', '.join(map(str, opening[7:]))
    made_torches = ' minecraft:torch paid=' in text
    if made_torches:
        n, torch = once(' minecraft:torch paid=', TORCH)
        if (not start < n < paid or sorted(torch[1].split(', ')) != ['minecraft:charcoal=1', 'minecraft:stick=1']
                or torch[2] != recipe[2]):
            raise ValueError('unexpected torch manufacturing')
        if 'Charcoal loaded ' in text or 'Charcoal collected ' in text:
            loaded, fuel = once('Charcoal loaded ', CHARCOAL)
            taken, output = once('Charcoal collected ', COLLECTED)
            if (not start < loaded < taken < n or fuel.groups()[:3] != output.groups()
                    or fuel[4] == 'birch' and fuel[5] != 'stick x2'):
                raise ValueError('wrong charcoal batch, furnace or fuel')
        for i, line in enumerate(lines):
            if ' minecraft:stick paid=' in line:
                sticks = STICKS.search(line)
                if not sticks or sticks[1] not in crew or not start < i < n:
                    raise ValueError('wrong stick recipe or worker')
    if (not start < paid < ack < end or opening[:4] != (step, held, count, torches)
            or closing[:4] != (step + 1, *opening[7:]) or closing[4] != torches - 1 + 4 * made_torches
            or f'已装好灯笼（{position}），施工进度 {step + 1}/1153' not in confirmation[1]
            or recipe[2] not in crew
            or sorted(recipe[1].split(', ')) != ['minecraft:iron_nugget=8', 'minecraft:torch=1']
            or any(tag in text for tag in ('Iron loaded ', 'Iron collected ', ' minecraft:iron_nugget paid='))):
        raise ValueError('wrong nugget transfer, recipe or installation')


def read_receipts(markers):
    lines = [path.read_text(encoding='utf8').strip() for path in markers]
    return '\n'.join(lines), sum(int(line.split()[6]) for line in lines)


def history(game, proof, world, identity):
    """Return newest first, so dropping only a new receipt recovers the exact parent sequence."""
    cfg = proof['config']
    markers = list(game.glob('nugget-delivery-*.txt'))
    original, retained = bool(cfg.get('nuggets')), bool(cfg.get('after_nuggets'))
    next_lamp = bool(cfg.get('next_lantern'))
    if next_lamp != (original and retained):
        raise ValueError('next lantern needs prior receipts and a fresh delivery')
    if not original and not retained:
        if (markers or 'nugget_receipt' in proof or 'external_iron_nuggets' in proof
                or cfg.get('after_lantern') and 'NUGGETS ' in log_text(game.parent / 'restart.log')):
            raise ValueError('unexpected nugget history')
        return []
    if (not cfg.get('after_lantern') or cfg.get('lantern') or not markers
            or len(proof['phases']) != 1 or original and cfg.get('stop_at_glass')):
        raise ValueError('expected separate one-time nugget delivery')
    phase = proof['phases'][0]
    entries = {}
    for marker in markers:
        if marker.is_symlink() or not marker.is_file():
            raise ValueError('linked nugget receipt')
        line = marker.read_text(encoding='utf8').strip()
        parts = line.split()
        if (len(parts) != 8 or ' '.join(parts) != line or parts[:3] != [world, *identity.split()]
                or marker.name != f'nugget-delivery-{uuid.UUID(parts[3])}.txt'):
            raise ValueError('foreign nugget receipt')
        step, held, count, torches = map(int, parts[4:])
        if (step in entries or not 0 <= held < 8 or held + count != 8 or torches < 0
                or not int(proof['lantern_receipt'].split()[4]) < step < phase['closed']['steps']):
            raise ValueError('invalid or duplicate nugget shortfall')
        entries[step] = (marker, parts[3], held, count, torches)

    steps = sorted(entries, reverse=True)
    if entries[steps[-1]][2] <= 0:
        raise ValueError('first nugget delivery must use leftover iron')
    old = steps[int(original):]
    if bool(old) != retained or any(n >= proof['previous_steps'] or entries[n][1] == phase['id'] for n in old):
        raise ValueError('unexpected or repeated prior delivery')
    if retained:
        line, count = read_receipts([entries[n][0] for n in old])
        if (proof.get('nugget_receipt'), proof.get('external_iron_nuggets')) != (line, count):
            raise ValueError('changed previous nugget receipts')
    elif 'nugget_receipt' in proof or 'external_iron_nuggets' in proof:
        raise ValueError('unexpected previous nugget receipts')
    text = log_text(game.parent / 'restart.log')
    if original:
        step = steps[0]
        _, token, held, count, torches = entries[step]
        if (phase['id'] != token or proof['previous_steps'] > step
                or int(phase['result'].split()[-1].split('/')[0]) <= step):
            raise ValueError('changed nugget origin')
        ids = (game / f'founding-{world}.txt').read_text(encoding='utf8').splitlines()[0].split()
        crew = {x.split('=')[0] for x in ids[2:]}
        if len(crew) != 3 or ids[:2] != identity.split():
            raise ValueError('unrelated founding crew')
        replay(text, crew, step, held, count, torches)
    elif 'NUGGETS ' in text:
        raise ValueError('repeated nugget delivery')
    return [entries[n][0] for n in steps]


def _region(world, pos):
    from kelp_audit import chunk, parse
    x, _, z = pos
    with (world / 'region' / f'r.{x // 512}.{z // 512}.mca').open('rb') as stream:
        data = chunk(stream, x // 16 % 32 + 32 * (z // 16 % 32))
    if not data:
        raise ValueError('missing lantern region')
    return parse(data)


def _block(world, pos):
    x, y, z = pos
    section, = [s for s in _region(world, pos)['sections'] if s['Y'] == y // 16]
    return block_name(section['block_states'], x, y, z)


def _items(world, box, crew):
    from collections import Counter
    from kelp_audit import chunk, parse

    chest, = [e for e in _region(world, box)['block_entities']
              if e['id'] == 'minecraft:chest' and tuple(map(int, (e['x'], e['y'], e['z']))) == box]
    stacks = list(chest.get('Items', []))
    seen = set()
    for path in (world / 'entities').glob('*.mca'):
        with path.open('rb') as stream:
            for i in range(1024):
                raw = chunk(stream, i)
                if b'civitas:citizen' not in raw:
                    continue
                for entry in parse(raw)['Entities']:
                    if entry['id'] != 'civitas:citizen':
                        continue
                    key = str(uuid.UUID(bytes=b''.join(int(n).to_bytes(4, 'big', signed=True) for n in entry['UUID'])))
                    if key not in crew or key in seen:
                        raise ValueError('unexpected or duplicate lantern worker')
                    seen.add(key)
                    stacks.extend(entry.get('inventory', []))
    if seen != crew:
        raise ValueError('missing lantern worker')
    counts = Counter()
    for stack in stacks:
        counts[str(stack['id'])] += int(stack.get('count', 1))
    return counts


def audit(source, dest, hall, crew, log):
    """Reconcile physical stock and the target block on both sides of an isolated top-up."""
    lines = log_text(log).splitlines()
    offers = [match for line in lines if (match := OFFER.search(line))]
    closed = [match for line in lines if (match := PLACED.search(line))]
    if len(offers) != 1 or len(closed) != 1:
        raise ValueError('expected one original nugget handoff')
    step, held, count, torches, x, y, z, tx, ty, tz = map(int, offers[0].groups())
    box, pos = (x, y, z), (tx, ty, tz)
    if _block(source, pos) == 'minecraft:lantern' or _block(dest, pos) != 'minecraft:lantern':
        raise ValueError('lantern was already present or is not installed')
    before, after = (_items(world, box, crew) for world in (source, dest))
    remaining = int(closed[0][5])
    if remaining == torches + 3:
        # A single batch of four torches consumes one stick and one charcoal.
        # Include the original box and every worker on both sides of the transfer.
        burns = [match for line in lines if (match := CHARCOAL.search(line))]
        sticks = sum(bool(STICKS.search(line)) for line in lines)
        fuel = sum(2 for batch in burns if batch[5] == 'stick x2')
        if (after['minecraft:charcoal'] != before['minecraft:charcoal'] + len(burns) - 1
                or after['minecraft:stick'] != before['minecraft:stick'] + 4 * sticks - fuel - 1):
            raise ValueError('saved charcoal or sticks differ from torch receipts')
    if (before['minecraft:iron_nugget'] != held or before['minecraft:torch'] != torches
            or after['minecraft:iron_nugget'] != 0 or after['minecraft:torch'] != remaining
            or any(stock[item] for stock in (before, after)
                   for item in ('minecraft:raw_iron', 'minecraft:iron_ingot', 'minecraft:lantern'))):
        raise ValueError('saved stock differs from lantern receipts')
    return dict(step=step, target=pos, box=box, held=held, supplied=count, used=8,
                torches_before=torches, torches_after=remaining)
