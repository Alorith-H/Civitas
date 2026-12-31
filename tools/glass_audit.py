"""Read-only checks for a charter window batch across a real shutdown."""
import re
import uuid

from kelp_audit import POS, chunk, parse


STOP = re.compile(r'SURVIVAL glass kiln=' + POS + r' sand=(\d+) glass=(\d+) steps=(\d+) site=([\da-f-]+)$')
LOAD = re.compile(r'Glass loaded ' + POS + r' input=6 (?:minecraft:)?sand fuel=4$')
TAKE = re.compile(r'Glass collected ' + POS + r' minecraft:glass count=6$')


def batch_events(lines):
    previous = None
    for line in lines:
        for label, pattern in (('loaded', LOAD), ('collected', TAKE)):
            if 'Glass ' + label + ' ' in line:
                m = pattern.search(line)
                if not m:
                    raise ValueError('unexpected glass batch size or fuel')
                pos = list(map(int, m.groups()))
                if previous and (previous[0] == label or label == 'collected' and previous[1] != pos):
                    raise ValueError('duplicate load or mismatched glass collection')
                previous = label, pos
                yield previous


def slots(entry, site):
    marker = entry.get('NeoForgeData', {}).get('civitas_glass_site', [])
    expected = uuid.UUID(site).bytes
    if (entry.get('id') != 'minecraft:furnace' or len(marker) != 4
            or b''.join(int(n).to_bytes(4, 'big', signed=True) for n in marker) != expected):
        raise ValueError('foreign or unmarked glass furnace')
    items = [0, 0, 0]
    ids = ['minecraft:sand', 'minecraft:oak_planks', 'minecraft:glass']
    for item in entry.get('Items', []):
        i = int(item.get('Slot', -1))
        n = int(item.get('count', 1))
        if i not in range(3) or items[i] or item.get('id') != ids[i] or n <= 0:
            raise ValueError('unexpected glass furnace slot')
        items[i] = n
    sand, fuel, glass = items
    cook, total, burn = (int(entry.get(k, -1)) for k in ('CookTime', 'CookTimeTotal', 'BurnTime'))
    if (not 1 <= glass < 6 or sand + glass != 6 or total != 200 or not 0 <= cook < total
            or not 0 <= fuel < 4 or not 0 <= burn <= 300):
        raise ValueError('invalid partial glass batch')
    # Vanilla burns one oak plank for 300 ticks and smelts one block in 200.
    # A newly lit furnace can cook on the tick it starts burning.
    if abs((glass * total + cook) + fuel * 300 + burn - 1200) > 1:
        raise ValueError('glass fuel and progress disagree')
    return dict(sand=sand, fuel=fuel, glass=glass, cook=cook, burn=burn)


def checkpoint(world, log, site, initial, closed):
    text = log.read_text(encoding='utf8', errors='replace')
    stops = [m for line in text.splitlines() if (m := STOP.search(line))]
    if len(stops) != 1 or stops[0][7] != site:
        raise ValueError('missing or foreign glass checkpoint')
    x, y, z, sand, glass, step = map(int, stops[0].groups()[:6])
    before, _, after = text.partition(stops[0][0])
    events = list(batch_events(before.splitlines()))
    if list(batch_events(after.splitlines())):
        raise ValueError('glass batch changed after checkpoint')
    if (not initial < step == closed or sand + glass != 6 or glass not in (1, 2)
            or not events or events[-1] != ('loaded', [x, y, z])):
        raise ValueError('no matching in-flight glass load after progress')
    with (world / 'region' / f'r.{x // 512}.{z // 512}.mca').open('rb') as stream:
        data = chunk(stream, x // 16 % 32 + 32 * (z // 16 % 32))
    entries = [e for e in parse(data)['block_entities'] if (e['x'], e['y'], e['z']) == (x, y, z)]
    if len(entries) != 1:
        raise ValueError('missing saved glass furnace')
    batch = slots(entries[0], site)
    if batch['glass'] < glass:
        raise ValueError('glass output rolled back during save')
    return dict(pos=[x, y, z], site=site, **batch)


def check_collection(lines, opening):
    events = list(batch_events(lines))
    if not events or events[0] != ('collected', opening['pos']):
        raise ValueError('expected original six glass before any new load')
    return dict(pos=opening['pos'], carried=opening['glass'], smelted=opening['sand'], collected=6)
