import os; os.chdir(os.path.dirname(os.path.abspath(__file__)))  # пути — от папки эксперимента
import cv2, sys, math, numpy as np
from skimage.metrics import structural_similarity as ssim
def psnr(a,b):
    m=np.mean((a.astype(float)-b.astype(float))**2); return 10*math.log10(255**2/m) if m>0 else 99
for n in sys.argv[1:]:
    o=cv2.imread(f'img/{n}.png')
    for meth in ('raster','contour','tri'):
        row=[]
        for p in (1,2,4):
            f=f'out/{n}_{meth}_{p}.png'
            r=cv2.imread(f)
            row.append('   —    ' if r is None else f'{psnr(o,r):5.1f}/{ssim(o,r,channel_axis=2):.2f}')
        print(f'{n:16s} {meth:8s}', '  '.join(row))
