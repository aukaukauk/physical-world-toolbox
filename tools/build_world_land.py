"""把 Natural Earth 的 ne_50m_land.geojson（公有领域）精简成 GPS 页地球用的陆地轮廓。

用法：python -I tools/build_world_land.py ne_50m_land.geojson app/src/main/res/raw/world_land.bin

格式（大端）：u16 轮廓条数；每条是 u16 点数，接着每点 i16 经度、i16 纬度，单位 0.02°。首尾不重复。
轮廓在 ±180° 经线上断开，和原始数据一样。
"""
import json
import math
import struct
import sys

UNIT = 0.02
TOLERANCE = 0.13   # 度；地球半径一百多 dp 时不到一个像素
MIN_EXTENT = 0.45  # 度；比这还小的岛画出来只有一两个像素


def dist(p, a, b, k):
    ax, ay, bx, by, px, py = a[0] * k, a[1], b[0] * k, b[1], p[0] * k, p[1]
    dx, dy = bx - ax, by - ay
    n = dx * dx + dy * dy
    t = 0 if n == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / n))
    return math.hypot(px - ax - t * dx, py - ay - t * dy)


def simplify(pts, keep):
    """Douglas-Peucker；keep 里的下标一定留下。"""
    out = set(keep)
    stack = list(zip(keep, keep[1:]))
    while stack:
        i, j = stack.pop()
        k = math.cos(math.radians((pts[i][1] + pts[j][1]) / 2))
        best, at = TOLERANCE, -1
        for m in range(i + 1, j):
            d = dist(pts[m], pts[i], pts[j], k)
            if d > best:
                best, at = d, m
        if at >= 0:
            out.add(at)
            stack += [(i, at), (at, j)]
    return [pts[i] for i in sorted(out)]


def main(src, dst):
    rings = []
    for f in json.load(open(src, encoding='utf-8'))['features']:
        g = f['geometry']
        for poly in g['coordinates'] if g['type'] == 'MultiPolygon' else [g['coordinates']]:
            for ring in poly:
                xs, ys = [p[0] for p in ring], [p[1] for p in ring]
                k = math.cos(math.radians(sum(ys) / len(ys)))
                if max((max(xs) - min(xs)) * k, max(ys) - min(ys)) < MIN_EXTENT:
                    continue
                far = max(range(len(ring)), key=lambda i: (ring[i][0] - ring[0][0]) ** 2 + (ring[i][1] - ring[0][1]) ** 2)
                # 断开处的点留下，两边才对得上
                keep = sorted({0, far, len(ring) - 1} | {i for i, p in enumerate(ring) if abs(p[0]) > 179.99})
                q = []
                for x, y in simplify(ring, keep):
                    p = (round(x / UNIT), round(y / UNIT))
                    if not q or q[-1] != p:
                        q.append(p)
                if q[0] == q[-1]:
                    q.pop()
                if len(q) >= 3:
                    rings.append(q)
    rings.sort(key=len, reverse=True)
    with open(dst, 'wb') as o:
        o.write(struct.pack('>H', len(rings)))
        for q in rings:
            o.write(struct.pack('>H', len(q)))
            for p in q:
                o.write(struct.pack('>hh', *p))
    print(len(rings), 'rings', sum(map(len, rings)), 'points')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
