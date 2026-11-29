"""
EER diyagramını üretir (Elmasri & Navathe gösterimi).          Sahibi: Delfin

Çıktılar (docs/diagrams/):
    eer.dot     Graphviz kaynağı
    eer.png     rapora girecek görüntü
    eer.svg     ölçeklenebilir sürüm
    eer.drawio  draw.io'da açılıp elle düzenlenebilir sürüm (konumlar Graphviz'den)

Kullanım (Graphviz gerekir: `dot` komutu):
    python3 docs/diagrams/eer_build.py

Gösterim:
    dikdörtgen          varlık          çift çerçeve: zayıf varlık (SLOT)
    elips               öznitelik       altı çizili: anahtar, kesikli altı çizili: kısmi anahtar,
                                        çift çerçeve: çok değerli, kesikli çerçeve: türetilmiş
    eşkenar dörtgen     ilişki          çift çerçeve: tanımlayıcı (identifying) ilişki
    çift çizgi          tam katılım (total participation)
    (min,max)           yapısal kısıt: bir varlık örneği bu ilişkiye en az/en çok kaç kez katılır
    daire içinde "d"    ayrık (disjoint) özelleştirme; üst sınıfa çift çizgi = tam (total)
"""

import json
import subprocess
from html import escape
from pathlib import Path

HERE = Path(__file__).resolve().parent

# ---------------------------------------------------------------------------
# Model
# ---------------------------------------------------------------------------
# Öznitelik: (ad, tür) tür: "key" | "pkey" (kısmi) | "" | "multi" | "derived" | ("composite", [alt...])
ENTITIES = {
    "PERSON":      dict(attrs=[("person_id", "key"), ("tc_no", ""),
                               ("name", ("composite", ["first_name", "last_name"])),
                               ("birth_date", ""), ("age", "derived"), ("gender", ""),
                               ("phone", ""), ("email", ""), ("password_hash", "")]),
    "PATIENT":     dict(attrs=[("blood_type", "")]),
    "DOCTOR":      dict(attrs=[("diploma_no", ""), ("title", "")]),
    "ADMIN":       dict(attrs=[("admin_level", "")]),
    "INSTITUTION": dict(attrs=[("institution_id", "key"), ("name ", ""), ("type", ""),
                               ("address", ("composite", ["city", "district"]))]),
    "DEPARTMENT":  dict(attrs=[("department_id", "key"), ("name  ", "")]),
    "SLOT":        dict(weak=True, attrs=[("slot_start", "pkey"), ("slot_end", ""), ("is_available", "")]),
    "APPOINTMENT": dict(attrs=[("appointment_id", "key"), ("status", ""), ("created_at", ""),
                               ("cancelled_at", "")]),
    "VISIT":       dict(attrs=[("visit_id", "key"), ("visit_date", ""), ("complaint", ""), ("notes", "")]),
    "ICD_CODE":    dict(attrs=[("icd_code", "key"), ("name     ", "")]),
    "PRESCRIPTION": dict(attrs=[("prescription_id", "key"), ("prescription_no", ""), ("issued_at", "")]),
    "MEDICINE":    dict(attrs=[("medicine_id", "key"), ("name   ", ""), ("active_ingredient", ""), ("form", "")]),
    "LAB_TEST":    dict(attrs=[("test_id", "key"), ("name    ", ""), ("unit", ""),
                               ("ref_range", ("composite", ["ref_min", "ref_max"]))]),
    "LAB_RESULT":  dict(attrs=[("result_id", "key"), ("result_value", ""), ("result_date", "")]),
    "DATA_SHARE":  dict(attrs=[("share_id", "key"), ("scope", ""), ("granted_at", ""), ("expires_at", "")]),
}

# İlişki: ad -> dict(ends=[(varlık, (min,max), tam_katılım_mı)], attrs=[...], identifying=bool)
RELATIONSHIPS = {
    "OFFERS":        dict(ends=[("INSTITUTION", "(1,N)", True), ("DEPARTMENT", "(0,N)", False)]),
    "WORKS_IN":      dict(ends=[("DOCTOR", "(1,1)", True), ("OFFERS", "(0,N)", False)]),
    "FAMILY_DOCTOR": dict(ends=[("PATIENT", "(0,1)", False), ("DOCTOR", "(0,N)", False)]),
    "HAS_SLOT":      dict(identifying=True, ends=[("DOCTOR", "(0,N)", False), ("SLOT", "(1,1)", True)]),
    "BOOKS":         dict(ends=[("PATIENT", "(0,N)", False), ("APPOINTMENT", "(1,1)", True)]),
    "FOR_SLOT":      dict(ends=[("SLOT", "(0,N)", False), ("APPOINTMENT", "(1,1)", True)]),
    "RESULTS_IN":    dict(ends=[("APPOINTMENT", "(0,1)", False), ("VISIT", "(1,1)", True)]),
    "HELD_AT":       dict(ends=[("VISIT", "(1,1)", True), ("INSTITUTION", "(0,N)", False)]),
    "DIAGNOSIS":     dict(ends=[("VISIT", "(0,N)", False), ("ICD_CODE", "(0,N)", False)],
                          attrs=[("note", "")]),
    "WRITTEN_IN":    dict(ends=[("VISIT", "(0,N)", False), ("PRESCRIPTION", "(1,1)", True)]),
    "CONTAINS":      dict(ends=[("PRESCRIPTION", "(1,N)", True), ("MEDICINE", "(0,N)", False)],
                          attrs=[("dose", ""), ("frequency", ""), ("duration_days", "")]),
    "ORDERED_IN":    dict(ends=[("VISIT", "(0,N)", False), ("LAB_RESULT", "(1,1)", True)]),
    "OF_TEST":       dict(ends=[("LAB_TEST", "(0,N)", False), ("LAB_RESULT", "(1,1)", True)]),
    "GRANTS":        dict(ends=[("PATIENT", "(0,N)", False), ("DATA_SHARE", "(1,1)", True)]),
    "GRANTED_TO":    dict(ends=[("DOCTOR", "(0,N)", False), ("DATA_SHARE", "(1,1)", True)]),
}

# Özelleştirme: üst sınıf, ayrık mı, tam mı, tanımlayıcı öznitelik, alt sınıflar
SPECIALIZATION = dict(parent="PERSON", disjoint=True, total=True, on="role",
                      children=["PATIENT", "DOCTOR", "ADMIN"])

# Aggregation (birleştirme): DOCTOR, OFFERS ilişkisinin kendisine (kurum-poliklinik çiftine) bağlanır.
AGGREGATION = dict(name="OFFERS", members=["INSTITUTION", "OFFERS", "DEPARTMENT"])

# ---------------------------------------------------------------------------
# Graphviz
# ---------------------------------------------------------------------------
FONT = "Helvetica"
DOUBLE = "black:invis:black"


def q(s):
    return '"' + s.replace('"', '\\"') + '"'


def build_dot():
    out = ["graph EER {",
           f'  graph [layout=neato, overlap=false, sep="+14", splines=true, outputorder=edgesfirst,'
           f' fontname="{FONT}", bgcolor=white, pad=0.3];',
           f'  node [fontname="{FONT}", fontsize=11, style=filled, fillcolor=white];',
           f'  edge [fontname="{FONT}", fontsize=10, len=1.1];']
    nid = 0

    def attr_nodes(owner, attrs, prefix):
        nonlocal nid
        for name, kind in attrs:
            nid += 1
            node = f"{prefix}_a{nid}"
            label = name.strip()
            if kind == "key":
                html = f"<<u>{escape(label)}</u>>"
            elif kind == "pkey":
                html = f"<<u>{escape(label)}</u><font point-size='8'> (kısmi)</font>>"
            else:
                html = q(label)
            style = "filled"
            peri = 1
            if kind == "derived":
                style = "filled,dashed"
            if kind == "multi":
                peri = 2
            out.append(f'  {node} [shape=ellipse, label={html}, style="{style}", peripheries={peri},'
                       f' fillcolor="#f7fbff", height=0.3, width=0.6, margin="0.04,0.02"];')
            out.append(f"  {q(owner)} -- {node} [len=0.8];")
            if isinstance(kind, tuple):
                for sub in kind[1]:
                    nid += 1
                    sn = f"{prefix}_a{nid}"
                    out.append(f'  {sn} [shape=ellipse, label={q(sub)}, fillcolor="#f7fbff",'
                               f' height=0.28, width=0.5, margin="0.04,0.02"];')
                    out.append(f"  {node} -- {sn} [len=0.7];")

    for e, spec in ENTITIES.items():
        peri = 2 if spec.get("weak") else 1
        out.append(f'  {q(e)} [shape=box, peripheries={peri}, fillcolor="#e3f2ec", fontsize=12,'
                   f' label=<<b>{e}</b>>, height=0.45];')
        attr_nodes(e, spec["attrs"], e)

    for r, spec in RELATIONSHIPS.items():
        peri = 2 if spec.get("identifying") else 1
        out.append(f'  {q(r)} [shape=diamond, peripheries={peri}, fillcolor="#fff4e0", fontsize=10,'
                   f' label={q(r)}, height=0.6];')
        for ent, card, total in spec["ends"]:
            color = DOUBLE if total else "black"
            out.append(f'  {q(r)} -- {q(ent)} [color="{color}", label={q(card)}, len=1.3];')
        attr_nodes(r, spec.get("attrs", []), r)

    # Özelleştirme
    sp = SPECIALIZATION
    out.append(f'  SPEC [shape=circle, label="d", fontsize=14, width=0.35, fixedsize=true];')
    out.append(f'  {q(sp["parent"])} -- SPEC [color="{DOUBLE if sp["total"] else "black"}",'
               f' label={q("role")}, len=0.9];')
    for c in sp["children"]:
        out.append(f'  SPEC -- {q(c)} [label="⊂", len=0.9];')

    out.append("}")
    return "\n".join(out)


def run_dot(dot_text, fmt, path=None):
    args = ["neato", f"-T{fmt}"] + (["-Gdpi=150"] if fmt == "png" else [])
    res = subprocess.run(args + (["-o", str(path)] if path else []),
                         input=dot_text.encode(), capture_output=True, check=True)
    return res.stdout


# ---------------------------------------------------------------------------
# draw.io: Graphviz'in hesapladığı konumlarla aynı diyagram
# ---------------------------------------------------------------------------
def build_drawio(layout):
    height = float(layout["bb"].split(",")[3])
    cells = ['<mxCell id="0"/>', '<mxCell id="1" parent="0"/>']
    ids = {}
    for i, obj in enumerate(layout.get("objects", [])):
        name = obj["name"]
        x, y = (float(v) for v in obj["pos"].split(","))
        w, h = float(obj["width"]) * 72, float(obj["height"]) * 72
        shape = obj.get("shape", "ellipse")
        label = obj.get("label", name)
        if label.startswith("<") or label == "\\N":
            label = name if label == "\\N" else label
        peri = obj.get("peripheries", "1")
        style = "whiteSpace=wrap;html=1;fontSize=11;"
        if shape == "box":
            style += "rounded=0;fillColor=#e3f2ec;fontStyle=1;"
            if peri == "2":
                style += "shape=ext;double=1;"
        elif shape == "diamond":
            style += "rhombus;fillColor=#fff4e0;fontSize=10;"
            if peri == "2":
                style += "shape=ext;double=1;"
        elif shape == "circle":
            style += "ellipse;aspect=fixed;"
        else:
            style += "ellipse;fillColor=#f7fbff;"
            if "dashed" in obj.get("style", ""):
                style += "dashed=1;"
        cid = f"n{i}"
        ids[obj["_gvid"]] = cid
        cells.append(f'<mxCell id="{cid}" value="{escape(label)}" style="{style}" vertex="1" parent="1">'
                     f'<mxGeometry x="{x - w / 2:.1f}" y="{height - y - h / 2:.1f}" width="{w:.1f}"'
                     f' height="{h:.1f}" as="geometry"/></mxCell>')
    for j, e in enumerate(layout.get("edges", [])):
        style = "endArrow=none;html=1;fontSize=10;"
        if e.get("color") == DOUBLE:
            style += "shape=link;"
        label = e.get("label", "")
        cells.append(f'<mxCell id="e{j}" value="{escape(label)}" style="{style}" edge="1" parent="1"'
                     f' source="{ids[e["tail"]]}" target="{ids[e["head"]]}">'
                     f'<mxGeometry relative="1" as="geometry"/></mxCell>')
    return ('<mxfile host="eer_build.py"><diagram name="EER">'
            '<mxGraphModel grid="1" gridSize="10"><root>' + "".join(cells) +
            "</root></mxGraphModel></diagram></mxfile>\n")


def main():
    dot_text = build_dot()
    (HERE / "eer.dot").write_text(dot_text, encoding="utf-8")
    run_dot(dot_text, "png", HERE / "eer.png")
    run_dot(dot_text, "svg", HERE / "eer.svg")
    layout = json.loads(run_dot(dot_text, "json"))
    (HERE / "eer.drawio").write_text(build_drawio(layout), encoding="utf-8")
    print("eer.dot, eer.png, eer.svg, eer.drawio yazıldı ->", HERE)


if __name__ == "__main__":
    main()
