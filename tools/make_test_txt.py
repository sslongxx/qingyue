#!/usr/bin/env python3
"""
生成 TXT 阅读器的测试样本（不依赖第三方库）。

会用到的四个坑各给一份：
  1. 中文自动换行、中英混排（t-utf8）；
  2. GBK 编码（t-gbk，内容与 utf8 完全相同，便于逐字节比对渲染结果）；
  3. 整份文件只有一行（t-oneline，验证"没有换行"时不会退化成 O(n²)）；
  4. 一个空格都没有的超长段落（t-nowrap）。

用法： python3 make_test_txt.py <输出目录>
"""
import os
import sys

PARA = ("这是一段用于验证自动换行的中文文字，混合 English words 和数字 1234567890，"
        "用来检查按宽度折行是否正常、标点是否不会被切开。") * 3

LONG_LINE = "超长单行：" + "".join(chr(0x4E00 + (i % 500)) for i in range(500)) + "（这一行应该被自动折成很多行）"


def build():
    lines = ["TXT 阅读测试 / 第一行", ""]
    for i in range(60):
        lines.append("第 %02d 段：%s" % (i + 1, PARA))
    lines.append(LONG_LINE)
    lines.append("最后一行 END")
    return "\n".join(lines) + "\n"


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)

    text = build()
    with open(os.path.join(out, "t-utf8.txt"), "w", encoding="utf-8") as f:
        f.write(text)
    with open(os.path.join(out, "t-gbk.txt"), "wb") as f:
        f.write(text.encode("gbk"))
    with open(os.path.join(out, "t-oneline.txt"), "w", encoding="utf-8") as f:
        f.write("A" * 600000)
    with open(os.path.join(out, "t-nowrap.txt"), "w", encoding="utf-8") as f:
        f.write("无空格段落：" + "".join(chr(0x4E00 + (i % 800)) for i in range(20000)))
    print("written to", out)


if __name__ == "__main__":
    main()
