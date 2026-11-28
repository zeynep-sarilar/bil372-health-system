"""
Çekirdek veri üreticisi: kişiler, kurumlar, poliklinikler.

Üretilen tablolar (bağımlılık sırasıyla):
    Department, Institution, InstitutionDepartment, Person, Doctor, Patient, Admin

Diğer üreticiler (appointments, visits, labs) buradaki ID'lere dayanır; bu yüzden
ilk çalışan modül budur. Sonuçlar hem CSV olarak `ctx.out_dir` altına yazılır hem de
sonraki modüller için `ctx` üzerine konur (bkz. generate() sonundaki "ctx çıktıları").

Kurallar:
  - Sabit seed: aynı ctx.rng tohumu -> birebir aynı veri.
  - ID'ler CSV'de açıkça yazılır; load.sql COPY sonrası setval() ile sayaçları günceller.
  - Her Person tam olarak bir alt tabloya düşer ve role ile uyumludur
    (disjoint + total özelleştirme; 01_triggers.sql bunu denetler).
  - Gerçek kişisel veri yok: TC no '99' ile başlar ve bilerek GEÇERSİZ checksum'lıdır,
    e-postalar @ornek.test, telefonlar 0555 ile başlar.

Tek başına çalıştırma (Delfin'in generate.py çatısı gelene kadar):
    python3 data/gen/core.py --scale small --out data/out
"""

import csv
import os
import random
from datetime import date, timedelta
from types import SimpleNamespace

# Doğum tarihleri bu güne göre hesaplanır (sabit, böylece çıktı her gün aynı kalır).
REF_DATE = date(2026, 11, 28)

# Şifre hash formatı Delfin'le (giriş kodu) netleşince değişecek; herkes aynı demo şifresi.
PLACEHOLDER_PASSWORD_HASH = "PLACEHOLDER_HASH_1234"

SCALES = {
    #                hastane ASM  hastane başına poliklinik  doktor  hasta   admin
    "small": dict(hospitals=3,  asms=1, depts_per_hospital=(5, 5),   doctors=20,  patients=500,   admins=2),
    "full":  dict(hospitals=16, asms=4, depts_per_hospital=(8, 14),  doctors=400, patients=50_000, admins=5),
}

FAMILY_MEDICINE = "Aile Hekimliği"
INTERNAL_MEDICINE = "Dahiliye"

# (poliklinik, GELMEDI oranı). Oran CSV'ye yazılmaz; appointments.py randevu durumlarını
# üretirken kullanır. 4 poliklinik %20'nin üstünde -> Q2 anlamlı sonuç verir.
DEPARTMENTS = [
    (FAMILY_MEDICINE,          0.15),
    (INTERNAL_MEDICINE,        0.09),
    ("Kardiyoloji",            0.06),
    ("Göğüs Hastalıkları",     0.11),
    ("Nöroloji",               0.14),
    ("Ortopedi",               0.16),
    ("Genel Cerrahi",          0.07),
    ("Göz Hastalıkları",       0.21),
    ("Kulak Burun Boğaz",      0.18),
    ("Dermatoloji",            0.25),
    ("Psikiyatri",             0.28),
    ("Üroloji",                0.13),
    ("Fizik Tedavi",           0.23),
    ("Endokrinoloji",          0.10),
    ("Gastroenteroloji",       0.12),
]

# Yeni doktorlar dağıtılırken poliklinik ağırlığı (aile hekimi ve dahiliye kalabalık).
DOCTOR_WEIGHT = {FAMILY_MEDICINE: 6.0, INTERNAL_MEDICINE: 3.0}
DEFAULT_DOCTOR_WEIGHT = 1.5

CITIES = {
    "Ankara":   ["Çankaya", "Keçiören", "Yenimahalle", "Mamak", "Etimesgut", "Sincan"],
    "İstanbul": ["Kadıköy", "Üsküdar", "Bakırköy", "Fatih", "Beşiktaş", "Pendik"],
    "İzmir":    ["Karşıyaka", "Bornova", "Konak", "Buca"],
    "Bursa":    ["Nilüfer", "Osmangazi"],
    "Antalya":  ["Muratpaşa", "Kepez"],
    "Konya":    ["Selçuklu", "Meram"],
    "Eskişehir": ["Tepebaşı", "Odunpazarı"],
}

MALE_NAMES = ["Ahmet", "Mehmet", "Mustafa", "Ali", "Hüseyin", "Hasan", "İbrahim", "Emre",
              "Burak", "Can", "Murat", "Oğuz", "Kerem", "Yusuf", "Ömer", "Eren", "Baran",
              "Serkan", "Tolga", "Deniz", "Cem", "Kaan", "Onur", "Selim", "Barış"]
FEMALE_NAMES = ["Ayşe", "Fatma", "Emine", "Hatice", "Zeynep", "Elif", "Merve", "Esra",
                "Büşra", "Selin", "İpek", "Delfin", "Ceren", "Derya", "Gizem", "Seda",
                "Ebru", "Melis", "Yasemin", "Deniz", "Sibel", "Nur", "Ece", "Damla", "Pınar"]
LAST_NAMES = ["Yılmaz", "Kaya", "Demir", "Şahin", "Çelik", "Yıldız", "Yıldırım", "Öztürk",
              "Aydın", "Özdemir", "Arslan", "Doğan", "Kılıç", "Aslan", "Çetin", "Kara",
              "Koç", "Kurt", "Özkan", "Şimşek", "Polat", "Korkmaz", "Erdoğan", "Güneş",
              "Aksoy", "Uçar", "Tekin", "Bulut", "Karaca", "Ateş"]

# Türkiye'ye yakın kan grubu dağılımı
BLOOD_TYPES = [("A+", 37), ("0+", 29), ("B+", 14), ("AB+", 7),
               ("A-", 6), ("0-", 4), ("B-", 2), ("AB-", 1)]

DOCTOR_TITLES = [("Uzm. Dr.", 60), ("Op. Dr.", 10), ("Doç. Dr.", 15), ("Prof. Dr.", 10), ("Dr.", 5)]

FAMILY_DOCTOR_RATIO = 0.70    # hastaların bu kadarının aile hekimi kayıtlı

DEMO_EMAILS = {"ADMIN": "admin@demo.test", "DOKTOR": "doktor@demo.test", "HASTA": "hasta@demo.test"}

_ASCII = str.maketrans("çğıöşüÇĞİÖŞÜ", "cgiosuCGIOSU")


# ---------------------------------------------------------------------------
# Yardımcılar
# ---------------------------------------------------------------------------

def _write_csv(out_dir, table, header, rows):
    """Başlıklı CSV yazar. None -> boş alan (COPY ... CSV bunu NULL okur)."""
    path = os.path.join(out_dir, f"{table.lower()}.csv")
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)
    return path


def _weighted(rng, pairs):
    values, weights = zip(*pairs)
    return rng.choices(values, weights=weights, k=1)[0]


def _fake_tc_numbers(rng, n):
    """'99' ile başlayan, benzersiz, bilerek geçersiz checksum'lı 11 haneli numaralar.

    Gerçek TC algoritmasında 10. hane = ((tek hanelerin toplamı * 7) - çift hanelerin
    toplamı) mod 10, 11. hane = ilk 10 hanenin toplamı mod 10. 11. haneyi bilerek
    bozuyoruz; böylece hiçbir numara gerçek bir kişiye ait olamaz.
    """
    result = []
    for body in rng.sample(range(10**8), n):          # 99 + 8 hane = ilk 10 hane
        first10 = f"99{body:08d}"
        valid_last = sum(int(c) for c in first10) % 10
        result.append(first10 + str((valid_last + 1) % 10))
    return result


def _birth_date(rng, min_age, max_age):
    age_days = rng.randint(min_age * 365, max_age * 365 + 364)
    return REF_DATE - timedelta(days=age_days)


def _patient_age(rng):
    # Yaş grupları: genç yetişkin ve orta yaş ağırlıklı, yaşlılar da randevu alıyor.
    lo, hi = _weighted(rng, [((18, 29), 20), ((30, 44), 28), ((45, 64), 32), ((65, 90), 20)])
    return lo, hi


# ---------------------------------------------------------------------------
# Üretici
# ---------------------------------------------------------------------------

def generate(ctx):
    """Çekirdek tabloları üretir. Beklenen ctx alanları: rng, scale, out_dir."""
    rng = ctx.rng
    cfg = SCALES[ctx.scale]
    os.makedirs(ctx.out_dir, exist_ok=True)

    # --- Department ------------------------------------------------------
    departments = []                        # (id, name)
    no_show_rate = {}
    for dept_id, (name, rate) in enumerate(DEPARTMENTS, start=1):
        departments.append((dept_id, name))
        no_show_rate[dept_id] = rate
    dept_by_name = {name: d_id for d_id, name in departments}
    family_dept = dept_by_name[FAMILY_MEDICINE]
    specialty_depts = [d_id for d_id, _ in departments if d_id != family_dept]

    # --- Institution ------------------------------------------------------
    districts = [(city, d) for city, ds in CITIES.items() for d in ds]
    needed = cfg["hospitals"] + cfg["asms"]
    chosen = rng.sample(districts, needed)
    institutions = []                       # (id, name, type, city, district)
    for i, (city, district) in enumerate(chosen, start=1):
        if i <= cfg["hospitals"]:
            institutions.append((i, f"{district} Devlet Hastanesi", "HASTANE", city, district))
        else:
            institutions.append((i, f"{district} 1 Nolu Aile Sağlığı Merkezi", "ASM", city, district))

    # --- InstitutionDepartment -------------------------------------------
    # Hastane: Dahiliye her zaman + rastgele uzmanlık poliklinikleri. ASM: yalnızca aile hekimliği.
    inst_dept = []                          # (institution_id, department_id)
    internal = dept_by_name[INTERNAL_MEDICINE]
    for inst_id, _, inst_type, _, _ in institutions:
        if inst_type == "ASM":
            inst_dept.append((inst_id, family_dept))
        else:
            k = rng.randint(*cfg["depts_per_hospital"])
            others = [d for d in specialty_depts if d != internal]
            for d in sorted([internal] + rng.sample(others, k - 1)):
                inst_dept.append((inst_id, d))

    # --- Person ID aralıkları: önce admin, sonra doktor, sonra hasta -----
    n_admin, n_doc, n_pat = cfg["admins"], cfg["doctors"], cfg["patients"]
    if n_doc < len(inst_dept):
        raise ValueError(f"{n_doc} doktor, {len(inst_dept)} kurum-poliklinik çiftini dolduramaz")
    admin_ids = list(range(1, n_admin + 1))
    doctor_ids = list(range(n_admin + 1, n_admin + n_doc + 1))
    patient_ids = list(range(n_admin + n_doc + 1, n_admin + n_doc + n_pat + 1))
    demo = {"ADMIN": admin_ids[0], "DOKTOR": doctor_ids[0], "HASTA": patient_ids[0]}

    total = n_admin + n_doc + n_pat
    tc_numbers = _fake_tc_numbers(rng, total)
    password_hash = getattr(ctx, "password_hash", PLACEHOLDER_PASSWORD_HASH)

    persons = []
    person_gender = {}

    def add_person(pid, role, min_age, max_age):
        gender = rng.choice(("ERKEK", "KADIN"))
        first = rng.choice(MALE_NAMES if gender == "ERKEK" else FEMALE_NAMES)
        last = rng.choice(LAST_NAMES)
        email = DEMO_EMAILS[role] if pid == demo[role] else \
            f"{first}.{last}{pid}@ornek.test".lower().translate(_ASCII)
        phone = f"0555{rng.randint(0, 9_999_999):07d}"
        persons.append((pid, tc_numbers[pid - 1], first, last,
                        _birth_date(rng, min_age, max_age).isoformat(),
                        gender, phone, email, password_hash, role))
        person_gender[pid] = gender

    for pid in admin_ids:
        add_person(pid, "ADMIN", 25, 55)
    for pid in doctor_ids:
        add_person(pid, "DOKTOR", 27, 65)
    for pid in patient_ids:
        add_person(pid, "HASTA", *_patient_age(rng))

    # --- Doctor -------------------------------------------------------------
    # Önce her kurum-poliklinik çiftine bir doktor (boş poliklinik kalmasın),
    # kalanlar ağırlıklı rastgele dağıtılır.
    names = dict(departments)
    pair_weights = [DOCTOR_WEIGHT.get(names[d], DEFAULT_DOCTOR_WEIGHT) for _, d in inst_dept]
    assignments = list(inst_dept) + rng.choices(inst_dept, weights=pair_weights,
                                                k=n_doc - len(inst_dept))
    rng.shuffle(assignments)
    # Demo doktoru bir hastanede, dahiliyede olsun (demoda randevu almak kolay olsun).
    demo_pair = next(p for p in inst_dept if p[1] == internal)
    i = assignments.index(demo_pair)
    assignments[0], assignments[i] = assignments[i], assignments[0]

    doctors = []                            # (person_id, diploma_no, title, inst_id, dept_id)
    for pid, (inst_id, dept_id) in zip(doctor_ids, assignments):
        title = "Dr." if dept_id == family_dept and rng.random() < 0.5 else _weighted(rng, DOCTOR_TITLES)
        doctors.append((pid, f"DIP{pid:06d}", title, inst_id, dept_id))

    family_doctor_ids = [d[0] for d in doctors if d[4] == family_dept]

    # --- Patient ------------------------------------------------------------
    patients = []                           # (person_id, blood_type, family_doctor_id)
    for pid in patient_ids:
        fam = rng.choice(family_doctor_ids) if rng.random() < FAMILY_DOCTOR_RATIO else None
        patients.append((pid, _weighted(rng, BLOOD_TYPES), fam))

    # --- Admin --------------------------------------------------------------
    admins = [(pid, 2 if pid == demo["ADMIN"] else 1) for pid in admin_ids]

    # --- CSV ----------------------------------------------------------------
    out = ctx.out_dir
    _write_csv(out, "Department", ["department_id", "name"], departments)
    _write_csv(out, "Institution", ["institution_id", "name", "type", "city", "district"], institutions)
    _write_csv(out, "InstitutionDepartment", ["institution_id", "department_id"], inst_dept)
    _write_csv(out, "Person", ["person_id", "tc_no", "first_name", "last_name", "birth_date",
                               "gender", "phone", "email", "password_hash", "role"], persons)
    _write_csv(out, "Doctor", ["person_id", "diploma_no", "title", "institution_id", "department_id"], doctors)
    _write_csv(out, "Patient", ["person_id", "blood_type", "family_doctor_id"], patients)
    _write_csv(out, "Admin", ["person_id", "admin_level"], admins)

    # --- ctx çıktıları (sonraki üreticiler için) ---------------------------
    ctx.department_ids = [d for d, _ in departments]
    ctx.no_show_rate_by_department = no_show_rate          # {department_id: oran}
    ctx.family_department_id = family_dept
    ctx.institution_ids = [i[0] for i in institutions]
    ctx.doctors = [(d[0], d[3], d[4]) for d in doctors]     # (doctor_id, institution_id, department_id)
    ctx.doctors_by_department = {}
    for doc_id, _, dept_id in ctx.doctors:
        ctx.doctors_by_department.setdefault(dept_id, []).append(doc_id)
    ctx.patient_ids = patient_ids
    ctx.patient_gender = {pid: person_gender[pid] for pid in patient_ids}
    ctx.patients_by_family_doctor = {}                      # {aile_hekimi_id: [hasta_id, ...]}
    for pid, _, fam in patients:
        if fam is not None:
            ctx.patients_by_family_doctor.setdefault(fam, []).append(pid)
    ctx.ref_date = REF_DATE                                 # "bugün": geçmiş/gelecek randevu sınırı
    ctx.admin_ids = admin_ids
    ctx.demo_ids = demo                                     # {'ADMIN'|'DOKTOR'|'HASTA': person_id}

    return {"Department": len(departments), "Institution": len(institutions),
            "InstitutionDepartment": len(inst_dept), "Person": len(persons),
            "Doctor": len(doctors), "Patient": len(patients), "Admin": len(admins)}


if __name__ == "__main__":
    import argparse
    p = argparse.ArgumentParser(description="Çekirdek tabloları üretir (tek başına test için).")
    p.add_argument("--scale", choices=SCALES, default="small")
    p.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "out"))
    p.add_argument("--seed", type=int, default=372)
    a = p.parse_args()
    counts = generate(SimpleNamespace(rng=random.Random(a.seed), scale=a.scale, out_dir=a.out))
    for table, n in counts.items():
        print(f"{table:<22} {n:>7}")
