"""Read-only checks for a charter window batch across a real shutdown."""
import re
import uuid

from kelp_audit import POS, chunk, log_text, parse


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


def slots(entry, site, *, allow_first_cook=False):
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
    # An ordinary shutdown can precede the first output. An unlit load is not evidence.
    started = 1 <= glass < 6 or (allow_first_cook and glass == 0 and cook > 0 and burn > 0)
    if (not started or sand + glass != 6 or total != 200 or not 0 <= cook < total
            or not 0 <= fuel < 4 or not 0 <= burn <= 300):
        raise ValueError('invalid partial glass batch')
    # Vanilla burns one oak plank for 300 ticks and smelts one block in 200.
    # A newly lit furnace can cook on the tick it starts burning.
    if abs((glass * total + cook) + fuel * 300 + burn - 1200) > 1:
        raise ValueError('glass fuel and progress disagree')
    return dict(sand=sand, fuel=fuel, glass=glass, cook=cook, burn=burn)


def saved_furnace(world, pos):
    x, y, z = pos
    with (world / 'region' / f'r.{x // 512}.{z // 512}.mca').open('rb') as stream:
        data = chunk(stream, x // 16 % 32 + 32 * (z // 16 % 32))
    if not data:
        raise ValueError('missing glass furnace chunk')
    entries = [e for e in parse(data)['block_entities'] if (e['x'], e['y'], e['z']) == (x, y, z)]
    if len(entries) != 1 or entries[0].get('id') != 'minecraft:furnace':
        raise ValueError('missing saved glass furnace')
    return entries[0]


def checkpoint(world, log, site, initial, closed):
    text = log_text(log)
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
    batch = slots(saved_furnace(world, [x, y, z]), site)
    if batch['glass'] < glass:
        raise ValueError('glass output rolled back during save')
    return dict(pos=[x, y, z], site=site, **batch)


def check_collection(lines, opening):
    return first_collection(list(batch_events(lines)), opening)


def first_collection(events, opening):
    if not events or events[0] != ('collected', opening['pos']):
        raise ValueError('expected original six glass before any new load')
    return dict(pos=opening['pos'], carried=opening['glass'], smelted=opening['sand'], collected=6)


def audit(source, dest, hall, _crew, log):
    """Check the original furnace and first pickup across ordinary closed charter reports."""
    prior = log_text(source.parents[2] / 'restart.log').splitlines()
    events = list(batch_events(prior))
    if not events or events[-1][0] != 'loaded':
        raise ValueError('no outstanding glass load in previous report')
    pos = events[-1][1]
    opening = slots(saved_furnace(source, pos), hall, allow_first_cook=True)
    resumed = list(batch_events(log_text(log).splitlines()))
    collection = first_collection(resumed, dict(opening, pos=pos))
    closing = saved_furnace(dest, pos)
    # Reconcile the same furnace only. A new load must not hide an uncollected old batch.
    if any(where != pos for _, where in resumed):
        raise ValueError('cannot verify multiple glass furnaces in one run')
    if resumed[-1][0] == 'loaded':
        remaining = slots(closing, hall, allow_first_cook=True)
    else:
        if 'civitas_glass_site' in closing.get('NeoForgeData', {}) or any(
                i.get('id') in ('minecraft:sand', 'minecraft:glass') for i in closing.get('Items', [])):
            raise ValueError('glass batch remains after collection')
        remaining = None
    return dict(collection, opening=opening, closing=remaining)
