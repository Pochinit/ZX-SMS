"""
Вектор №1: «постеризация + контуры». Картинка → K цветов → связные области → их контуры, упрощённые
до многоугольников (по желанию сглаженные сплайном) → рисуем от больших к маленьким.

Битовая стоимость считается честно, по простому коду (без арифметического кодера — с ним было бы ещё ~10–15% меньше):
  заголовок 24 бит | палитра K×12 бит (RGB 4:4:4) | N полигонов: цвет ⌈log2 K⌉, число вершин (Элиас-гамма),
  первая вершина абсолютно, остальные — приращения кодом Экспа-Голомба.
"""
import os; os.chdir(os.path.dirname(os.path.abspath(__file__)))  # пути — от папки эксперимента
import itertools
import math
import sys

import cv2
import numpy as np


def gamma_bits(n):  # n >= 1
    return 2 * int(math.floor(math.log2(n))) + 1


def eg_bits(v, k):  # знаковое число, Эксп-Голомб порядка k
    u = 2 * v if v >= 0 else -2 * v - 1
    return gamma_bits((u >> k) + 1) + k


def quantize(img, k, seed=0):
    """K-средних в пространстве Lab по слегка сглаженной картинке. Возвращает метки и палитру RGB 4:4:4."""
    sm = cv2.bilateralFilter(img, 7, 40, 7)
    lab = cv2.cvtColor(sm, cv2.COLOR_BGR2LAB).reshape(-1, 3).astype(np.float32)
    cv2.setRNGSeed(seed)
    _, lab_lbl, _ = cv2.kmeans(lab, k, None, (cv2.TERM_CRITERIA_EPS + cv2.TERM_CRITERIA_MAX_ITER, 30, 0.5), 3, cv2.KMEANS_PP_CENTERS)
    lbl = lab_lbl.reshape(img.shape[:2])
    pal = []
    for i in range(k):
        m = lbl == i
        c = img[m].mean(axis=0) if m.any() else np.zeros(3)
        pal.append(np.round(c / 17).clip(0, 15).astype(int) * 17)  # 4 бита на канал
    lbl = cv2.medianBlur(lbl.astype(np.uint8), 3)
    return lbl, np.array(pal)


def regions(lbl, k):
    """Все связные области всех цветов: (площадь внутри внешнего контура, цвет, контур, толщина, маска-bbox)."""
    out = []
    for c in range(k):
        mask = (lbl == c).astype(np.uint8)
        n, cc, stats, _ = cv2.connectedComponentsWithStats(mask, connectivity=4)
        for i in range(1, n):
            x, y, bw, bh, area = stats[i]
            comp = (cc[y:y + bh, x:x + bw] == i).astype(np.uint8)
            cnts, _ = cv2.findContours(comp, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE, offset=(int(x), int(y)))
            if not cnts:
                continue
            cnt = max(cnts, key=len)
            per = max(1.0, cv2.arcLength(cnt, True))
            thick = 2.0 * area / per  # средняя толщина: у линии ~ её ширина, у пятна — большая
            enclosed = max(cv2.contourArea(cnt), float(area))
            out.append(dict(enc=enclosed, area=int(area), col=c, cnt=cnt, thick=thick, box=(int(x), int(y)), comp=comp))
    out.sort(key=lambda r: -r["enc"])  # сначала то, что охватывает больше: рамка рисуется раньше своей начинки
    return out


def trace_skeleton(comp):
    """Скелет тонкой области → ломаные (обход от концов, потом остатки циклов)."""
    from skimage.morphology import skeletonize
    sk = skeletonize(comp > 0)
    pts = set(zip(*np.nonzero(sk)))
    nb = lambda p: [(p[0] + dy, p[1] + dx) for dy in (-1, 0, 1) for dx in (-1, 0, 1) if (dy or dx) and (p[0] + dy, p[1] + dx) in pts]
    paths = []
    while pts:
        ends = [p for p in pts if len(nb(p)) == 1]
        start = ends[0] if ends else next(iter(pts))
        path, cur = [start], start
        pts.discard(start)
        while True:
            nx = nb(cur)
            if not nx:
                break
            # предпочесть соседа по прямой (4-связность), чтобы не срезать углы
            nx.sort(key=lambda q: abs(q[0] - cur[0]) + abs(q[1] - cur[1]))
            cur = nx[0]
            pts.discard(cur)
            path.append(cur)
        if len(path) >= 3:
            paths.append(np.array([(x, y) for y, x in path], float))
    return paths


WIDTHS = (1.5, 2.5, 4.0, 6.0)  # толщина штриха в пикселях картинки 256 px


def catmull(pts, steps=6):
    """Замкнутый сплайн Катмулла-Рома через вершины многоугольника — «векторная» гладкость."""
    p = np.asarray(pts, float)
    n = len(p)
    res = []
    for i in range(n):
        p0, p1, p2, p3 = p[i - 1], p[i], p[(i + 1) % n], p[(i + 2) % n]
        for t in np.linspace(0, 1, steps, endpoint=False):
            t2, t3 = t * t, t * t * t
            res.append(0.5 * ((2 * p1) + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3))
    return np.array(res)


_cache = {}


def encode(img, k, eps, min_area, grid, smooth, strokes=True, k_eg=2):
    """Собрать векторное описание и посчитать его стоимость в битах."""
    h, w = img.shape[:2]
    key = (id(img), k)
    if key not in _cache:
        lbl, pal = quantize(img, k)
        _cache[key] = (pal, regions(lbl, k))
    pal, regs = _cache[key]
    scale = (grid - 1) / max(w, h)
    cb = max(1, math.ceil(math.log2(k)))
    cbits = math.ceil(math.log2(grid))
    bg = regs[0]["col"]
    shapes, bits = [], 24 + 3 + 12 * k + 1  # заголовок, K, палитра, флаг сглаживания
    px256 = 256 / max(w, h)

    def path_bits(q):
        d = np.diff(q, axis=0)
        return gamma_bits(len(q) - 1) + 2 * cbits + sum(eg_bits(int(x), k_eg) for x in d.ravel())

    for r in regs[1:]:
        if r["area"] < min_area or r["thick"] < 1.1:  # мелочь и «бахрома» сглаживания
            continue
        if strokes and r["thick"] <= 4.5:  # тонкая область — это линия: кодируем осевую и толщину
            wi = int(np.argmin([abs(r["thick"] * px256 - x) for x in WIDTHS]))
            lines = []
            for pth in trace_skeleton(r["comp"]):
                pth = pth + r["box"]
                ap = cv2.approxPolyDP(pth.astype(np.float32).reshape(-1, 1, 2), eps, False).reshape(-1, 2)
                q = np.round(ap * scale).astype(int)
                q = np.array([v for i, v in enumerate(q) if i == 0 or not np.array_equal(v, q[i - 1])])
                if len(q) >= 2:
                    lines.append(q)
            if not lines:
                continue
            b = 1 + cb + 2 + gamma_bits(len(lines)) + sum(path_bits(q) for q in lines)
            shapes.append(("line", r["col"], lines, WIDTHS[wi] / px256))
            bits += b
            continue
        poly = cv2.approxPolyDP(r["cnt"], eps, True).reshape(-1, 2)
        q = np.round(poly * scale).astype(int)
        q = np.array([v for i, v in enumerate(q) if i == 0 or not np.array_equal(v, q[i - 1])])
        if len(q) < 3:
            continue
        shapes.append(("poly", r["col"], q, 0))
        bits += 1 + cb + path_bits(q) - 1  # число вершин >= 3: гамма от n-2
    bits += gamma_bits(len(shapes) + 1)
    return dict(pal=pal, bg=bg, shapes=shapes, scale=scale, smooth=smooth, bits=bits, w=w, h=h)


def render(v, ss=4):
    w, h = v["w"], v["h"]
    can = np.zeros((h * ss, w * ss, 3), np.uint8)
    can[:] = v["pal"][v["bg"]]
    f = ss / v["scale"]
    for kind, col, q, width in v["shapes"]:
        color = tuple(int(x) for x in v["pal"][col])
        if kind == "poly":
            pts = catmull(q) if v["smooth"] and len(q) >= 4 else q.astype(float)
            cv2.fillPoly(can, [np.round(pts * f).astype(np.int32)], color, cv2.LINE_AA)
        else:
            th = max(1, int(round(width * ss)))
            for line in q:
                cv2.polylines(can, [np.round(line * f).astype(np.int32)], False, color, th, cv2.LINE_AA)
    return cv2.resize(can, (w, h), interpolation=cv2.INTER_AREA)


def psnr(a, b):
    mse = np.mean((a.astype(float) - b.astype(float)) ** 2)
    return 10 * math.log10(255 ** 2 / mse) if mse > 0 else 99


def best(img, budget):
    """Перебор параметров: лучшая по PSNR картинка, которая влезает в бюджет бит."""
    top = None
    for k, grid, smooth in itertools.product((2, 3, 4, 5, 6, 8), (64, 128, 256), (False, True)):
        for eps in (0.6, 1.0, 1.5, 2.2, 3.2, 4.5, 6.5):
            for min_area in (4, 12, 30, 80, 200, 600):
                v = encode(img, k, eps, min_area, grid, smooth)
                if v["bits"] > budget:
                    continue
                r = render(v)
                p = psnr(img, r)
                if top is None or p > top[0]:
                    top = (p, v, r, dict(k=k, grid=grid, smooth=smooth, eps=eps, min_area=min_area))
    return top


if __name__ == "__main__":
    name, parts = sys.argv[1], int(sys.argv[2])
    img = cv2.imread(f"img/{name}.png")
    budget = 957 * parts - 3 - 2  # минус тип сообщения и код вида картинки
    res = best(img, budget)
    if res is None:
        print(name, parts, "не влезает")
        sys.exit()
    p, v, r, prm = res
    cv2.imwrite(f"out/{name}_contour_{parts}.png", r)
    print(f"{name} {parts}: {v['bits']} бит, полигонов {len(v['shapes'])}, PSNR {p:.2f}, {prm}")
