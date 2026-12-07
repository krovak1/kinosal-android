"""Kolik % plochy snímku obrazovky je „barevných“ (testovací obraz ffmpeg testsrc) – pozná černé video.
Použití: ci_img.py <snímek.png> top|full   (top = horní 40 % obrazovky)
Bez knihoven třetích stran (PNG dekódování přes zlib)."""
import struct
import sys
import zlib


def read_png(path):
    data = open(path, "rb").read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    pos, idat, w = 8, b"", 0
    while pos < len(data):
        ln, typ = struct.unpack(">I4s", data[pos:pos + 8])
        body = data[pos + 8:pos + 8 + ln]
        if typ == b"IHDR":
            w, h, depth, ctype = struct.unpack(">IIBB", body[:10])
            bpp = {6: 4, 2: 3}[ctype]
        elif typ == b"IDAT":
            idat += body
        pos += 12 + ln
    raw = zlib.decompress(idat)
    stride = w * bpp
    rows, prev = [], bytearray(stride)
    i = 0
    for _ in range(h):
        f = raw[i]; i += 1
        cur = bytearray(raw[i:i + stride]); i += stride
        for x in range(stride):
            a = cur[x - bpp] if x >= bpp else 0
            b = prev[x]
            c = prev[x - bpp] if x >= bpp else 0
            if f == 1: cur[x] = (cur[x] + a) & 255
            elif f == 2: cur[x] = (cur[x] + b) & 255
            elif f == 3: cur[x] = (cur[x] + (a + b) // 2) & 255
            elif f == 4:
                p = a + b - c; pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                cur[x] = (cur[x] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append(cur); prev = cur
    return w, h, bpp, rows


def main():
    w, h, bpp, rows = read_png(sys.argv[1])
    y1 = int(h * 0.4) if sys.argv[2] == "top" else h
    tot = col = 0
    for y in range(0, y1, 4):
        r = rows[y]
        for x in range(0, w, 4):
            o = x * bpp
            R, G, B = r[o], r[o + 1], r[o + 2]
            tot += 1
            if max(R, G, B) - min(R, G, B) > 60:
                col += 1
    print(round(100.0 * col / max(1, tot)))


main()
