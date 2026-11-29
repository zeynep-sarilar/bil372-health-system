"""
Çekirdek veri: kurumlar, poliklinikler, kişiler (Person + Patient/Doctor/Admin).
Diğer tüm modüller bu verinin üzerine kurulur.                    Sahibi: Zeynep

Üretilen tablolar (bağımlılık sırasıyla):
    Department, Institution, InstitutionDepartment, Person, Doctor, Patient, Admin
Sayılar common.SCALES'ten gelir (institutions, departments, doctors, patients, admins).

ctx.shared'e bıraktıkları:
  institutions               : [(institution_id, type)]
  departments                : [(department_id, name)]
  doctors                    : [(person_id, institution_id, department_id)]
  patients                   : [person_id, ...]
  admins                     : [person_id, ...]
  demo_users                 : {"ADMIN": person_id, "DOKTOR": person_id, "HASTA": person_id}
  family_department_id       : Aile Hekimliği'nin department_id'si
  no_show_rate_by_department : {department_id: GELMEDI oranı}   # appointments.py kullanır
  patients_by_family_doctor  : {aile_hekimi_id: [hasta_id, ...]}
  patient_gender             : {hasta_id: 'ERKEK' | 'KADIN'}
  ref_date                   : "bugün" (date); geçmiş/gelecek randevu sınırı

Kurallar:
  - Her Person tam olarak bir alt tabloya düşer ve role ile uyumludur
    (disjoint + total özelleştirme; 01_triggers.sql bunu denetler).
  - Gerçek kişisel veri yok: TC no '99' ile başlar ve bilerek GEÇERSİZ checksum'lıdır,
    e-postalar @ornek.test, telefonlar 0555 ile başlar.

Demo hesapları (şifre: common.DEMO_PASSWORD):
  admin@demo.test · doktor@demo.test (bir hastanenin Dahiliye polikliniği) · hasta@demo.test
"""

from datetime import date, timedelta

# Doğum tarihleri ve randevuların geçmiş/gelecek ayrımı bu güne göre (sabit -> çıktı her gün aynı).
REF_DATE = date(2026, 11, 28)

ASM_RATIO = 0.20                              # kurumların yaklaşık 1/5'i Aile Sağlığı Merkezi
DEPTS_PER_HOSPITAL = {"small": (5, 5), "full": (8, 14)}

FAMILY_MEDICINE = "Aile Hekimliği"
INTERNAL_MEDICINE = "Dahiliye"

# (poliklinik, GELMEDI oranı). Oran CSV'ye yazılmaz; appointments.py randevu durumlarını
# üretirken kullanır. Küçük ölçek ilk SCALES["departments"] polikliniği alır; sıra, ilk 8'de
# %20'yi geçen 3 poliklinik olacak şekilde seçildi. Tam ölçekte 4 poliklinik %20'nin üstünde.
DEPARTMENTS = [
    (FAMILY_MEDICINE,          0.15),
    (INTERNAL_MEDICINE,        0.09),
    ("Psikiyatri",             0.28),
    ("Kardiyoloji",            0.06),
    ("Dermatoloji",            0.25),
    ("Ortopedi",               0.16),
    ("Göz Hastalıkları",       0.21),
    ("Genel Cerrahi",          0.07),
    ("Kulak Burun Boğaz",      0.18),
    ("Fizik Tedavi",           0.23),
    ("Nöroloji",               0.14),
    ("Üroloji",                0.13),
    ("Göğüs Hastalıkları",     0.11),
    ("Endokrinoloji",          0.10),
    ("Gastroenteroloji",       0.12),
]

# Kalan doktorlar dağıtılırken poliklinik ağırlığı (aile hekimi ve dahiliye kalabalık).
DOCTOR_WEIGHT = {FAMILY_MEDICINE: 6.0, INTERNAL_MEDICINE: 3.0}
DEFAULT_DOCTOR_WEIGHT = 1.5

CITIES = {
    "Ankara":    ["Çankaya", "Keçiören", "Yenimahalle", "Mamak", "Etimesgut", "Sincan"],
    "İstanbul":  ["Kadıköy", "Üsküdar", "Bakırköy", "Fatih", "Beşiktaş", "Pendik"],
    "İzmir":     ["Karşıyaka", "Bornova", "Konak", "Buca"],
    "Bursa":     ["Nilüfer", "Osmangazi"],
    "Antalya":   ["Muratpaşa", "Kepez"],
    "Konya":     ["Selçuklu", "Meram"],
    "Eskişehir": ["Tepebaşı", "Odunpazarı"],
    "Kayseri":   ["Melikgazi", "Kocasinan"],
    "Samsun":    ["İlkadım", "Atakum"],
    "Trabzon":   ["Ortahisar"],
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


def _weighted(rng, pairs):
    values, weights = zip(*pairs)
    return rng.choices(values, weights=weights, k=1)[0]


def _fake_tc_numbers(rng, n):
    """'99' ile başlayan, benzersiz, bilerek geçersiz checksum'lı 11 haneli numaralar.

    Gerçek TC algoritmasında 11. hane = ilk 10 hanenin toplamı mod 10. Bu haneyi bilerek
    bozuyoruz; böylece hiçbir numara gerçek bir kişiye ait olamaz.
    """
    result = []
    for body in rng.sample(range(10**8), n):          # 99 + 8 hane = ilk 10 hane
        first10 = f"99{body:08d}"
        valid_last = sum(int(c) for c in first10) % 10
        result.append(first10 + str((valid_last + 1) % 10))
    return result


def _birth_date(rng, min_age, max_age):
    return REF_DATE - timedelta(days=rng.randint(min_age * 365, max_age * 365 + 364))


def _patient_age_range(rng):
    # Genç yetişkin ve orta yaş ağırlıklı; yaşlılar da randevu alıyor.
    return _weighted(rng, [((18, 29), 20), ((30, 44), 28), ((45, 64), 32), ((65, 90), 20)])


def generate(ctx):
    rng = ctx.rng_for("core")
    sc = ctx.scale

    # --- Department ------------------------------------------------------
    departments = []                                   # (id, name)
    no_show_rate = {}
    for name, rate in DEPARTMENTS[: sc["departments"]]:
        did = ctx.next_id("Department")
        ctx.emit("Department", (did, name))
        departments.append((did, name))
        no_show_rate[did] = rate
    dept_by_name = {name: d for d, name in departments}
    family_dept = dept_by_name[FAMILY_MEDICINE]
    internal = dept_by_name[INTERNAL_MEDICINE]
    other_specialties = [d for d, _ in departments if d not in (family_dept, internal)]

    # --- Institution + InstitutionDepartment ------------------------------
    # Hastane: Dahiliye her zaman + rastgele uzmanlık poliklinikleri. ASM: yalnızca aile hekimliği.
    n_inst = sc["institutions"]
    n_asm = max(1, round(n_inst * ASM_RATIO))
    districts = rng.sample([(c, d) for c, ds in CITIES.items() for d in ds], n_inst)
    lo, hi = DEPTS_PER_HOSPITAL[ctx.scale_name]
    institutions = []                                  # (id, type)
    inst_dept = []                                     # (institution_id, department_id)
    for i, (city, district) in enumerate(districts):
        iid = ctx.next_id("Institution")
        if i < n_inst - n_asm:
            itype, name = "HASTANE", f"{district} Devlet Hastanesi"
            k = min(rng.randint(lo, hi), len(other_specialties) + 1)
            depts = sorted([internal] + rng.sample(other_specialties, k - 1))
        else:
            itype, name = "ASM", f"{district} 1 Nolu Aile Sağlığı Merkezi"
            depts = [family_dept]
        ctx.emit("Institution", (iid, name, itype, city, district))
        institutions.append((iid, itype))
        for d in depts:
            ctx.emit("InstitutionDepartment", (iid, d))
            inst_dept.append((iid, d))

    # --- Person: önce admin, sonra doktor, sonra hasta ---------------------
    n_admin, n_doc, n_pat = sc["admins"], sc["doctors"], sc["patients"]
    if n_doc < len(inst_dept):
        raise ValueError(f"{n_doc} doktor, {len(inst_dept)} kurum-poliklinik çiftini dolduramaz")
    tc_numbers = iter(_fake_tc_numbers(rng, n_admin + n_doc + n_pat))
    demo = {}
    patient_gender = {}

    def new_person(role, min_age, max_age):
        pid = ctx.next_id("Person")
        gender = rng.choice(("ERKEK", "KADIN"))
        first = rng.choice(MALE_NAMES if gender == "ERKEK" else FEMALE_NAMES)
        last = rng.choice(LAST_NAMES)
        if role not in demo:                           # her rolün ilk kişisi demo hesabı
            demo[role] = pid
            email = DEMO_EMAILS[role]
        else:
            email = f"{first}.{last}{pid}@ornek.test".lower().translate(_ASCII)
        phone = f"0555{rng.randint(0, 9_999_999):07d}"
        ctx.emit("Person", (pid, next(tc_numbers), first, last,
                            _birth_date(rng, min_age, max_age).isoformat(),
                            gender, phone, email, ctx.password_hash(pid), role))
        return pid, gender

    # --- Admin --------------------------------------------------------------
    admins = []
    for _ in range(n_admin):
        pid, _ = new_person("ADMIN", 25, 55)
        ctx.emit("Admin", (pid, 2 if pid == demo["ADMIN"] else 1))
        admins.append(pid)

    # --- Doctor -------------------------------------------------------------
    # Önce her kurum-poliklinik çiftine bir doktor (boş poliklinik kalmasın),
    # kalanlar ağırlıklı rastgele. Demo doktoru bir hastanenin Dahiliye'sinde.
    names = dict(departments)
    weights = [DOCTOR_WEIGHT.get(names[d], DEFAULT_DOCTOR_WEIGHT) for _, d in inst_dept]
    assignments = inst_dept + rng.choices(inst_dept, weights=weights, k=n_doc - len(inst_dept))
    rng.shuffle(assignments)
    i = assignments.index(next(p for p in inst_dept if p[1] == internal))
    assignments[0], assignments[i] = assignments[i], assignments[0]

    doctors = []                                       # (person_id, institution_id, department_id)
    for inst_id, dept_id in assignments:
        pid, _ = new_person("DOKTOR", 27, 65)
        if dept_id == family_dept and rng.random() < 0.5:
            title = "Dr."
        else:
            title = _weighted(rng, DOCTOR_TITLES)
        ctx.emit("Doctor", (pid, f"DIP{pid:06d}", title, inst_id, dept_id))
        doctors.append((pid, inst_id, dept_id))
    family_doctors = [d for d, _, dept in doctors if dept == family_dept]

    # --- Patient ------------------------------------------------------------
    patients = []
    patients_by_family_doctor = {}
    for _ in range(n_pat):
        pid, gender = new_person("HASTA", *_patient_age_range(rng))
        fam = rng.choice(family_doctors) if rng.random() < FAMILY_DOCTOR_RATIO else None
        ctx.emit("Patient", (pid, _weighted(rng, BLOOD_TYPES), fam))
        patients.append(pid)
        patient_gender[pid] = gender
        if fam is not None:
            patients_by_family_doctor.setdefault(fam, []).append(pid)

    ctx.shared.update(
        institutions=institutions,
        departments=departments,
        doctors=doctors,
        patients=patients,
        admins=admins,
        demo_users=demo,
        family_department_id=family_dept,
        no_show_rate_by_department=no_show_rate,
        patients_by_family_doctor=patients_by_family_doctor,
        patient_gender=patient_gender,
        ref_date=REF_DATE,
    )
