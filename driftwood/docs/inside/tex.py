from PIL import Image, ImageFilter
import numpy as np
def a(board,L):
    im=np.asarray(Image.open(f'{board}-{L}.png').convert('RGBA')).astype(np.float32)
    return im[...,3]/255.0   # black-on-transparent -> coverage
for board in ['nova-core','video-card']:
    edge=a(board,'Edge.Cuts')
    for side in 'FB':
        cu,mask,silk=a(board,side+'.Cu'),a(board,side+'.Mask'),a(board,side+'.SilkS')
        h,w=cu.shape
        rng=np.random.default_rng(1)
        base=np.array([9,22,44],np.float32); cuc=np.array([16,40,76],np.float32)
        gold=np.array([214,178,92],np.float32); fr4=np.array([92,84,58],np.float32); white=np.array([232,238,245],np.float32)
        img=np.empty((h,w,3),np.float32); img[:]=base
        img+= (cuc-base)*cu[...,None]
        op=mask[...,None]
        bare=fr4*(1-cu[...,None])+gold*cu[...,None]
        img=img*(1-op)+bare*op
        s=(silk*(1-mask))[...,None]
        img=img*(1-s)+white*s
        img+=rng.normal(0,1.2,(h,w,1))
        out=Image.fromarray(np.clip(img,0,255).astype(np.uint8))
        if side=='B': out=out.transpose(Image.FLIP_TOP_BOTTOM)
        out.save(f'{board}-{side}.jpg',quality=86)
        print(board,side,out.size)
