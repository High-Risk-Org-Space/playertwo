#!/usr/bin/env python3
"""Generates the mod's original art with no third-party assets: 16 companion skins (64x64 player layout) and the 16x16 menu icons,
plus the item-model JSON that maps custom-model-data numbers on paper to those icons.   python3 tools/assets/gen_assets.py"""
import json, math, os, struct, zlib, pathlib

RES = pathlib.Path(__file__).resolve().parents[2] / "mc-common/src/main/resources/assets"


def png(path, w, h, px):
    raw = b"".join(b"\x00" + bytes(c for p in px[y * w:(y + 1) * w] for c in p) for y in range(h))
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


# ---------------------------------------------------------------- skins
def shade(c, k):
    return tuple(max(0, min(255, int(v * k))) for v in c)


class Skin:
    def __init__(self): self.px = [(0, 0, 0, 0)] * 64 * 64
    def set(self, x, y, c): self.px[y * 64 + x] = (*c, 255)
    def rect(self, x, y, w, h, c, noise=0, seed=0):
        for j in range(h):
            for i in range(w):
                k = 1 + (((x + i) * 7919 + (y + j) * 104729 + seed) % 9 - 4) * noise
                self.set(x + i, y + j, shade(c, k))
    def box(self, u, v, w, h, d, c, noise=0.015, seed=0):
        for (fx, fy, fw, fh) in ((u + d, v, w, d), (u + d + w, v, w, d), (u, v + d, d, h), (u + d, v + d, w, h), (u + d + w, v + d, d, h), (u + 2 * d + w, v + d, w, h)):
            self.rect(fx, fy, fw, fh, c, noise, seed)


SKIN = [(255, 224, 189), (241, 194, 150), (224, 172, 105), (198, 134, 66), (141, 85, 36), (96, 62, 34)]
HAIR = [(46, 34, 26), (92, 64, 38), (168, 120, 56), (214, 178, 90), (30, 30, 36), (150, 60, 40), (120, 120, 130), (70, 50, 110)]
SHIRT = [(153, 174, 187), (92, 124, 160), (168, 84, 84), (96, 150, 104), (200, 160, 70), (120, 96, 150), (210, 210, 214), (70, 84, 96)]
PANTS = [(54, 62, 80), (70, 54, 44), (44, 70, 60), (88, 88, 96), (100, 70, 90), (60, 60, 60)]


def make_skin(n):
    r = lambda lst, salt: lst[(n * 31 + salt * 17 + (n // 3) * salt) % len(lst)]
    skin, hair, shirt, pants = r(SKIN, 1), r(HAIR, 2), r(SHIRT, 3), r(PANTS, 4)
    shoes = shade(pants, 0.6); accent = shade(shirt, 0.72)
    s = Skin()
    s.box(0, 0, 8, 8, 8, skin, seed=n)                                    # head
    s.rect(8, 0, 8, 8, hair, 0.03, n)                                      # top of the head ((16,0) is the underside)
    s.rect(0, 8, 8, 4, hair, 0.03, n); s.rect(16, 8, 8, 4, hair, 0.03, n); s.rect(24, 8, 8, 8, hair, 0.03, n)  # sides + back of head
    s.rect(8, 8, 8, 2, hair, 0.03, n)
    if n % 4 == 1: s.rect(8, 10, 1, 2, hair); s.rect(15, 10, 1, 2, hair)   # sideburns
    for ex in (9, 13): s.rect(ex, 12, 2, 1, (255, 255, 255)); s.set(ex + (1 if n % 2 else 0), 12, (40, 48, 70))  # eyes
    s.rect(11, 14, 2, 1, shade(skin, 0.72))                                # mouth
    s.box(16, 16, 8, 12, 4, shirt, seed=n)                                # torso
    s.rect(20, 26, 8, 2, accent)                                           # hem
    s.rect(20, 20, 8, 1, shade(shirt, 1.12))
    for (u, v) in ((40, 16), (32, 48)):                                    # arms: sleeve + hands
        s.box(u, v, 4, 12, 4, skin, seed=n)
        for fx, fy, fw, fh in ((u, v + 4, 4, 4), (u + 4, v + 4, 4, 4), (u + 8, v + 4, 4, 4), (u + 12, v + 4, 4, 4)): s.rect(fx, fy, fw, min(fh, 4), shirt, 0.015, n)
        s.rect(u + 4, v, 4, 4, shirt, 0.015, n)
    for (u, v) in ((0, 16), (16, 48)):                                     # legs + shoes
        s.box(u, v, 4, 12, 4, pants, seed=n)
        for fx, fy, fw, fh in ((u, v + 4 + 9, 4, 3), (u + 4, v + 4 + 9, 4, 3), (u + 8, v + 4 + 9, 4, 3), (u + 12, v + 4 + 9, 4, 3)): s.rect(fx, fy, fw, fh, shoes)
    return s.px


# ---------------------------------------------------------------- icons
OUT, MAIN, HI, ACC = (36, 48, 58), (153, 174, 187), (226, 234, 240), (222, 170, 70)


class Icon:
    def __init__(self): self.g = [[None] * 16 for _ in range(16)]
    def p(self, x, y, c):
        if 0 <= x < 16 and 0 <= y < 16: self.g[y][x] = c
    def rect(self, x, y, w, h, c=MAIN):
        for j in range(h):
            for i in range(w): self.p(x + i, y + j, c)
    def line(self, x0, y0, x1, y1, c=MAIN, t=1):
        n = max(abs(x1 - x0), abs(y1 - y0), 1)
        for i in range(n + 1):
            x = round(x0 + (x1 - x0) * i / n); y = round(y0 + (y1 - y0) * i / n)
            for a in range(t):
                for b in range(t): self.p(x + a, y + b, c)
    def disc(self, cx, cy, r, c=MAIN):
        for y in range(16):
            for x in range(16):
                if (x - cx) ** 2 + (y - cy) ** 2 <= r * r: self.p(x, y, c)
    def ring(self, cx, cy, r, c=MAIN, w=1.4):
        for y in range(16):
            for x in range(16):
                d = math.hypot(x - cx, y - cy)
                if r - w < d <= r: self.p(x, y, c)
    def poly(self, pts, c=MAIN):
        for y in range(16):
            for x in range(16):
                inside = False; j = len(pts) - 1
                for i in range(len(pts)):
                    xi, yi = pts[i]; xj, yj = pts[j]
                    if (yi > y + .5) != (yj > y + .5) and x + .5 < (xj - xi) * (y + .5 - yi) / (yj - yi) + xi: inside = not inside
                    j = i
                if inside: self.p(x, y, c)
    def pixels(self):
        out = []
        for y in range(16):
            for x in range(16):
                c = self.g[y][x]
                if c is None and any(0 <= x + dx < 16 and 0 <= y + dy < 16 and self.g[y + dy][x + dx] for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1))): c = OUT
                out.append((*c, 255) if c else (0, 0, 0, 0))
        return out


def star(cx, cy, ro, ri):
    return [(cx + (ro if i % 2 == 0 else ri) * math.sin(i * math.pi / 5), cy - (ro if i % 2 == 0 else ri) * math.cos(i * math.pi / 5)) for i in range(10)]


def icons():
    d = {}
    i = Icon(); i.poly([(2, 6), (9, 6), (9, 3), (14, 8), (9, 13), (9, 10), (2, 10)]); d["follow"] = i
    i = Icon(); i.ring(8, 8, 6.5, MAIN, 2); i.rect(5, 5, 2, 6, HI); i.rect(9, 5, 2, 6, HI); d["stay"] = i
    i = Icon(); i.poly([(8, 1.5), (14, 3.5), (13, 10), (8, 14.5), (3, 10), (2, 3.5)]); i.poly([(8, 3.5), (12, 5), (11.5, 9.5), (8, 12.5)], HI); d["guard"] = i
    i = Icon(); i.line(8, 14, 8, 7, MAIN, 1); i.poly([(8, 8), (3, 6), (2, 2), (7, 4)], HI); i.poly([(9, 7), (13, 6), (14, 2), (9, 4)], MAIN); i.rect(5, 13, 7, 2, ACC); d["farm"] = i
    i = Icon(); i.rect(2, 5, 12, 9); i.rect(3, 6, 10, 2, HI); i.rect(7, 8, 2, 4, ACC); i.line(8, 1, 8, 4, HI, 2); i.poly([(5, 3), (11, 3), (8, 6)], HI); d["get"] = i
    i = Icon(); i.rect(3, 5, 10, 9); i.rect(4, 2, 8, 4, HI); i.rect(5, 8, 6, 4, HI); i.rect(7, 9, 2, 1, ACC); d["backpack"] = i
    i = Icon(); [ (i.rect(2, y, 12, 1, HI), i.disc(kx, y, 1.6, ACC)) for y, kx in ((4, 5), (8, 10), (12, 6)) ]; d["prefs"] = i
    i = Icon(); i.rect(2, 8, 12, 6); i.rect(3, 9, 10, 2, HI); i.line(8, 7, 8, 1, ACC, 2); i.poly([(4, 4), (12, 4), (8, 0)], ACC); d["unload"] = i
    i = Icon(); i.ring(8, 8, 6.5, MAIN, 2); i.rect(7, 7, 2, 5, HI); i.rect(7, 4, 2, 2, ACC); d["status"] = i
    i = Icon(); i.disc(8, 8, 5.5); [i.rect(7, 1, 2, 3, MAIN) or i.rect(7, 12, 2, 3, MAIN) or i.rect(1, 7, 3, 2, MAIN) or i.rect(12, 7, 3, 2, MAIN)]; i.disc(8, 8, 2.2, HI); d["autonomy"] = i
    i = Icon(); i.ring(8, 8, 6, MAIN, 3); i.rect(2, 8, 12, 7, None); i.rect(2, 8, 3, 7, ACC); i.rect(11, 8, 3, 7, HI)
    for y in range(8, 16):
        for x in range(5, 11): i.g[y][x] = None
    d["loot"] = i
    i = Icon(); i.ring(8, 8, 6.5, MAIN, 2); i.line(3, 13, 13, 3, ACC, 2); d["blacklist"] = i
    i = Icon(); i.line(2, 8, 6, 12, MAIN, 2); i.line(6, 12, 14, 3, HI, 2); d["whitelist"] = i
    i = Icon(); i.poly(star(8, 8.5, 7.5, 3.2), ACC); i.poly(star(8, 8.5, 4, 1.8), HI); d["preferred"] = i
    i = Icon(); [i.rect(2 + 6 * a, 2 + 6 * b, 5, 5, MAIN) for a in (0, 1) for b in (0, 1)]; i.poly(star(11, 11, 3.6, 1.6), ACC); d["recipe_preferred"] = i
    i = Icon(); [i.rect(2 + 6 * a, 2 + 6 * b, 5, 5, MAIN) for a in (0, 1) for b in (0, 1)]; i.line(2, 14, 14, 2, ACC, 2); d["recipe_disabled"] = i
    return d


ORDER = ["follow", "stay", "guard", "farm", "get", "backpack", "prefs", "unload", "status", "autonomy", "loot", "blacklist", "whitelist", "preferred", "recipe_preferred", "recipe_disabled"]


def main():
    for n in range(16): png(RES / f"playertwo/textures/entity/companion_{n}.png", 64, 64, make_skin(n))
    ic = icons()
    overrides = []
    for k, name in enumerate(ORDER, 1):
        png(RES / f"playertwo/textures/item/icon_{name}.png", 16, 16, ic[name].pixels())
        (RES / f"playertwo/models/item").mkdir(parents=True, exist_ok=True)
        (RES / f"playertwo/models/item/icon_{name}.json").write_text(json.dumps({"parent": "item/generated", "textures": {"layer0": f"playertwo:item/icon_{name}"}}, indent=2))
        overrides.append({"predicate": {"custom_model_data": k}, "model": f"playertwo:item/icon_{name}"})
    p = RES / "minecraft/models/item/paper.json"; p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps({"parent": "item/generated", "textures": {"layer0": "minecraft:item/paper"}, "overrides": overrides}, indent=2))
    print("wrote 16 skins,", len(ORDER), "icons")


if __name__ == "__main__":
    main()
