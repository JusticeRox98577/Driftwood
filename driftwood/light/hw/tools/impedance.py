"""Quasi-static impedance estimates for the JLC04161H-7628 stackup (outer layer over In1).

Methods (no field solver):
  * CPWG (coplanar waveguide with bottom ground): conformal mapping, Wadell
    "Transmission Line Design Handbook" 3.4.3 / Ghione & Naldi; thickness ignored
    except via the Hammerstad effective-width correction on w.
  * Microstrip Z0: Hammerstad-Jensen with effective width for t.
  * Edge-coupled differential microstrip: Zdiff = 2*Z0*(1 - 0.48*exp(-0.96*s/h)) (IPC-2141A / Wadell
    approximation), cross-checked by the same formula's tolerance (about +/-5 %).
Solder mask is ignored (it lowers outer-layer Z by roughly 1-3 ohm).
Run: python tools/impedance.py
"""
import math

H = 0.2104      # mm, 7628 prepreg L1-L2 (JLC04161H-7628)
ER = 4.4        # 7628 prepreg
T = 0.035       # mm, 1 oz outer finished copper


def K(k):
    """Complete elliptic integral of the first kind K(k) via AGM."""
    a, b = 1.0, math.sqrt(1 - k * k)
    for _ in range(40):
        a, b = (a + b) / 2, math.sqrt(a * b)
    return math.pi / (2 * a)


def kk(k):
    return K(k) / K(math.sqrt(1 - k * k))


def w_eff(w, h=H, t=T):
    return w + (t / math.pi) * (1 + math.log(4 * math.e / math.sqrt((t / h) ** 2 + (1 / math.pi / (w / t + 1.1)) ** 2)))


def cpwg(w, s, h=H, er=ER):
    we = w + (w_eff(w) - w) / 2   # half the microstrip thickness widening (edges partly face the gaps)
    a, b = we / 2, we / 2 + s - (we - w) / 2
    k = a / b
    k1 = math.tanh(math.pi * a / (2 * h)) / math.tanh(math.pi * b / (2 * h))
    r = kk(k1) / kk(k)   # K(k1)/K(k1') / (K(k)/K(k'))
    eeff = (1 + er * r) / (1 + r)
    z0 = 60 * math.pi / math.sqrt(eeff) / (kk(k) + kk(k1))
    return z0, eeff


def microstrip(w, h=H, er=ER):
    we = w_eff(w, h)
    u = we / h
    a = 1 + math.log((u ** 4 + (u / 52) ** 2) / (u ** 4 + 0.432)) / 49 + math.log(1 + (u / 18.1) ** 3) / 18.7
    b = 0.564 * ((er - 0.9) / (er + 3)) ** 0.053
    eeff = (er + 1) / 2 + (er - 1) / 2 * (1 + 10 / u) ** (-a * b)
    f = 6 + (2 * math.pi - 6) * math.exp(-(30.666 / u) ** 0.7528)
    z0 = 60 / math.sqrt(eeff) * math.log(f / u + math.sqrt(1 + (2 / u) ** 2))
    return z0, eeff


def zdiff(w, s, h=H):
    z0, _ = microstrip(w, h)
    return 2 * z0 * (1 - 0.48 * math.exp(-0.96 * s / h)), z0


if __name__ == "__main__":
    print(f"Stackup: h={H} mm (L1-In1), er={ER}, t={T} mm")
    print("CPWG 50 ohm search (w, gap -> Z0, eeff):")
    for w in (0.25, 0.30, 0.32, 0.34, 0.35, 0.36, 0.38):
        for s in (0.15, 0.20, 0.25):
            z, e = cpwg(w, s)
            print(f"  w={w:.2f} gap={s:.2f}  Z0={z:5.1f}  eeff={e:.2f}")
    print("Microstrip (no coplanar ground) w -> Z0:")
    for w in (0.15, 0.20, 0.38, 0.40):
        print(f"  w={w:.2f}  Z0={microstrip(w)[0]:5.1f}")
    print("Edge-coupled differential (CAN) w, s -> Zdiff (Z0 single):")
    for w in (0.12, 0.15, 0.20):
        for s in (0.15, 0.20, 0.30, 0.40, 0.50):
            zd, z0 = zdiff(w, s)
            print(f"  w={w:.2f} s={s:.2f}  Zdiff={zd:5.1f}  (Z0={z0:4.1f})")
