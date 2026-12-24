"""Génère index.html (et la copie Android) à partir de template.html, tirages.csv et loto.csv."""
import csv
import pathlib
import re

here = pathlib.Path(__file__).parent
rows = list(csv.DictReader(open(here / "tirages.csv", encoding="utf-8")))
cols = "n1 n2 n3 n4 n5 s1 s2".split()
for r in rows:
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}", r["date"]), r
    n, s = [int(r[k]) for k in cols[:5]], [int(r[k]) for k in cols[5:]]
    assert all(1 <= x <= 50 for x in n) and len(set(n)) == 5, r
    assert all(1 <= x <= 12 for x in s) and s[0] != s[1], r
data = ";".join(r["date"].replace("-", "") + "," + ",".join(r[k] for k in cols) for r in rows)
lrows = list(csv.DictReader(open(here / "loto.csv", encoding="utf-8")))
for r in lrows:
    n = [int(r[k]) for k in cols[:5]]
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}", r["date"]), r
    assert all(1 <= x <= 49 for x in n) and len(set(n)) == 5 and 1 <= int(r["chance"]) <= 10, r
    assert r["type"] in ("", "super", "grand"), r
loto = ";".join(
    ",".join([r["date"].replace("-", ""), *(r[k] for k in cols[:5]), r["chance"]] + ([r["type"]] if r["type"] else []))
    for r in lrows
)
html = (here / "template.html").read_text(encoding="utf-8").replace("__DATA__", data).replace("__LOTO__", loto)
(here / "index.html").write_text(html, encoding="utf-8")
assets = here.parent.parent / "android/app/src/main/assets"
if assets.is_dir():
    (assets / "index.html").write_text(html, encoding="utf-8")
print(f"{len(rows)} tirages, dernier : {rows[-1]['date']}")
print(f"{len(lrows)} tirages Loto, dernier : {lrows[-1]['date']}")
