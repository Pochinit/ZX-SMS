"""Треугольники: подбор в tri.c на картинке 128 px, отрисовка в полном размере, бюджет бит — как у растра."""
import os; os.chdir(os.path.dirname(os.path.abspath(__file__)))  # пути — от папки эксперимента
import math
import subprocess
import sys

import cv2
import numpy as np

sys.path.insert(0, ".")
from contour import psnr  # noqa: E402


def run(img, grid, n, seed=1):
    h, w = img.shape[:2]
    k = 128 / max(w, h)
    small = cv2.resize(img, (round(w * k), round(h * k)), interpolation=cv2.INTER_AREA)
    rgb = cv2.cvtColor(small, cv2.COLOR_BGR2RGB)
    out = subprocess.run(["./tri", str(rgb.shape[1]), str(rgb.shape[0]), str(grid), str(n), str(seed)],
                         input=rgb.tobytes(), capture_output=True, check=True).stdout.decode().split("\n")
    bg = list(map(int, out[0].split()[1:]))
    tris = [list(map(int, l.split())) for l in out[1:] if l.strip()]
    return bg, tris


def render(shape, grid, bg, tris, ss=4):
    h, w = shape[:2]
    can = np.zeros((h * ss, w * ss, 3), np.float32)
    can[:] = bg[::-1]
    for t in tris:
        pts = np.array([[(t[2 * i] + 0.5) * w * ss / grid, (t[2 * i + 1] + 0.5) * h * ss / grid] for i in range(3)])
        mask = np.zeros((h * ss, w * ss), np.uint8)
        cv2.fillPoly(mask, [np.round(pts).astype(np.int32)], 255, cv2.LINE_AA)
        a = (mask.astype(np.float32) / 255 * 0.5)[..., None]
        can = can * (1 - a) + np.array(t[6:9][::-1], np.float32) * a
    return cv2.resize(np.clip(can, 0, 255).astype(np.uint8), (w, h), interpolation=cv2.INTER_AREA)


if __name__ == "__main__":
    name, parts = sys.argv[1], int(sys.argv[2])
    img = cv2.imread(f"img/{name}.png")
    budget = 957 * parts - 3 - 2
    top = None
    for grid in (64, 128):
        cb = int(math.log2(grid))
        per = 6 * cb + 12
        n = (budget - 24 - 12 - 8) // per  # заголовок, фон, число фигур
        bg, tris = run(img, grid, n)
        r = render(img.shape, grid, bg, tris)
        p = psnr(img, r)
        if top is None or p > top[0]:
            top = (p, grid, len(tris), r, 24 + 12 + 8 + len(tris) * per)
    p, grid, n, r, bits = top
    cv2.imwrite(f"out/{name}_tri_{parts}.png", r)
    print(f"{name} {parts}: {bits} бит, треугольников {n} (сетка {grid}), PSNR {p:.2f}")
