"""
Veri yükleme ölçümleri (rapor: docs/report/05_veri_yukleme.md, Bölüm 5.x.6).

Kullanım (repo kök dizininden, veri önceden üretilmiş olmalı):
    python3 data/generate.py --scale full
    python3 db/perf/load_benchmark.py                  # tüm ölçümler (~3 dakika)
    python3 db/perf/load_benchmark.py --skip-autocommit # en yavaş deneyi atla (~1,5 dakika)
    python3 db/perf/load_benchmark.py --repeat 5        # A/B senaryolarını 5 kez tekrarla

Bağlantı: psql'in standart ortam değişkenleri kullanılır (PGUSER, PGHOST, PGPORT,
PGPASSWORD). Örneğin `-U postgres` ile bağlanıyorsanız: PGUSER=postgres python3 ...
(Windows PowerShell: $env:PGUSER="postgres"; python db/perf/load_benchmark.py)

Ne yapar:
  1. Geçici bir veritabanı (varsayılan: bil372_bench) oluşturur. Asıl veritabanınıza
     (bil372) DOKUNMAZ. Bitince geçici veritabanını siler.
  2. Senaryo A: db/setup.sql (indeksler önce) + data/load.sql. Adım adım süreler.
  3. Senaryo B: 00_schema + 01_triggers, data/load.sql, SONRA 02_indexes (+ 03_views, 04_roles).
     A ve B dönüşümlü olarak --repeat kez çalışır; ortanca ve en düşük–en yüksek aralığı
     raporlanır. Tek ölçüm yanıltıcıdır: disk hızı (özellikle WSL'de) turdan tura değişir.
  4. Aynı N Appointment satırını, aynı yapıdaki boş bir tabloya dört yöntemle yükler:
     \\copy, çok satırlı INSERT (1000'lik gruplar), satır satır INSERT (tek transaction),
     satır satır INSERT (her satır ayrı transaction / autocommit).
  Sonuçlar ekrana ve db/perf/load_benchmark.out.txt dosyasına yazılır.

Yalnızca Python standart kütüphanesi kullanılır.
"""

import argparse
import csv
import platform
import re
import statistics
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT_FILE = Path(__file__).resolve().parent / "load_benchmark.out.txt"
DATA_DIR = ROOT / "data" / "out"


def psql(db, *args, check=True):
    """psql'i repo kökünde çalıştırır (load.sql'deki 'data/out/...' yolları oradan çözülür)."""
    cmd = ["psql", "-X", "-d", db, "-v", "ON_ERROR_STOP=1", *args]
    res = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, encoding="utf-8")
    if check and res.returncode != 0:
        sys.exit(f"psql hatası ({' '.join(args)}):\n{res.stderr}")
    return res


def scalar(db, sql):
    return psql(db, "-Atc", sql).stdout.strip()


def recreate_db(db):
    psql("postgres", "-qc", f"DROP DATABASE IF EXISTS {db}")
    psql("postgres", "-qc", f"CREATE DATABASE {db}")


def run_file_timed(db, path):
    """Dosyayı \\timing açıkken çalıştırır; [(komut, ms), ...] döndürür.
    psql her komuttan sonra önce sonucu ('COPY 60405'), sonra 'Time: ... ms' yazar."""
    out = psql(db, "-c", "\\timing on", "-f", str(path)).stdout
    steps, last = [], None
    for line in out.splitlines():
        m = re.match(r"Time: ([0-9.]+) ms", line)
        if m:
            steps.append((last or "?", float(m.group(1))))
            last = None
        elif line.strip():
            last = line.strip()
    return steps


def load_steps(db):
    """data/load.sql adımlarını tablo adlarıyla eşleştirir."""
    tables = re.findall(r"^\\copy (\w+)", (ROOT / "data/load.sql").read_text(encoding="utf-8"), re.M)
    steps = run_file_timed(db, ROOT / "data/load.sql")
    copies = [(c, ms) for c, ms in steps if c.startswith("COPY")]
    result = {}
    for table, (cmd, ms) in zip(tables, copies):
        result[f"\\copy {table} ({int(cmd.split()[1]):,} satır)".replace(",", ".")] = ms
    result["COMMIT"] = sum(ms for c, ms in steps if c == "COMMIT")
    result["ANALYZE"] = sum(ms for c, ms in steps if c == "ANALYZE")
    # setval sonucu tablo olarak yazılır; zamandan önceki son satır "(1 row)" olur.
    result["setval (12 sayaç)"] = sum(ms for c, ms in steps if c == "(1 row)")
    return result


def scenario(db, indexes_first):
    recreate_db(db)
    if indexes_first:
        psql(db, "-q", "-f", "db/setup.sql")
        steps = load_steps(db)
        after = 0.0
    else:
        psql(db, "-q", "-f", "db/00_schema.sql")
        psql(db, "-q", "-f", "db/01_triggers.sql")
        steps = load_steps(db)
        after = sum(ms for _, ms in run_file_timed(db, ROOT / "db/02_indexes.sql"))
        # setup.sql'deki kalan dosyalar: iki senaryo da aynı kurulumla bitsin.
        for f in ("db/03_views.sql", "db/04_roles.sql"):
            if (ROOT / f).exists():
                psql(db, "-q", "-f", f)
    return steps, after


def insert_benchmark(db, n, skip_autocommit, tmp):
    rows = []
    with open(DATA_DIR / "appointment.csv", encoding="utf-8", newline="") as f:
        reader = csv.reader(f)
        header = next(reader)
        for _, r in zip(range(n), reader):
            rows.append(r)
    sample = tmp / "sample.csv"
    with open(sample, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)

    def lit(v, i):
        if v == "":
            return "NULL"
        return v if i < 3 else "'" + v.replace("'", "''") + "'"   # ilk 3 sütun sayı

    vals = ["(" + ",".join(lit(v, i) for i, v in enumerate(r)) + ")" for r in rows]
    ins = f"INSERT INTO appt_bench ({', '.join(header)}) VALUES "
    files = {
        "\\copy": f"\\copy appt_bench FROM '{sample.as_posix()}' WITH (FORMAT csv, HEADER true)\n",
        "Çok satırlı INSERT (1000'lik gruplar, tek transaction)":
            "BEGIN;\n" + "".join(ins + ",\n".join(vals[i:i + 1000]) + ";\n"
                                 for i in range(0, len(vals), 1000)) + "COMMIT;\n",
        "Satır satır INSERT, tek transaction":
            "BEGIN;\n" + "".join(ins + v + ";\n" for v in vals) + "COMMIT;\n",
    }
    if not skip_autocommit:
        files["Satır satır INSERT, her satır ayrı transaction"] = "".join(ins + v + ";\n" for v in vals)

    # Aynı sütunlar, PK ve indeksler (FK'ler kopyalanmaz; tüm yöntemler için aynı koşul).
    psql(db, "-qc", "DROP TABLE IF EXISTS appt_bench; CREATE TABLE appt_bench (LIKE Appointment INCLUDING ALL)")
    results = {}
    for name, sql in files.items():
        path = tmp / f"bench_{len(results)}.sql"
        path.write_text(sql, encoding="utf-8")
        psql(db, "-qc", "TRUNCATE appt_bench")
        t0 = time.perf_counter()
        psql(db, "-q", "-f", str(path))
        results[name] = time.perf_counter() - t0
        got = int(scalar(db, "SELECT count(*) FROM appt_bench"))
        if got != len(rows):
            sys.exit(f"{name}: {len(rows)} satır bekleniyordu, {got} yüklendi")
    return len(rows), results


def fmt_s(ms):
    return f"{ms / 1000:.2f} sn".replace(".", ",")


def median_steps(runs):
    """Her adımın çalıştırmalar arasındaki ortanca değeri."""
    return {step: statistics.median(r[step] for r in runs) for step in runs[0]}


def spread(values):
    """Ortanca ve (en düşük–en yüksek) aralığı; gürültünün raporda görünmesi için."""
    return f"{fmt_s(statistics.median(values))} ({fmt_s(min(values))} – {fmt_s(max(values))})"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--db", default="bil372_bench", help="geçici veritabanı adı (silinip yeniden oluşturulur)")
    ap.add_argument("--rows", type=int, default=20_000, help="INSERT karşılaştırması için satır sayısı")
    ap.add_argument("--skip-autocommit", action="store_true", help="en yavaş yöntemi atla")
    ap.add_argument("--repeat", type=int, default=3, help="A/B senaryolarının tekrar sayısı (ortanca raporlanır)")
    ap.add_argument("--keep", action="store_true", help="bitince geçici veritabanını silme")
    args = ap.parse_args()

    if args.db == "bil372":
        sys.exit("Asıl veritabanı kullanılamaz; --db için başka bir ad verin.")
    if not (DATA_DIR / "appointment.csv").exists():
        sys.exit("data/out/ boş. Önce: python3 data/generate.py --scale full")

    lines = []

    def out(s=""):
        print(s)
        lines.append(s)

    version = scalar("postgres", "SHOW server_version")
    out("# Veri yükleme ölçümleri")
    out(f"Tarih: {time.strftime('%Y-%m-%d %H:%M')} · PostgreSQL {version} · "
        f"Python {platform.python_version()} · {platform.system()} {platform.release()}")
    out()

    try:
        # A ve B dönüşümlü çalışır (A, B, A, B, ...): disk hızındaki dalgalanma iki
        # senaryoyu eşit etkilesin. Raporlanan değer ortancadır.
        a_runs, b_runs, b_index_runs = [], [], []
        for i in range(args.repeat):
            print(f"Tur {i + 1}/{args.repeat}: senaryo A (indeksler önce)...", file=sys.stderr)
            a_runs.append(scenario(args.db, indexes_first=True)[0])
            print(f"Tur {i + 1}/{args.repeat}: senaryo B (indeksler sonra)...", file=sys.stderr)
            steps, after = scenario(args.db, indexes_first=False)
            b_runs.append(steps)
            b_index_runs.append(after)
        a_steps, b_steps = median_steps(a_runs), median_steps(b_runs)
        # B'nin son turundaki veritabanı da aynı veriyi içerir (sayım ve boyut için).
        size = scalar(args.db, f"SELECT pg_size_pretty(pg_database_size('{args.db}'))")
        counts = psql(args.db, "-Atc",
                      "SELECT relname, n_live_tup FROM pg_stat_user_tables ORDER BY n_live_tup DESC").stdout

        out("## Satır sayıları")
        out("| Tablo | Satır |")
        out("|---|---:|")
        for line in counts.strip().splitlines():
            name, n = line.split("|")
            if not name.startswith("appt_bench"):
                out(f"| {name} | {int(n):,} |".replace(",", "."))
        out(f"\nVeritabanı boyutu: {size}")
        out()

        out(f"## Yükleme adımları (Senaryo A: setup.sql sırası, indeksler önce; {args.repeat} turun ortancası)")
        out("| Adım | Süre (en düşük – en yüksek) |")
        out("|---|---:|")
        for step, ms in a_steps.items():
            if ms >= 5 or step in ("COMMIT", "ANALYZE"):
                out(f"| {step} | {spread([r[step] for r in a_runs])} |")
        a_totals = [sum(r.values()) for r in a_runs]
        out(f"| **Toplam** | **{spread(a_totals)}** |")
        out()

        b_totals = [sum(r.values()) + idx for r, idx in zip(b_runs, b_index_runs)]
        out(f"## İndeksler önce mi sonra mı? ({args.repeat} turun ortancası)")
        out("| Senaryo | Yükleme | 02_indexes.sql | Toplam (en düşük – en yüksek) |")
        out("|---|---:|---:|---:|")
        out(f"| A: indeksler önce | {fmt_s(statistics.median(a_totals))} | — | {spread(a_totals)} |")
        out(f"| B: indeksler sonra | {fmt_s(statistics.median(sum(r.values()) for r in b_runs))} | "
            f"{fmt_s(statistics.median(b_index_runs))} | {spread(b_totals)} |")
        out()
        out("Tablo bazında (A → B, ortanca):")
        for step in a_steps:
            if step.startswith("\\copy") and a_steps[step] >= 100:
                out(f"- {step}: {spread([r[step] for r in a_runs])} → {spread([r[step] for r in b_runs])}")
        out()

        print("COPY / INSERT karşılaştırması çalışıyor...", file=sys.stderr)
        with tempfile.TemporaryDirectory() as tmp:
            n, res = insert_benchmark(args.db, args.rows, args.skip_autocommit, Path(tmp))
        base = res["\\copy"]
        out(f"## COPY ile INSERT ({n:,} Appointment satırı)".replace(",", "."))
        out("| Yöntem | Süre | \\copy'ye göre |")
        out("|---|---:|---:|")
        for name, sec in res.items():
            r = sec / base
            # 10'un altında bir ondalık göster (1,5× "~2×" ya da "~1×" diye yuvarlanmasın).
            ratio = f"{r:.1f}".replace(".", ",") if r < 10 else f"{r:,.0f}".replace(",", ".")
            out(f"| {name} | {fmt_s(sec * 1000)} | ~{ratio}× |")
    finally:
        if not args.keep:
            psql("postgres", "-qc", f"DROP DATABASE IF EXISTS {args.db}", check=False)

    OUT_FILE.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"\nSonuçlar: {OUT_FILE.relative_to(ROOT)}", file=sys.stderr)


if __name__ == "__main__":
    main()
