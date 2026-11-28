"""
Sentetik veri üretici.

Kullanım (repo kök dizininden):
    python3 data/generate.py --scale small     # geliştirme için küçük veri
    python3 data/generate.py --scale full      # teslim: büyük tablolarda >= 250.000 satır

Çıktı: data/out/<tablo>.csv  (git'e eklenmez). Ardından:
    psql -U postgres -d bil372 -f data/load.sql

Yalnızca Python standart kütüphanesi kullanılır. Seed sabittir: aynı komut her
seferinde aynı veriyi üretir.
"""

import argparse
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from gen import appointments, core, labs, visits   # noqa: E402
from gen.common import COLUMNS, DEMO_PASSWORD, SCALES, Context   # noqa: E402

# Çalışma sırası önemli: her modül öncekinin ctx.shared'e bıraktığı veriyi kullanır.
MODULES = [core, appointments, visits, labs]

BIG_TABLES = ["Appointment", "Visit", "Diagnosis", "LabResult"]


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--scale", choices=SCALES, default="small")
    ap.add_argument("--seed", type=int, default=372)
    ap.add_argument("--out", type=Path, default=Path(__file__).resolve().parent / "out")
    args = ap.parse_args()

    ctx = Context(args.scale, args.seed, args.out)
    try:
        for mod in MODULES:
            t0 = time.time()
            mod.generate(ctx)
            print(f"  {mod.__name__.split('.')[-1]:<13} {time.time() - t0:6.1f} sn")
    finally:
        ctx.close()

    print(f"\nÖlçek: {args.scale} · seed: {args.seed} · çıktı: {args.out}")
    for table in COLUMNS:
        mark = ""
        if args.scale == "full" and table in BIG_TABLES and ctx.counts[table] < 250_000:
            mark = "  <-- 250.000 altında"
        print(f"  {table:<22} {ctx.counts[table]:>9,}{mark}")
    demo = ctx.shared.get("demo_users", {})
    print(f"\nDemo hesapları (şifre: {DEMO_PASSWORD}): admin@demo.test, doktor@demo.test, "
          f"hasta@demo.test  (person_id: {demo})")


if __name__ == "__main__":
    main()
