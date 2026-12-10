#!/usr/bin/env python3
"""
Генератор звуков ZX-SMS. Все звуки синтезируются здесь, с нуля — никаких чужих сэмплов и мелодий.

    python3 tools/gen_sounds.py ВЫХОДНАЯ_ПАПКА [ВЫХОДНАЯ_ПАПКА ...]

Пишет WAV (моно, 22050 Гц, 16 бит):
  <тема>_click / _key / _send / _recv / _error  — звуки интерфейса для тем zx, lcd, term, modern;
  n_*                                            — звуки оповещения о новом сообщении (по два на тему).
Нужен только numpy.
"""
import sys
import wave
from pathlib import Path

import numpy as np

SR = 22050
RNG = np.random.default_rng(1982)  # детерминированно: одна и та же сборка — одни и те же байты


# ------------------------------------------------------------------ примитивы

def t(d):
    return np.arange(int(SR * d)) / SR


def silence(d):
    return np.zeros(int(SR * d))


def fade(x, a=0.002, r=0.004):
    """Короткие нарастание и спад — чтобы не было щелчка на краях."""
    x = x.copy()
    na, nr = min(len(x), int(SR * a)), min(len(x), int(SR * r))
    if na:
        x[:na] *= np.linspace(0, 1, na)
    if nr:
        x[-nr:] *= np.linspace(1, 0, nr)
    return x


def square(f, d, duty=0.5):
    ph = (t(d) * f) % 1.0
    return np.where(ph < duty, 1.0, -1.0)


def sine(f, d, phase=0.0):
    return np.sin(2 * np.pi * f * t(d) + phase)


def sweep(f0, f1, d):
    """Синус с плавно меняющейся частотой (непрерывная фаза)."""
    f = np.linspace(f0, f1, int(SR * d))
    return np.sin(2 * np.pi * np.cumsum(f) / SR)


def decay(x, tau):
    return x * np.exp(-t(len(x) / SR) / tau)


def lowpass(x, fc):
    """Однополюсный ФНЧ: смягчает резкий меандр (пьезо, бипер)."""
    a = np.exp(-2 * np.pi * fc / SR)
    y = np.empty_like(x)
    acc = 0.0
    for i, v in enumerate(x):
        acc = (1 - a) * v + a * acc
        y[i] = acc
    return y


def highpass(x, fc):
    return x - lowpass(x, fc)


def cat(*parts):
    return np.concatenate(parts)


def bell(f, d, tau):
    """Колокольчик: неравномерные обертоны с разным затуханием."""
    x = np.zeros(int(SR * d))
    for mult, amp, k in ((1.0, 1.0, 1.0), (2.76, 0.45, 0.6), (5.40, 0.25, 0.35), (8.93, 0.12, 0.2)):
        x += amp * decay(sine(f * mult, d), tau * k)
    return x


def marimba(f, d=0.35):
    return decay(sine(f, d) + 0.3 * decay(sine(f * 4, d), 0.03), 0.09)


def fsk(bits, f0, f1, baud):
    """Модемная частотная манипуляция с непрерывной фазой."""
    n = int(SR / baud)
    f = np.repeat([f1 if b else f0 for b in bits], n)
    return np.sin(2 * np.pi * np.cumsum(f) / SR)


def norm(x, peak):
    m = np.max(np.abs(x))
    return x * (peak / m) if m > 0 else x


# ------------------------------------------------------------------ ZX Spectrum: однобитный бипер

def zx_beep(f, d):
    return lowpass(square(f, d), 7000)


def zx_sounds():
    s = {}
    s["zx_click"] = fade(zx_beep(1100, 0.006), 0.0005, 0.001)
    s["zx_key"] = fade(zx_beep(1400, 0.003), 0.0003, 0.0008)
    s["zx_send"] = cat(*[cat(fade(zx_beep(f, 0.045)), silence(0.008)) for f in (523, 659, 784, 1047)])
    s["zx_recv"] = cat(fade(zx_beep(784, 0.07)), silence(0.025), fade(zx_beep(1047, 0.09)))
    s["zx_error"] = fade(zx_beep(98, 0.28), 0.003, 0.02)
    # «Бипер»: восходящая фраза с остановкой на верхней ноте
    s["n_zx_beeper"] = cat(*[cat(fade(zx_beep(f, d)), silence(0.012))
                             for f, d in ((659, 0.06), (784, 0.06), (988, 0.06), (1319, 0.06), (988, 0.05), (1319, 0.18))])
    # «Загрузка с ленты»: пилот-тон и поток бит, как у магнитофона Spectrum (длины импульсов из ПЗУ, 3,5 МГц)
    tstate = 1 / 3_500_000
    pulses = [2168] * 290 + [667, 735] + [855 if b else 1710 for b in RNG.integers(0, 2, 520) for _ in (0, 1)]
    out, level = [], 1.0
    for p in pulses:
        out.append(np.full(max(1, int(round(p * tstate * SR))), level))
        level = -level
    tape = lowpass(np.concatenate(out), 6000)[: int(SR * 0.95)]
    s["n_zx_tape"] = fade(tape, 0.005, 0.03)
    return s


# ------------------------------------------------------------------ ЖК: пьезопищалка

def piezo(f, d):
    return lowpass(square(f, d), 9000)


def lcd_sounds():
    s = {}
    s["lcd_click"] = fade(piezo(2000, 0.008))
    s["lcd_key"] = fade(piezo(2600, 0.004), 0.0005, 0.001)
    s["lcd_send"] = cat(fade(piezo(1800, 0.04)), silence(0.015), fade(piezo(2400, 0.05)))
    s["lcd_recv"] = cat(fade(piezo(2400, 0.04)), silence(0.015), fade(piezo(1800, 0.05)))
    s["lcd_error"] = cat(*[cat(fade(piezo(1000, 0.05)), silence(0.04)) for _ in range(3)])
    phrase = cat(*[cat(fade(piezo(f, 0.085)), silence(0.018)) for f in (1568, 2093, 1760, 2349, 2093)])
    s["n_lcd_trill"] = cat(phrase, silence(0.12), phrase)
    pip = cat(fade(piezo(2637, 0.11)), silence(0.06), fade(piezo(2637, 0.11)))
    s["n_lcd_double"] = cat(pip, silence(0.3), pip)
    return s


# ------------------------------------------------------------------ Терминал: телетайп, модем, BEL

def tick(d, fc, tau):
    n = RNG.standard_normal(int(SR * d))
    return decay(highpass(lowpass(n, fc * 1.6), fc * 0.6), tau)


def term_sounds():
    s = {}
    thump = decay(sine(140, 0.018), 0.006)
    s["term_click"] = fade(tick(0.018, 3200, 0.004) + 0.5 * thump, 0.0003, 0.003)
    s["term_key"] = fade(tick(0.008, 4000, 0.002), 0.0002, 0.002)
    s["term_send"] = fade(fsk(RNG.integers(0, 2, 54), 1200, 2200, 300), 0.004, 0.01)
    s["term_recv"] = fade(decay(sine(800, 0.25) + 0.25 * sine(1600, 0.25), 0.09), 0.002, 0.02)
    s["term_error"] = cat(fade(lowpass(square(440, 0.11), 3000)), silence(0.05), fade(lowpass(square(330, 0.16), 3000)))
    answer = fade(sine(2100, 0.28), 0.01, 0.01)
    chatter = fade(fsk(RNG.integers(0, 2, 120), 980, 1180, 300) + 0.6 * fsk(RNG.integers(0, 2, 120), 1650, 1850, 300), 0.01, 0.01)
    noise = fade(0.5 * highpass(lowpass(RNG.standard_normal(int(SR * 0.22)), 3200), 400), 0.01, 0.06)
    s["n_term_modem"] = cat(answer, silence(0.05), chatter[: int(SR * 0.42)], noise)
    s["n_term_bell"] = cat(bell(1319, 0.45, 0.25)[: int(SR * 0.22)], bell(1319, 0.9, 0.3))
    return s


# ------------------------------------------------------------------ Современная: мягкие звуки

def modern_sounds():
    s = {}
    s["modern_click"] = fade(decay(sweep(620, 300, 0.03), 0.008), 0.0005, 0.004)
    s["modern_key"] = fade(decay(sweep(900, 500, 0.012), 0.003), 0.0003, 0.002)
    whoosh = decay(lowpass(RNG.standard_normal(int(SR * 0.16)), 2500), 0.06) * 0.15
    s["modern_send"] = fade(sweep(500, 1250, 0.16) * np.hanning(int(SR * 0.16)) + whoosh, 0.003, 0.01)
    s["modern_recv"] = cat(marimba(659, 0.12), marimba(988, 0.35))
    s["modern_error"] = cat(fade(decay(sine(220, 0.12), 0.04)), silence(0.03), fade(decay(sine(175, 0.16), 0.05)))
    drop = lambda f0, f1: fade(decay(sweep(f0, f1, 0.18), 0.05), 0.001, 0.02)
    s["n_mod_drop"] = cat(drop(700, 1500), silence(0.07), drop(900, 1900))
    chime = np.zeros(int(SR * 1.2))
    for i, f in enumerate((1047, 1319, 1568)):
        b = bell(f, 1.2 - i * 0.12, 0.35)
        chime[int(SR * 0.12 * i): int(SR * 0.12 * i) + len(b)] += b
    s["n_mod_chime"] = fade(chime, 0.002, 0.05)
    return s


# ------------------------------------------------------------------ запись

def write(path, x):
    pcm = (np.clip(x, -1, 1) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sounds = {}
    for gen in (zx_sounds, lcd_sounds, term_sounds, modern_sounds):
        sounds.update(gen())
    for d in sys.argv[1:]:
        out = Path(d)
        out.mkdir(parents=True, exist_ok=True)
        for name, x in sorted(sounds.items()):
            peak = 0.8 if name.startswith("n_") else (0.35 if name.endswith("_key") else 0.55)
            write(out / f"{name}.wav", norm(x, peak))
    total = sum(len(x) for x in sounds.values()) * 2
    print(f"{len(sounds)} звуков, {total / 1024:.0f} КБ PCM → {', '.join(sys.argv[1:])}")


if __name__ == "__main__":
    main()
