"""Met à jour loto.csv (Loto depuis le 6 octobre 2008, Super Loto et Grand Loto compris).

Usage : python3 maj_loto.py [draws.json data.json]   (sans argument : téléchargement)
"""
import csv
import json
import pathlib
import re
import sys
import urllib.request

REG = "https://raw.githubusercontent.com/Djice21-dev/loto-fdj/main/docs/data/draws.json"
SPEC = "https://raw.githubusercontent.com/airfilmstudio-collab/lotolabo/main/data.json"
OUT = pathlib.Path(__file__).parent / "loto.csv"


def lire(src):
    if src.startswith("https://"):
        with urllib.request.urlopen(src, timeout=60) as r:
            return json.load(r)
    return json.loads(pathlib.Path(src).read_text(encoding="utf-8"))


a, b = sys.argv[1:3] if len(sys.argv) > 2 else (REG, SPEC)
rows = {x["date"]: (sorted(x["boules"]), x["chance"], "") for x in lire(a)}
assert len(rows) >= 2851, "historique incomplet"
for x in lire(b)["FAM"]["spec"]:
    if x[0] >= "2008-10-06" and x[3] in ("super", "grand"):
        assert x[0] not in rows, f"deux tirages le {x[0]}"
        rows[x[0]] = (sorted(x[1]), x[2], x[3])
for d, (n, c, _) in rows.items():
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}", d), d
    assert len(set(n)) == 5 and all(1 <= v <= 49 for v in n) and 1 <= c <= 10, (d, n, c)
with OUT.open("w", newline="", encoding="utf-8") as f:
    w = csv.writer(f, lineterminator="\n")
    w.writerow("date n1 n2 n3 n4 n5 chance type".split())
    for d in sorted(rows):
        n, c, t = rows[d]
        w.writerow([d, *n, c, t])
print(f"{len(rows)} tirages Loto, dernier : {max(rows)}")
