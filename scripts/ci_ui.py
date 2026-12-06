"""Pomocník pro test v emulátoru: čte výpis UI (uiautomator dump).
  ci_ui.py texts <ui.xml>            – vypíše všechny texty
  ci_ui.py find <ui.xml> <text>      – vypíše "X Y" středu prvku, jehož text/popis obsahuje <text>
"""
import re
import sys
import xml.etree.ElementTree as ET


def nodes(path):
    try:
        root = ET.parse(path).getroot()
    except Exception:
        return []
    return list(root.iter("node"))


def label(n):
    return (n.get("text") or "").strip() or (n.get("content-desc") or "").strip()


def main():
    cmd, path = sys.argv[1], sys.argv[2]
    ns = nodes(path)
    if cmd == "texts":
        seen = []
        for n in ns:
            t = label(n)
            if t and t not in seen:
                seen.append(t)
        print(" | ".join(seen)[:1500])
    elif cmd == "find":
        want = sys.argv[3].lower()
        for n in ns:
            if want in label(n).lower():
                m = re.findall(r"\d+", n.get("bounds") or "")
                if len(m) == 4:
                    x1, y1, x2, y2 = map(int, m)
                    print((x1 + x2) // 2, (y1 + y2) // 2)
                    return
        print("")


main()
