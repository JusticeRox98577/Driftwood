import os, re
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')
R=[('Package_DFN_QFN.3dshapes/QFN-64-1EP_9x9mm_P0.5mm_EP7.5x7.5mm.step','Package_DFN_QFN.3dshapes/QFN-64-1EP_9x9mm_P0.5mm_EP7.35x7.35mm.step'),
('Package_DFN_QFN.3dshapes/QFN-64-1EP_9x9mm_P0.5mm_EP7.15x7.15mm.step','Package_DFN_QFN.3dshapes/QFN-64-1EP_9x9mm_P0.5mm_EP7.35x7.35mm.step'),
('Package_SO.3dshapes/Texas_DGN0008D_VSSOP-8-1EP_3x3mm_P0.65mm_EP2x2.94mm_Mask1.57x1.89mm.step','Package_SO.3dshapes/VSSOP-8_3x3mm_P0.65mm.step'),
('Package_SO.3dshapes/Texas_R-PDSO-G8_EP2.95x4.9mm_Mask2.4x3.1mm.step','Package_SO.3dshapes/Texas_HTSOP-8-1EP_3.9x4.9mm_P1.27mm_EP2.95x4.9mm_Mask2.4x3.1mm_ThermalVias.step'),
('Inductor_SMD.3dshapes/L_Bourns_SRP1245A.step','Inductor_SMD.3dshapes/L_Bourns_SRP1050WA.step'),
('Button_Switch_SMD.3dshapes/SW_Push_1P1T_XKB_TS-1187A.step','Button_Switch_SMD.3dshapes/SW_Push_1P1T_NO_CK_KMR2.step')]
for n in ['nova-core','video-card']:
    s=open(f'{ROOT}/hw/{n}/{n}.kicad_pcb').read()
    for a,b in R:
        c=s.count(a); s=s.replace(a,b); print(n,c,a[-40:])
    open(f'{n}.kicad_pcb','w').write(s)
R2=[('Package_DFN_QFN.3dshapes/VQFN-16-1EP_3x3mm_P0.5mm_EP1.68x1.68mm.step','Package_DFN_QFN.3dshapes/QFN-16-1EP_3x3mm_P0.5mm_EP1.7x1.7mm.step'),
('Connector_USB.3dshapes/USB_C_Receptacle_HRO_TYPE-C-31-M-12.step','Connector_USB.3dshapes/USB_C_Receptacle_GCT_USB4105-xx-A_16P_TopMnt_Horizontal.step')]
for n in ['nova-core','video-card']:
    s=open(f'{n}.kicad_pcb').read()
    for a,b in R2: s=s.replace(a,b)
    open(f'{n}.kicad_pcb','w').write(s)
