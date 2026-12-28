"""读模板 nbt。"""
import gzip, struct


def read(path):
    data, at = gzip.open(path).read(), 0

    def take(fmt):
        nonlocal at
        value = struct.unpack_from('>' + fmt, data, at)[0]
        at += struct.calcsize('>' + fmt)
        return value

    def text():
        nonlocal at
        size = take('H')
        at += size
        return data[at - size:at].decode()

    def value(kind):
        nonlocal at
        if kind in (1, 2, 3, 4, 5, 6):
            return take(' bhiqfd'[kind])
        if kind == 8:
            return text()
        if kind == 9:
            inner = take('b')
            return [value(inner) for _ in range(take('i'))]
        if kind == 10:
            found = {}
            while (inner := take('b')):
                name = text()
                found[name] = value(inner)
            return found
        return [take({7: 'b', 11: 'i', 12: 'q'}[kind]) for _ in range(take('i'))]

    take('b')
    text()
    return value(10)


def blocks_of(template):
    """格子 → 方块名。"""
    return {tuple(one['pos']): template['palette'][one['state']]['Name'] for one in template['blocks']}
