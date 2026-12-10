import os; os.chdir(os.path.dirname(os.path.abspath(__file__)))  # пути — от папки эксперимента
from PIL import Image, ImageDraw, ImageFont
import cv2, numpy as np, math
from skimage.metrics import structural_similarity as ssim
F=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf',15)
f2=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf',13)
rows=[('draw_cartoon','Рисунок'),('draw_logo','Логотип'),('draw_sketch','Схема от руки'),('photo_cat','Фото'),('photo_astronaut','Фото')]
cols=[('orig',0,'Оригинал'),('raster',1,'Сейчас: 1 SMS'),('contour',1,'Вектор: 1 SMS'),('raster',2,'Сейчас: 2 SMS'),('contour',2,'Вектор: 2 SMS'),('raster',4,'Сейчас: 4 SMS')]
CW,CH,PAD,TOP,LEFT=200,150,6,34,0
W=LEFT+len(cols)*(CW+PAD)+PAD; H=TOP+len(rows)*(CH+28+PAD)+PAD
im=Image.new('RGB',(W,H),(24,24,32)); d=ImageDraw.Draw(im)
for j,(m,p,t) in enumerate(cols):
    d.text((LEFT+PAD+j*(CW+PAD)+4,9),t,font=F,fill=(255,230,120) if m=='contour' else (220,220,220))
for i,(n,lab) in enumerate(rows):
    o=cv2.imread(f'img/{n}.png'); y=TOP+i*(CH+28+PAD)
    for j,(m,p,t) in enumerate(cols):
        if m=='orig': r=o
        elif m=='contour':
            cands=[x for x in (cv2.imread(f'out/{n}_contour_{p}.png'),cv2.imread(f'out/{n}_tri_{p}.png')) if x is not None]
            r=max(cands,key=lambda x:ssim(o,x,channel_axis=2)) if cands else None
        else: r=cv2.imread(f'out/{n}_{m}_{p}.png')
        x=LEFT+PAD+j*(CW+PAD)
        if r is None:
            d.rectangle([x,y,x+CW,y+CH],fill=(60,60,60)); d.text((x+40,y+65),'не влезает',font=F,fill=(200,200,200)); continue
        h,w=r.shape[:2]; k=min(CW/w,CH/h); rr=cv2.resize(r,(int(w*k),int(h*k)),interpolation=cv2.INTER_AREA)
        im.paste(Image.fromarray(cv2.cvtColor(rr,cv2.COLOR_BGR2RGB)),(x+(CW-rr.shape[1])//2,y+(CH-rr.shape[0])//2))
        if m=='orig': d.text((x+2,y+CH+5),lab,font=f2,fill=(200,200,200))
        else:
            v=ssim(o,r,channel_axis=2); col=(200,200,200)
            if m=='contour':
                ref=ssim(o,cv2.imread(f'out/{n}_raster_{p}.png'),channel_axis=2)
                col=(140,255,140) if v>ref else (255,150,110)
            d.text((x+2,y+CH+5),f'сходство {v:.2f}',font=f2,fill=col)
im.save('vector-vs-raster.png')
print(im.size)
