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
# 地球画出来只有两百多 dp，海岸线太细反而显得碎：拉直、磨圆，只留认得出来的陆地
TOLERANCE = 1.7  # 度；大陆海岸线的弯曲比这小就拉直
ISLAND = 0.2     # 岛按自己的大小拉直：边长的这么多倍，免得小岛被拉没了
MIN_AREA = 2.5   # 平方度，约三万平方公里；比这小的岛和湖不画。台湾岛、海南岛都在这条线以上，不要再调高
MIN_AREA_POLAR = 12  # 南北纬 66° 以上的岛又多又碎，只留大的
SKIP = (-49.6, -1.0)  # 亚马孙河口的马拉若岛：海岸线拉直后和大陆叠在一起，只剩一个碎点
ROUNDS = 2       # 磨圆转角几遍


def dist(p, a, b, k):
    ax, ay, bx, by, px, py = a[0] * k, a[1], b[0] * k, b[1], p[0] * k, p[1]
    dx, dy = bx - ax, by - ay
    n = dx * dx + dy * dy
    t = 0 if n == 0 else max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / n))
    return math.hypot(px - ax - t * dx, py - ay - t * dy)


def simplify(pts, keep, tolerance):
    """Douglas-Peucker；keep 里的下标一定留下。"""
    out = set(keep)
    stack = list(zip(keep, keep[1:]))
    while stack:
        i, j = stack.pop()
        k = math.cos(math.radians((pts[i][1] + pts[j][1]) / 2))
        best, at = tolerance, -1
        for m in range(i + 1, j):
            d = dist(pts[m], pts[i], pts[j], k)
            if d > best:
                best, at = d, m
        if at >= 0:
            out.add(at)
            stack += [(i, at), (at, j)]
    return [pts[i] for i in sorted(out)]


def area(ring):
    """平方度，经度按纬度折算过。"""
    k = math.cos(math.radians(sum(p[1] for p in ring) / len(ring)))
    return abs(sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(ring, ring[1:] + ring[:1]))) / 2 * k


def rounded(ring):
    """磨圆转角（Chaikin）：每个角换成两边四分之一处的两点。±180° 上的点不动，两边才对得上。"""
    for _ in range(ROUNDS):
        out = []
        for i, b in enumerate(ring):
            a, c = ring[i - 1], ring[(i + 1) % len(ring)]
            if abs(b[0]) > 179.99:
                out.append(b)
            else:
                out += [[b[0] + (a[0] - b[0]) / 4, b[1] + (a[1] - b[1]) / 4], [b[0] + (c[0] - b[0]) / 4, b[1] + (c[1] - b[1]) / 4]]
        ring = out
    return ring


def resized(ring, target):
    """磨圆以后会缩小一圈，按中心放回 [target] 平方度。"""
    if any(abs(p[0]) > 179.99 for p in ring):
        return ring
    k = math.sqrt(target / area(ring))
    cx, cy = sum(p[0] for p in ring) / len(ring), sum(p[1] for p in ring) / len(ring)
    return [[cx + (p[0] - cx) * k, cy + (p[1] - cy) * k] for p in ring]


def main(src, dst):
    rings = []
    for f in json.load(open(src, encoding='utf-8'))['features']:
        g = f['geometry']
        for poly in g['coordinates'] if g['type'] == 'MultiPolygon' else [g['coordinates']]:
            for ring in poly:
                size = area(ring[:-1])
                polar = min(abs(p[1]) for p in ring) > 66
                if size < (MIN_AREA_POLAR if polar else MIN_AREA):
                    continue
                if size < 10 and math.dist(ring[0], SKIP) < 3:
                    continue
                far = max(range(len(ring)), key=lambda i: (ring[i][0] - ring[0][0]) ** 2 + (ring[i][1] - ring[0][1]) ** 2)
                # 断开处的点留下，两边才对得上
                keep = sorted({0, far, len(ring) - 1} | {i for i, p in enumerate(ring) if abs(p[0]) > 179.99})
                tolerance = min(TOLERANCE, ISLAND * math.sqrt(size))
                shape = rounded(simplify(ring, keep, tolerance)[:-1])
                if size < 200:
                    shape = resized(shape, size)
                q = []
                for x, y in shape:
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
