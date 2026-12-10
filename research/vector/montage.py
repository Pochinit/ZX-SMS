import os; os.chdir(os.path.dirname(os.path.abspath(__file__)))  # пути — от папки эксперимента
import cv2, numpy as np, sys
names=sys.argv[2:]; meths=sys.argv[1].split(',')
rows=[]
for n in names:
    o=cv2.imread(f'img/{n}.png'); h,w=o.shape[:2]
    cells=[o]
    for m in meths:
        for p in (1,2,4):
            r=cv2.imread(f'out/{n}_{m}_{p}.png'); cells.append(r if r is not None else np.full_like(o,128))
    cells=[cv2.copyMakeBorder(cv2.resize(c,(w,h)),2,2,2,2,cv2.BORDER_CONSTANT,value=(60,60,60)) for c in cells]
    rows.append(np.hstack(cells))
W=max(r.shape[1] for r in rows)
rows=[cv2.copyMakeBorder(r,0,0,0,W-r.shape[1],cv2.BORDER_CONSTANT,value=(60,60,60)) for r in rows]
cv2.imwrite('mont.png',np.vstack(rows))
