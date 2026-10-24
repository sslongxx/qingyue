#!/usr/bin/env python3
"""
极简 zipalign：把 APK 内「未压缩(stored)」条目的数据起始位置对齐到 4 字节。

为什么自己写：Android SDK 官方的 zipalign 是 linux x86_64 原生程序，
在 aarch64 手机上无法执行（本机 aapt2/apksigner/d8 都有 aarch64 版本，
但 zipalign 没有）。

对齐方式：在条目的 local header 里插入一个合法的 extra field
(id=0xD935, size=pad, data=pad 个 0 字节)，Android 的 zip 读取器会忽略未知字段。
这与官方 zipalign 的做法一致。

用法： python3 zipalign.py <in.apk> <out.apk>
"""
import struct
import sys
import zipfile
import zlib

ALIGN = 4
PAD_ID = 0xD935

LFH = 0x04034B50
CDH = 0x02014B50
EOCD = 0x06054B50


def deflate_raw(data):
    c = zlib.compressobj(9, zlib.DEFLATED, -15)
    return c.compress(data) + c.flush()


def dos_time(info):
    t = info.date_time
    year = max(1980, t[0])
    mod_time = (t[3] << 11) | (t[4] << 5) | (t[5] // 2)
    mod_date = ((year - 1980) << 9) | (t[1] << 5) | t[2]
    return mod_time, mod_date


def padding_for(offset, base, stored):
    if not stored:
        return 0
    pad = (-(base + offset)) % ALIGN
    return pad


def main(src, dst):
    zin = zipfile.ZipFile(src, "r")
    out = open(dst, "wb")
    entries = []

    for info in zin.infolist():
        if info.filename.endswith("/"):
            continue
        raw = zin.read(info.filename)
        crc = zlib.crc32(raw) & 0xFFFFFFFF
        stored = (info.compress_type == zipfile.ZIP_STORED)
        data = raw if stored else deflate_raw(raw)
        name = info.filename.encode("utf-8")
        mod_time, mod_date = dos_time(info)
        method = 0 if stored else 8
        flags = 0  # 不使用 data descriptor，尺寸直接写在 local header

        pre_extra = 30 + len(name)
        pad = 0
        if stored:
            pad = (-(out.tell() + pre_extra)) % ALIGN
        extra = b""
        if pad:
            total = pad if pad >= 4 else pad + 4
            size = total - 4
            extra = struct.pack("<HH", PAD_ID, size) + b"\x00" * size

        local_offset = out.tell()
        out.write(struct.pack(
            "<IHHHHHIIIHH",
            LFH, 20, flags, method, mod_time, mod_date,
            crc, len(data), len(raw), len(name), len(extra)))
        out.write(name)
        out.write(extra)
        out.write(data)

        entries.append((name, method, mod_time, mod_date, crc,
                        len(data), len(raw), len(extra), local_offset,
                        info.external_attr))

    if len(entries) > 0xFFFF:
        raise SystemExit("条目数超过 ZIP 限制，超出本脚本能力范围")

    cd_offset = out.tell()
    for (name, method, mod_time, mod_date, crc, csize, usize,
         extralen, local_offset, ext_attr) in entries:
        extra = b""
        if extralen:
            size = extralen - 4
            extra = struct.pack("<HH", PAD_ID, size) + b"\x00" * size
        out.write(struct.pack(
            "<IHHHHHHIIIHHHHHII",
            CDH, 20, 20, 0, method, mod_time, mod_date,
            crc, csize, usize, len(name), len(extra), 0, 0, 0,
            ext_attr, local_offset))
        out.write(name)
        out.write(extra)
    cd_size = out.tell() - cd_offset

    out.write(struct.pack(
        "<IHHHHIIH", EOCD, 0, 0, len(entries), len(entries), cd_size, cd_offset, 0))
    out.close()
    zin.close()


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("用法: python3 zipalign.py <in.apk> <out.apk>")
    main(sys.argv[1], sys.argv[2])
