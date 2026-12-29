"""把 IEEE 公开的 MA-L 登记表转成 Wi-Fi 页查路由器厂商用的表。

用法：python -I tools/build_wifi_oui.py oui.csv app/src/main/assets/wifi_oui.tsv

登记表在 https://standards-oui.ieee.org/oui/oui.csv，一直在更新。
输出每行「6 位十六进制前缀 + 制表符 + 厂商名」，按前缀从小到大。不收的有两种，当作没登记：
没公开名字的（Private），和 IEEE 自己留着、再分成小段给别家的（只看前三个字节分不出是哪家）。
"""
import csv
import html
import re
import sys
import unicodedata

SKIP = {"private", "ieee registration authority"}


def clean(name):
    """有几家的 & 登记成了 &amp;，还原；去掉零宽、控制文字方向这类看不见的字符，连着的空白并成一个空格。"""
    # 只认带分号的：不带的会把 Smith&LTD 认成 Smith<D
    name = re.sub(r"&#?\w+;", lambda m: html.unescape(m[0]), name)
    visible = "".join(c for c in name if unicodedata.category(c) != "Cf")
    return " ".join(visible.split())


def table(rows):
    vendors = {}
    for row in rows:
        if None in row.values():
            raise SystemExit(f"这一行不完整，登记表多半没下全：{row}")
        prefix = row["Assignment"].strip().upper()
        name = clean(row["Organization Name"])
        if not re.fullmatch("[0-9A-F]{6}", prefix):
            raise SystemExit(f"前缀不对：{row}")
        # 早年有几个前缀登记给了不止一家，留第一家
        if name and name.lower() not in SKIP:
            vendors.setdefault(prefix, name)
    return sorted(vendors.items())


def main(source, target):
    with open(source, encoding="utf-8-sig", newline="") as f:
        lines = table(csv.DictReader(f))
    with open(target, "w", encoding="utf-8", newline="\n") as f:
        f.writelines(f"{prefix}\t{name}\n" for prefix, name in lines)
    print(f"{len(lines)} 个前缀")


if __name__ == "__main__":
    main(*sys.argv[1:])
