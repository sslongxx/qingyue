#!/usr/bin/env python3
"""
从一张方形图标原图生成 Android 自适应图标的前景位图（纯 Python，无第三方库）。

原图要求：正方形、中间是「蓝圆 + 白色文档 + 眼睛」的图标、四周有留白。
生成物：
  res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher_foreground.png
        （自适应图标前景：108dp 画布，图案居中占 80%，四周透明；启动器按遮罩裁切）
  res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.png
        （v2.8.0 起补的旧式图标：整张缩到 48~96px，四角按圆角遮罩切透明。
          设备侧其实用不到 —— minSdk 26 起都走 anydpi-v26 的自适应图标；
          但 MT 管理器这类"自己解析资源、不管版本限定符"的工具，没有位图就只显示机器人。

用法： python3 tools/make_launcher_icon.py <原图.png>

为什么不用现成图片库：这个工程刻意保持"构建不依赖第三方包"，图标只在换图时跑一次。
"""
import math
import os
import struct
import sys
import zlib

# 图案在 108dp 画布上的占比：80% 时蓝色圆盘约占可视圆（72dp）的 82%，
# 外面留一圈卡片底色。调大 = 图标更满，调小 = 留白更多。
CONTENT_RATIO = 0.80

# 旧式（API 25 及更早 / 第三方工具）图标尺寸。设备侧 minSdk 26 用不到，
# 但文件管理器、应用市场预览这类工具会找不带 -v26 的位图。
# 只做 3 档：5 档加起来 57 KB，会把 APK 顶到 300 KB 以上（硬约束）。
# 缺 144/192 时工具会拿 96px 放大，列表里的小图标足够；真机用的是自适应图标，不受影响。
LEGACY_DENSITIES = [
    ("mdpi", 48),
    ("hdpi", 72),
    ("xhdpi", 96),
]

# 原图是 859px 的圆角方形，圆角半径约 190/859 ≈ 0.22；旧式图标按同样比例切透明角。
LEGACY_CORNER = 0.22

DENSITIES = [
    ("mdpi", 108),
    ("hdpi", 162),
    ("xhdpi", 216),
    ("xxhdpi", 324),
    ("xxxhdpi", 432),
]


# ---------------------------------------------------------------- PNG 读写

def read_png(path):
    d = open(path, "rb").read()
    if d[:8] != b"\x89PNG\r\n\x1a\n":
        raise SystemExit("不是 PNG 文件: " + path)
    pos = 8
    idat = b""
    pal = trns = None
    w = h = bd = ct = None
    while pos < len(d):
        ln = struct.unpack(">I", d[pos:pos + 4])[0]
        typ = d[pos + 4:pos + 8]
        data = d[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            w, h, bd, ct, _comp, _filt, inter = struct.unpack(">IIBBBBB", data)
            if inter:
                raise SystemExit("不支持隔行扫描 PNG")
        elif typ == b"IDAT":
            idat += data
        elif typ == b"PLTE":
            pal = data
        elif typ == b"tRNS":
            trns = data
        elif typ == b"IEND":
            break
    if bd != 8:
        raise SystemExit("只支持 8 位色深，当前 %d" % bd)
    ch = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[ct]
    bpp = ch
    stride = w * ch
    raw = zlib.decompress(idat)
    out = bytearray(w * h * bpp)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        ft = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if ft == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 255
        elif ft == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 255
        elif ft == 3:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 255
        elif ft == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                pa = abs(b - c)
                pb = abs(a - c)
                pc = abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        prev = line
        out[y * w * bpp:(y + 1) * w * bpp] = line
    return w, h, ct, bytes(out), pal, trns, ch


def to_rgba(w, h, ct, px, pal, trns, ch):
    n = w * h
    if ct == 6:
        return px
    if ct == 2:
        o = bytearray(n * 4)
        for i in range(n):
            o[i * 4:i * 4 + 3] = px[i * 3:i * 3 + 3]
            o[i * 4 + 3] = 255
        return bytes(o)
    if ct == 0:
        o = bytearray(n * 4)
        for i in range(n):
            v = px[i]
            o[i * 4] = o[i * 4 + 1] = o[i * 4 + 2] = v
            o[i * 4 + 3] = 255
        return bytes(o)
    if ct == 3:
        o = bytearray(n * 4)
        for i in range(n):
            idx = px[i] * 3
            o[i * 4:i * 4 + 3] = pal[idx:idx + 3]
            o[i * 4 + 3] = trns[i] if trns and i < len(trns) else 255
        return bytes(o)
    raise SystemExit("不支持的 PNG 颜色类型 %d" % ct)


def write_png(path, w, h, rgba):
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw += rgba[y * stride:(y + 1) * stride]

    def chunk(t, data):
        return (struct.pack(">I", len(data)) + t + data +
                struct.pack(">I", zlib.crc32(t + data) & 0xFFFFFFFF))

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    png += chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)


# ---------------------------------------------------------------- 缩放与合成

def box_scale(src, sw, sh, dw, dh):
    """面积平均缩小（比最近邻干净得多，纯 Python 也够快）。"""
    out = bytearray(dw * dh * 4)
    for y in range(dh):
        y0 = y * sh / dh
        y1 = (y + 1) * sh / dh
        iy0 = int(y0)
        iy1 = max(iy0 + 1, math.ceil(y1))
        for x in range(dw):
            x0 = x * sw / dw
            x1 = (x + 1) * sw / dw
            ix0 = int(x0)
            ix1 = max(ix0 + 1, math.ceil(x1))
            r = g = b = a = n = 0
            for yy in range(iy0, min(iy1, sh)):
                base = yy * sw * 4
                for xx in range(ix0, min(ix1, sw)):
                    i = base + xx * 4
                    r += src[i]
                    g += src[i + 1]
                    b += src[i + 2]
                    a += src[i + 3]
                    n += 1
            o = (y * dw + x) * 4
            out[o] = r // n
            out[o + 1] = g // n
            out[o + 2] = b // n
            out[o + 3] = a // n
    return out


def compose_canvas(sw, sh, rgba, canvas):
    """把原图按 CONTENT_RATIO 居中放到透明画布上。"""
    size = int(round(canvas * CONTENT_RATIO))
    scaled = box_scale(rgba, sw, sh, size, size)
    out = bytearray(canvas * canvas * 4)
    off = (canvas - size) // 2
    for y in range(size):
        src = y * size * 4
        dst = ((y + off) * canvas + off) * 4
        out[dst:dst + size * 4] = scaled[src:src + size * 4]
    return out


def compose_legacy(sw, sh, rgba, size):
    """整张原图缩到 size，四角按圆角矩形切透明（启动器不会替旧图标加遮罩）。"""
    scaled = box_scale(rgba, sw, sh, size, size)
    r = size * LEGACY_CORNER
    # 逐像素判断是否在圆角矩形内：角上四个 r×r 区域按到圆心距离裁剪
    for y in range(size):
        for x in range(size):
            cx = min(max(x + 0.5, r), size - r)
            cy = min(max(y + 0.5, r), size - r)
            dx = x + 0.5 - cx
            dy = y + 0.5 - cy
            if dx * dx + dy * dy > r * r:
                scaled[(y * size + x) * 4 + 3] = 0
    return scaled


# ---------------------------------------------------------------- 预览

def masked_preview(rgba, size, shape, bg=(242, 247, 254)):
    """把 108dp 画布按启动器遮罩（circle/squircle）画出来，仅供肉眼检查。"""
    out = bytearray(size * size * 4)
    c = (size - 1) / 2.0
    r = size * 72.0 / 108.0 / 2.0
    for y in range(size):
        for x in range(size):
            if shape == "circle":
                d = math.hypot(x - c, y - c)
                a = 1.0 if d <= r - 0.5 else (0.0 if d >= r + 0.5 else (r + 0.5 - d))
            else:
                # 超椭圆（squircle）：|x|^n + |y|^n = r^n，n=4 接近启动器观感
                nx = abs(x - c) / r
                ny = abs(y - c) / r
                v = nx ** 4 + ny ** 4
                a = 1.0 if v <= 0.94 else (0.0 if v >= 1.06 else (1.06 - v) / 0.12)
            i = (y * size + x) * 4
            fa = a * (rgba[i + 3] / 255.0)
            out[i] = int(rgba[i] * fa + bg[0] * (1 - fa))
            out[i + 1] = int(rgba[i + 1] * fa + bg[1] * (1 - fa))
            out[i + 2] = int(rgba[i + 2] * fa + bg[2] * (1 - fa))
            out[i + 3] = 255
    return out


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(1)
    src_path = sys.argv[1]
    here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

    w, h, ct, px, pal, trns, ch = read_png(src_path)
    if w != h:
        raise SystemExit("原图必须是正方形，现在是 %dx%d" % (w, h))
    rgba = to_rgba(w, h, ct, px, pal, trns, ch)

    for name, size in DENSITIES:
        d = os.path.join(here, "res", "mipmap-" + name)
        os.makedirs(d, exist_ok=True)
        out = compose_canvas(w, h, rgba, size)
        path = os.path.join(d, "ic_launcher_foreground.png")
        write_png(path, size, size, out)
        print("wrote", path, "%dx%d" % (size, size))

    # 旧式图标：给"不看版本限定符"的工具（MT 管理器等）兜底。
    # 只写 ic_launcher.png；圆形图标在 minSdk 26 起都走 anydpi-v26 的 XML，不需要位图。
    for name, size in LEGACY_DENSITIES:
        d = os.path.join(here, "res", "mipmap-" + name)
        os.makedirs(d, exist_ok=True)
        out = compose_legacy(w, h, rgba, size)
        path = os.path.join(d, "ic_launcher.png")
        write_png(path, size, size, out)
        print("wrote", path, "%dx%d %.1f KB" % (size, size, os.path.getsize(path) / 1024.0))

    # 预览图放 docs/，方便在电脑上直接看效果
    docs = os.path.join(here, "docs")
    os.makedirs(docs, exist_ok=True)
    big = compose_canvas(w, h, rgba, 432)
    write_png(os.path.join(docs, "icon-adaptive-circle.png"), 432, 432,
              masked_preview(big, 432, "circle"))
    write_png(os.path.join(docs, "icon-adaptive-squircle.png"), 432, 432,
              masked_preview(big, 432, "squircle"))
    print("wrote previews to", docs)


if __name__ == "__main__":
    main()
