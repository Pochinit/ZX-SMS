/*
 * Вектор №2: картинка из N полупрозрачных треугольников (идея «Primitive»): жадно, по одному,
 * каждый — случайный поиск + восхождение. Цвет треугольника считается точно (оптимум МНК), с квантованием 4:4:4.
 * Вход: W H GRID N SEED, затем W*H*3 байт RGB в stdin. Выход: «bg r g b» и N строк «x0 y0 x1 y1 x2 y2 r g b» в координатах сетки.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>

static int W, H, G;
static float *tgt, *cur;
static const float A = 0.5f;

static unsigned rs = 1;
static inline unsigned rnd(void) { rs ^= rs << 13; rs ^= rs >> 17; rs ^= rs << 5; return rs; }
static inline int rr(int n) { return (int)(rnd() % (unsigned)n); }

typedef struct { int v[6]; int c[3]; double gain; } Tri;

static inline float gx(int g) { return (g + 0.5f) * W / G; }  /* сетка -> пиксели */
static inline float gy(int g) { return (g + 0.5f) * H / G; }

/* перебрать пиксели треугольника (центры пикселей), вызвать f */
#define SCAN(T, ...) do {                                                         \
    float x0 = gx((T)->v[0]), y0 = gy((T)->v[1]), x1 = gx((T)->v[2]), y1 = gy((T)->v[3]), \
          x2 = gx((T)->v[4]), y2 = gy((T)->v[5]);                                    \
    int ymin = (int)floorf(fminf(y0, fminf(y1, y2))), ymax = (int)ceilf(fmaxf(y0, fmaxf(y1, y2))); \
    if (ymin < 0) ymin = 0; if (ymax > H - 1) ymax = H - 1;                          \
    for (int y = ymin; y <= ymax; y++) {                                             \
        float py = y + 0.5f, xa = 1e9f, xb = -1e9f;                                  \
        float ex[3][4] = {{x0, y0, x1, y1}, {x1, y1, x2, y2}, {x2, y2, x0, y0}};       \
        for (int e = 0; e < 3; e++) {                                                \
            float ax = ex[e][0], ay = ex[e][1], bx = ex[e][2], by = ex[e][3];        \
            if ((ay <= py && by > py) || (by <= py && ay > py)) {                    \
                float xx = ax + (py - ay) * (bx - ax) / (by - ay);                   \
                if (xx < xa) xa = xx; if (xx > xb) xb = xx;                          \
            }                                                                        \
        }                                                                            \
        int xs = (int)ceilf(xa - 0.5f), xe = (int)floorf(xb - 0.5f);                 \
        if (xs < 0) xs = 0; if (xe > W - 1) xe = W - 1;                              \
        for (int x = xs; x <= xe; x++) { int i = y * W + x; __VA_ARGS__ }                   \
    } } while (0)

/* оптимальный цвет и выигрыш (уменьшение суммы квадратов ошибки) */
static double eval(Tri *t) {
    double s[3] = {0, 0, 0}; long n = 0;
    SCAN(t, { for (int k = 0; k < 3; k++) s[k] += (tgt[i * 3 + k] - (1 - A) * cur[i * 3 + k]) / A; n++; });
    if (n == 0) return t->gain = -1;
    for (int k = 0; k < 3; k++) {
        int c = (int)lrint(s[k] / n / 17.0); if (c < 0) c = 0; if (c > 15) c = 15;
        t->c[k] = c * 17;
    }
    double g = 0;
    SCAN(t, { for (int k = 0; k < 3; k++) {
        float o = tgt[i * 3 + k] - cur[i * 3 + k], nv = tgt[i * 3 + k] - ((1 - A) * cur[i * 3 + k] + A * t->c[k]);
        g += o * o - nv * nv; } });
    return t->gain = g;
}

static void apply(Tri *t) {
    SCAN(t, { for (int k = 0; k < 3; k++) cur[i * 3 + k] = (1 - A) * cur[i * 3 + k] + A * t->c[k]; });
}

static void randtri(Tri *t) {
    int cx = rr(G), cy = rr(G), r = 2 + rr(G / 3 + 1);
    for (int k = 0; k < 3; k++) {
        int x = cx + rr(2 * r + 1) - r, y = cy + rr(2 * r + 1) - r;
        t->v[2 * k] = x < 0 ? 0 : x >= G ? G - 1 : x;
        t->v[2 * k + 1] = y < 0 ? 0 : y >= G ? G - 1 : y;
    }
}

int main(int argc, char **argv) {
    W = atoi(argv[1]); H = atoi(argv[2]); G = atoi(argv[3]); int N = atoi(argv[4]); rs = (unsigned)atoi(argv[5]) * 2654435761u + 1;
    unsigned char *buf = malloc((size_t)W * H * 3);
    if (fread(buf, 1, (size_t)W * H * 3, stdin) != (size_t)W * H * 3) return 1;
    tgt = malloc(sizeof(float) * W * H * 3); cur = malloc(sizeof(float) * W * H * 3);
    double m[3] = {0, 0, 0};
    for (int i = 0; i < W * H * 3; i++) { tgt[i] = buf[i]; m[i % 3] += buf[i]; }
    int bg[3];
    for (int k = 0; k < 3; k++) { int c = (int)lrint(m[k] / (W * H) / 17.0); bg[k] = (c > 15 ? 15 : c) * 17; }
    for (int i = 0; i < W * H; i++) for (int k = 0; k < 3; k++) cur[i * 3 + k] = bg[k];
    printf("bg %d %d %d\n", bg[0], bg[1], bg[2]);
    for (int s = 0; s < N; s++) {
        Tri best; best.gain = -1e30;
        for (int tr = 0; tr < 600; tr++) { Tri t; randtri(&t); if (eval(&t) > best.gain) best = t; }
        for (int it = 0, stale = 0; it < 4000 && stale < 600; it++) {
            Tri t = best; int k = rr(6), d = 1 + rr(G / 8 + 1);
            t.v[k] += rr(2 * d + 1) - d; if (t.v[k] < 0) t.v[k] = 0; if (t.v[k] >= G) t.v[k] = G - 1;
            if (eval(&t) > best.gain) { best = t; stale = 0; } else stale++;
        }
        if (best.gain <= 0) break;
        apply(&best);
        printf("%d %d %d %d %d %d %d %d %d\n", best.v[0], best.v[1], best.v[2], best.v[3], best.v[4], best.v[5], best.c[0], best.c[1], best.c[2]);
    }
    return 0;
}
