"""Read-only kelp accounting for local, already verified survival-start copies."""
import collections
import functools
import io
import re
import uuid
import zlib


KELP = 'minecraft:kelp'
STEMS = {KELP, 'minecraft:kelp_plant'}
CUT = re.compile(r'worker=([\w-]+) pos=BlockPos\{x=(-?\d+), y=(-?\d+), z=(-?\d+)\} held=(\d+) water=true root=true')
FEED = re.compile(r'worker=([\w-]+) stage=[0-6] held=(\d+) remaining=(\d+)')
FIRE = re.compile(r'worker=([\w-]+) pos=BlockPos\{x=-?\d+, y=-?\d+, z=-?\d+\} held=(\d+) remaining=(\d+) duration=[1-9]\d*')


def reconcile(lines, before, after):
    """Track actual and tagged items separately, including cargo from the previous run."""
    stock = before.copy()
    cuts = {}
    total = collections.Counter()
    for line in lines:
        cut = 'Compost gathered kelp '
        fed = 'Compost fed kelp '
        fire = 'Founding campfire '
        if cut in line:
            match = CUT.fullmatch(line.split(cut, 1)[1])
            if not match or match[1] not in stock:
                raise ValueError('invalid kelp harvest, worker, water or root')
            worker = match[1]
            x, y, z, held = map(int, match.groups()[1:])
            if not 1 <= held <= 12 or stock[worker] != (held - 1, held - 1):
                raise ValueError('unexpected kelp harvest count')
            stock[worker] = (held, held)
            cuts[x, z] = min(y, cuts.get((x, z), y))
            total['gathered'] += 1
        elif fed in line or fire in line:
            cooking = fire in line
            match = (FIRE if cooking else FEED).fullmatch(line.split(fire if cooking else fed, 1)[1])
            if not match or match[1] not in stock:
                raise ValueError('invalid kelp feed, worker or stage')
            worker = match[1]
            held, remaining = map(int, match.groups()[1:])
            if stock[worker] != (held + 1, remaining + 1) or cooking and held != remaining:
                raise ValueError('unexpected kelp debit')
            stock[worker] = (held, remaining)
            total['campfire' if cooking else 'fed'] += 1
    if not total or stock != after:
        raise ValueError('no kelp activity or saved inventory mismatch')
    counts = dict(initial=sum(n for _, n in before.values()), gathered=total['gathered'],
                  fed=total['fed'], remaining=sum(n for _, n in after.values()), columns=len(cuts))
    if total['campfire']:
        counts['campfire'] = total['campfire']
    return cuts, counts


def chunk(stream, index):
    """Only the default zlib Anvil format used by the isolated 1.21.1 client."""
    stream.seek(index * 4)
    offset = int.from_bytes(stream.read(3), 'big') * 4096
    if not offset:
        return b''
    stream.seek(offset)
    size = int.from_bytes(stream.read(4), 'big')
    if not 1 < size <= 255 * 4096 or stream.read(1) != b'\x02':
        raise ValueError('invalid or unsupported Anvil chunk')
    decoder = zlib.decompressobj()
    try:
        data = decoder.decompress(stream.read(size - 1), 16 << 20)
    except zlib.error as exc:
        raise ValueError('damaged Anvil chunk') from exc
    if not decoder.eof:
        raise ValueError('truncated or oversized Anvil chunk')
    return data


def inventory(world, hall, parse):
    crew = {}
    for layer, key in [('entities', 'Entities'), ('region', 'block_entities')]:
        for path in (world / layer).glob('*.mca'):
            with path.open('rb') as stream:
                for i in range(1024):
                    raw = chunk(stream, i)
                    if b'civitas:citizen' not in raw and b'minecraft:kelp' not in raw:
                        continue
                    for entry in parse(raw).get(key, []):
                        kind = entry['id']
                        if kind == 'civitas:citizen':
                            packed = b''.join(int(v).to_bytes(4, 'big', signed=True) for v in entry['UUID'])
                            worker = str(uuid.UUID(bytes=packed))
                            actual = sum(int(v.get('count', 1)) for v in entry.get('inventory', []) if v.get('id') == KELP)
                            marked = int(entry.get('NeoForgeData', {}).get('civitas_compost_kelp_' + hall, 0))
                            if worker in crew or not 0 <= marked <= min(12, actual):
                                raise ValueError('duplicate citizen or invalid kelp marker')
                            crew[worker] = (actual, marked)
                        elif kind == 'minecraft:item' and entry['Item'].get('id') == KELP:
                            raise ValueError('loose kelp needs manual accounting')
                        elif any(v.get('id') == KELP for v in entry.get('Items', [])):
                            raise ValueError('stored kelp needs manual accounting')
    if len(crew) != 3:
        raise ValueError('expected three saved citizen inventories')
    return crew


def check_roots(source, dest, cuts, parse):
    @functools.lru_cache(maxsize=16)
    def sections(world, cx, cz):
        path = world / 'region' / f'r.{cx // 32}.{cz // 32}.mca'
        with path.open('rb') as stream:
            data = chunk(stream, cx % 32 + 32 * (cz % 32))
        return {int(s['Y']): s['block_states'] for s in parse(data)['sections'] if 'block_states' in s}

    def plant(world, x, y, z):
        states = sections(world, x // 16, z // 16)[y // 16]
        palette = states['palette']
        if len(palette) == 1:
            return palette[0]['Name'] in STEMS
        bits = max(4, (len(palette) - 1).bit_length())
        word, slot = divmod(x % 16 + 16 * (z % 16) + 256 * (y % 16), 64 // bits)
        index = (int(states['data'][word]) >> (slot * bits)) & ((1 << bits) - 1)
        return palette[index]['Name'] in STEMS

    for (x, z), height in cuts.items():
        # A naturally regrown tip can be higher than the original one.
        y = height - 1
        while y > -64 and not plant(source, x, y, z):
            y -= 1
        while y > -64 and plant(source, x, y - 1, z):
            y -= 1
        if not plant(source, x, y, z) or not plant(dest, x, y, z):
            raise ValueError(f'missing original kelp base at {x} {y} {z}')


def audit(source, dest, hall, crew, log):
    try:
        import nbtlib
    except ImportError as exc:
        raise ValueError('offline --audit-kelp requires nbtlib 2.0.4') from exc

    def parse(data):
        return nbtlib.File.parse(io.BytesIO(data))

    before, after = (inventory(world, hall, parse) for world in (source, dest))
    if before.keys() != crew or after.keys() != crew:
        raise ValueError('unrelated citizen inventories')
    cuts, result = reconcile(log.read_text(encoding='utf8', errors='replace').splitlines(), before, after)
    check_roots(source, dest, cuts, parse)
    return result
