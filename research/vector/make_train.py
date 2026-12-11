"""Обучающий набор для TrainPrior: картинки scikit-image (не тестовые) + синтетические рисунки."""
import os, random, math, skimage
from PIL import Image, ImageDraw
os.makedirs('/tmp/vec/train', exist_ok=True)
d = os.path.join(os.path.dirname(skimage.__file__), 'data')
for n in ['camera.png', 'coins.png', 'horse.png', 'rocket.jpg', 'motorcycle_left.png', 'ihc.png', 'phantom.png', 'retina.jpg',
          'page.png', 'text.png', 'color.png', 'hubble_deep_field.jpg', 'moon.png', 'logo.png', 'chessboard_RGB.png', 'brick.png']:
    im = Image.open(os.path.join(d, n)).convert('RGB'); im.thumbnail((400, 400)); im.save('/tmp/vec/train/sk_' + n.split('.')[0] + '.png')
random.seed(7)
pal = [(255, 255, 255), (0, 0, 0), (230, 40, 40), (40, 120, 230), (250, 200, 40), (60, 170, 80), (150, 80, 200), (250, 140, 30), (120, 70, 40), (200, 200, 200)]
for i in range(24):
    W, H = random.choice([(320, 240), (240, 320), (300, 300)])
    im = Image.new('RGB', (W, H), random.choice(pal[:2] + [pal[9], pal[4]])); dr = ImageDraw.Draw(im)
    for _ in range(random.randint(3, 9)):
        c = random.choice(pal); x, y = random.randint(0, W), random.randint(0, H); r = random.randint(15, 90); t = random.random()
        if t < 0.4:
            dr.ellipse([x - r, y - r * random.uniform(.5, 1.5), x + r, y + r * random.uniform(.5, 1.5)], fill=c, outline=(0, 0, 0) if random.random() < .5 else None, width=3)
        elif t < 0.7:
            k = random.randint(3, 7)
            dr.polygon([(x + r * math.cos(2 * math.pi * j / k + random.uniform(-.3, .3)), y + r * math.sin(2 * math.pi * j / k + random.uniform(-.3, .3))) for j in range(k)], fill=c, outline=(0, 0, 0))
        else:
            pts = [(x, y)]; a = random.uniform(0, 6.28)
            for j in range(random.randint(5, 25)):
                a += random.uniform(-.5, .5); x += 8 * math.cos(a); y += 8 * math.sin(a); pts.append((x, y))
            dr.line(pts, fill=c, width=random.choice([2, 4, 7, 12]), joint='curve')
    im.save('/tmp/vec/train/syn_%02d.png' % i)
