"""Тестовые картинки 256 px: три фото (из scikit-image) и три «векторных» (рисуются здесь)."""
import os; os.chdir(os.path.dirname(os.path.abspath(__file__)))  # пути — от папки эксперимента
import math
import cairocffi as cairo
import numpy as np
import cv2
from skimage import data

OUT = "img/"


def save(name, rgb):
    h, w = rgb.shape[:2]
    k = 256 / max(h, w)
    rgb = cv2.resize(rgb, (round(w * k), round(h * k)), interpolation=cv2.INTER_AREA)
    cv2.imwrite(OUT + name + ".png", cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR))


def surface(w=256, h=192):
    s = cairo.ImageSurface(cairo.FORMAT_RGB24, w, h)
    return s, cairo.Context(s)


def to_rgb(s):
    a = np.frombuffer(s.get_data(), np.uint8).reshape(s.get_height(), s.get_stride() // 4, 4)[:, : s.get_width()]
    return a[:, :, [2, 1, 0]].copy()


def cartoon():
    s, c = surface()
    c.set_source_rgb(0.53, 0.78, 0.95); c.paint()                                  # небо
    c.set_source_rgb(1.0, 0.85, 0.2); c.arc(205, 40, 22, 0, 2 * math.pi); c.fill()  # солнце
    c.set_source_rgb(0.35, 0.7, 0.3); c.rectangle(0, 140, 256, 52); c.fill()        # трава
    c.set_source_rgb(0.15, 0.3, 0.7)                                                # море
    c.move_to(0, 120); c.curve_to(60, 110, 120, 130, 256, 118); c.line_to(256, 145); c.line_to(0, 145); c.close_path(); c.fill()
    c.set_source_rgb(0.95, 0.92, 0.85); c.rectangle(40, 90, 70, 55); c.fill()       # дом
    c.set_source_rgb(0.75, 0.2, 0.15); c.move_to(32, 92); c.line_to(75, 58); c.line_to(118, 92); c.close_path(); c.fill()
    c.set_source_rgb(0.45, 0.28, 0.12); c.rectangle(65, 115, 18, 30); c.fill()      # дверь
    c.set_source_rgb(0.4, 0.75, 0.95); c.rectangle(88, 102, 15, 13); c.fill()       # окно
    c.set_source_rgb(0.4, 0.25, 0.1); c.rectangle(170, 105, 10, 40); c.fill()       # дерево
    c.set_source_rgb(0.2, 0.55, 0.2); c.arc(175, 95, 24, 0, 2 * math.pi); c.fill()
    c.set_source_rgb(1, 1, 1)                                                       # облако
    for x, y, r in ((60, 35, 13), (75, 30, 16), (92, 36, 12)):
        c.arc(x, y, r, 0, 2 * math.pi); c.fill()
    c.set_source_rgb(0.1, 0.1, 0.1); c.set_line_width(2)                            # чайка
    c.move_to(130, 50); c.curve_to(135, 44, 140, 44, 145, 50); c.curve_to(150, 44, 155, 44, 160, 50); c.stroke()
    return to_rgb(s)


def logo():
    s, c = surface(256, 256)
    c.set_source_rgb(1, 1, 1); c.paint()
    c.set_source_rgb(0.05, 0.05, 0.25); c.arc(128, 128, 110, 0, 2 * math.pi); c.fill()
    c.save(); c.arc(128, 128, 110, 0, 2 * math.pi); c.clip()
    for i, col in enumerate(((0.9, 0.1, 0.1), (1, 0.85, 0), (0.1, 0.75, 0.2), (0.1, 0.7, 0.95))):
        x = 150 + i * 18
        c.set_source_rgb(*col)
        c.move_to(x, 240); c.line_to(x + 18, 240); c.line_to(x + 88, 100); c.line_to(x + 70, 100); c.close_path(); c.fill()
    c.restore()
    c.set_source_rgb(1, 1, 1)
    c.select_font_face("DejaVu Sans", cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD); c.set_font_size(96)
    c.move_to(52, 162); c.show_text("ZX")
    return to_rgb(s)


def sketch():
    """Схема-карта от руки: улицы, река, отметка, подписи — как нарисовали бы «как пройти»."""
    s, c = surface()
    c.set_source_rgb(1, 1, 0.97); c.paint()
    c.set_source_rgb(0.1, 0.1, 0.1); c.set_line_width(3); c.set_line_cap(cairo.LINE_CAP_ROUND)
    c.move_to(10, 60); c.curve_to(80, 55, 150, 70, 250, 62); c.stroke()            # улица
    c.move_to(120, 5); c.curve_to(118, 80, 125, 130, 122, 190); c.stroke()         # улица
    c.set_source_rgb(0.1, 0.35, 0.85); c.set_line_width(6)
    c.move_to(0, 160); c.curve_to(70, 140, 160, 185, 256, 150); c.stroke()          # река
    c.set_source_rgb(0.85, 0.1, 0.1); c.set_line_width(3)
    c.move_to(180, 95); c.line_to(200, 115); c.move_to(200, 95); c.line_to(180, 115); c.stroke()  # крестик
    c.set_source_rgb(0.1, 0.1, 0.1); c.set_line_width(2)
    c.move_to(130, 80); c.curve_to(150, 85, 165, 95, 176, 103); c.stroke()          # стрелка к крестику
    c.move_to(168, 96); c.line_to(176, 103); c.line_to(166, 105); c.stroke()
    c.rectangle(40, 80, 40, 30); c.stroke()                                          # здание
    c.select_font_face("DejaVu Sans"); c.set_font_size(13)
    c.move_to(30, 128); c.show_text("школа"); c.move_to(170, 135); c.show_text("тут!")
    return to_rgb(s)


if __name__ == "__main__":
    import os
    os.makedirs(OUT, exist_ok=True)
    save("photo_astronaut", data.astronaut())
    save("photo_cat", data.chelsea())
    save("photo_coffee", data.coffee())
    save("draw_cartoon", cartoon())
    save("draw_logo", logo())
    save("draw_sketch", sketch())
    print(sorted(os.listdir(OUT)))
