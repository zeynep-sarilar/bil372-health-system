"""
İlişkisel şema diyagramını (v3) doğrudan veritabanı kataloğundan üretir.   Sahibi: Delfin

Diyagram elle çizilmediği için şemayla her zaman tutarlıdır: 00_schema.sql değişince
yeniden çalıştırmak yeterli.

Kullanım (db/setup.sql ile kurulmuş bir veritabanı ve Graphviz `dot` gerekir):
    python3 docs/diagrams/relational_build.py            # varsayılan: psql -d bil372
    PGDATABASE=bil372 PGUSER=postgres python3 docs/diagrams/relational_build.py

Çıktılar: relational_schema_v3.dot / .png / .svg
Gösterim: altı çizili = birincil anahtar, (FK) = yabancı anahtar, ok FK'den başvurulan tabloya,
          * = NOT NULL, [U] = UNIQUE.
"""

import os
import subprocess
from html import escape
from pathlib import Path

HERE = Path(__file__).resolve().parent

# Tablolar modüllere göre renklendirilir (görev dağılımıyla aynı).
MODULES = {
    "#e8f0fe": ["person", "patient", "doctor", "admin", "institution", "department",
                "institutiondepartment", "doctorschedule", "appointment"],
    "#e3f2ec": ["visit", "diagnosis", "medicine", "prescription", "prescriptionitem"],
    "#fff4e0": ["labtest", "labresult", "datashare"],
}
NAMES = {"person": "Person", "patient": "Patient", "doctor": "Doctor", "admin": "Admin",
         "institution": "Institution", "department": "Department",
         "institutiondepartment": "InstitutionDepartment", "doctorschedule": "DoctorSchedule",
         "appointment": "Appointment", "visit": "Visit", "diagnosis": "Diagnosis",
         "medicine": "Medicine", "prescription": "Prescription",
         "prescriptionitem": "PrescriptionItem", "labtest": "LabTest", "labresult": "LabResult",
         "datashare": "DataShare"}


def psql(sql):
    db = os.environ.get("PGDATABASE", "bil372")
    out = subprocess.run(["psql", "-d", db, "-tA", "-F", "|", "-c", sql],
                         capture_output=True, text=True, check=True).stdout
    return [line.split("|") for line in out.strip().splitlines() if line]


def main():
    cols = psql("""
        SELECT table_name, column_name, data_type, is_nullable, ordinal_position
          FROM information_schema.columns WHERE table_schema = 'public'
           AND table_name IN (SELECT tablename FROM pg_tables WHERE schemaname = 'public')
         ORDER BY table_name, ordinal_position""")
    pk = {(t, c) for t, c in psql("""
        SELECT tc.table_name, k.column_name FROM information_schema.table_constraints tc
          JOIN information_schema.key_column_usage k USING (constraint_schema, constraint_name)
         WHERE tc.constraint_type = 'PRIMARY KEY' AND tc.table_schema = 'public'""")}
    uq = {(t, c) for t, c in psql("""
        SELECT tc.table_name, k.column_name FROM information_schema.table_constraints tc
          JOIN information_schema.key_column_usage k USING (constraint_schema, constraint_name)
         WHERE tc.constraint_type = 'UNIQUE' AND tc.table_schema = 'public'
           AND (SELECT count(*) FROM information_schema.key_column_usage k2
                 WHERE k2.constraint_name = tc.constraint_name) = 1""")}
    # FK: (tablo, sütunlar, hedef tablo, ON DELETE kuralı)
    fks = psql("""
        SELECT c.conrelid::regclass::text, string_agg(a.attname, ',' ORDER BY k.ord),
               c.confrelid::regclass::text, c.confdeltype
          FROM pg_constraint c
          CROSS JOIN LATERAL unnest(c.conkey) WITH ORDINALITY AS k(attnum, ord)
          JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.attnum
         WHERE c.contype = 'f'
         GROUP BY c.oid, c.conrelid, c.confrelid, c.confdeltype""")
    fk_cols = {(t.lower(), c) for t, cs, _, _ in fks for c in cs.split(",")}
    rules = {"a": "", "r": "RESTRICT", "c": "CASCADE", "n": "SET NULL", "d": "SET DEFAULT"}

    color = {t: col for col, ts in MODULES.items() for t in ts}
    tables = {}
    for t, c, typ, nullable, _ in cols:
        tables.setdefault(t, []).append((c, typ, nullable == "NO"))

    out = ['digraph R {',
           '  graph [rankdir=LR, splines=true, nodesep=0.35, ranksep=0.9, fontname="Helvetica",'
           ' label="BIL372 ilişkisel şema v3 (00_schema.sql\'den üretildi)", labelloc=t, fontsize=16];',
           '  node [shape=plain, fontname="Helvetica", fontsize=10];',
           '  edge [fontname="Helvetica", fontsize=8, color="#555555", arrowsize=0.7];']
    for t, columns in tables.items():
        rows = [f'<tr><td bgcolor="{color.get(t, "#eeeeee")}" colspan="2"><b>{NAMES.get(t, t)}</b></td></tr>']
        for c, typ, notnull in columns:
            name = escape(c)
            if (t, c) in pk:
                name = f"<u>{name}</u>"
            marks = []
            if (t, c) in fk_cols:
                marks.append("FK")
            if (t, c) in uq:
                marks.append("U")
            mark = f'<font color="#666666"> ({",".join(marks)})</font>' if marks else ""
            typ = typ.replace("character varying", "varchar").replace("timestamp without time zone", "timestamp")
            rows.append(f'<tr><td align="left" port="{c}">{name}{"*" if notnull and (t, c) not in pk else ""}'
                        f'{mark}</td>'
                        f'<td align="left"><font color="#888888">{escape(typ)}</font></td></tr>')
        out.append(f'  {t} [label=<<table border="0" cellborder="1" cellspacing="0" cellpadding="3">'
                   + "".join(rows) + "</table>>];")
    for t, cs, target, deltype in fks:
        first = cs.split(",")[0]
        lbl = rules.get(deltype, "")
        out.append(f'  {t.lower()}:{first} -> {target.lower()} [label="{lbl}"];')
    out.append("}")
    dot = "\n".join(out)
    (HERE / "relational_schema_v3.dot").write_text(dot, encoding="utf-8")
    for fmt in ("png", "svg"):
        subprocess.run(["dot", f"-T{fmt}", "-Gdpi=140", "-o", str(HERE / f"relational_schema_v3.{fmt}")],
                       input=dot.encode(), check=True)
    print("relational_schema_v3.dot/.png/.svg yazıldı ->", HERE)


if __name__ == "__main__":
    main()
