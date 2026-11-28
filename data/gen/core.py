"""
Ortak çekirdek veri: kurumlar, poliklinikler, kişiler (Person + Patient/Doctor/Admin).
Diğer tüm modüller bu verinin üzerine kurulur.

ctx.shared'e bıraktıkları:
  institutions : [(institution_id, type)]
  departments  : [(department_id, name)]
  doctors      : [(person_id, institution_id, department_id)]
  patients     : [person_id, ...]
  admins       : [person_id, ...]
  demo_users   : {"ADMIN": person_id, "DOKTOR": person_id, "HASTA": person_id}

Demo hesapları (şifre: common.DEMO_PASSWORD):
  admin@demo.test · doktor@demo.test · hasta@demo.test
"""

import unicodedata
from datetime import date, timedelta

DEPARTMENTS = [
    "Aile Hekimliği",          # 1: yalnızca ASM'lerde ve hastanelerde
    "Dahiliye", "Kardiyoloji", "Göz Hastalıkları", "Kulak Burun Boğaz",
    "Ortopedi", "Nöroloji", "Dermatoloji", "Çocuk Sağlığı", "Kadın Doğum",
    "Genel Cerrahi", "Üroloji", "Psikiyatri", "Göğüs Hastalıkları", "Endokrinoloji",
    "Fizik Tedavi", "Enfeksiyon Hastalıkları",
]

CITIES = {
    "Ankara": ["Çankaya", "Keçiören", "Yenimahalle", "Etimesgut", "Mamak"],
    "İstanbul": ["Kadıköy", "Üsküdar", "Bakırköy", "Şişli", "Beşiktaş"],
    "İzmir": ["Konak", "Karşıyaka", "Bornova", "Buca"],
    "Bursa": ["Nilüfer", "Osmangazi", "Yıldırım"],
    "Eskişehir": ["Tepebaşı", "Odunpazarı"],
}

FIRST_F = ["Ayşe", "Fatma", "Zeynep", "Elif", "Merve", "Esra", "Selin", "Deniz", "Ece",
           "Büşra", "Gizem", "Hatice", "Emine", "Derya", "Seda", "İpek", "Nazlı", "Ceren"]
FIRST_M = ["Mehmet", "Ahmet", "Mustafa", "Ali", "Hüseyin", "Hasan", "Emre", "Burak",
           "Can", "Murat", "Kerem", "Oğuz", "Serkan", "Yusuf", "Onur", "Barış", "Eren"]
LAST = ["Yılmaz", "Kaya", "Demir", "Şahin", "Çelik", "Yıldız", "Yıldırım", "Öztürk",
        "Aydın", "Özdemir", "Arslan", "Doğan", "Kılıç", "Aslan", "Çetin", "Kara", "Koç",
        "Kurt", "Özkan", "Şimşek", "Polat", "Korkmaz", "Erdoğan", "Güneş", "Aksoy"]
BLOOD = ["A+", "A+", "A+", "0+", "0+", "0+", "B+", "B+", "AB+", "A-", "0-", "B-", "AB-"]


def ascii_slug(s: str) -> str:
    s = s.replace("ı", "i").replace("İ", "I")
    return unicodedata.normalize("NFKD", s).encode("ascii", "ignore").decode().lower()


def generate(ctx):
    rng = ctx.rng_for("core")
    sc = ctx.scale

    # ---------- Poliklinikler ----------
    departments = []
    for name in DEPARTMENTS[: sc["departments"]]:
        did = ctx.next_id("Department")
        ctx.emit("Department", (did, name))
        departments.append((did, name))
    family_dept = departments[0][0]
    specialist_depts = [d for d, _ in departments[1:]]

    # ---------- Kurumlar (yaklaşık 1/3 ASM) ----------
    institutions = []
    inst_depts = {}
    cities = list(CITIES.items())
    for i in range(sc["institutions"]):
        iid = ctx.next_id("Institution")
        city, districts = cities[i % len(cities)]
        district = rng.choice(districts)
        if i % 3 == 2:
            itype, name = "ASM", f"{district} {iid} No'lu Aile Sağlığı Merkezi"
            depts = [family_dept]
        else:
            itype, name = "HASTANE", f"{district} Devlet Hastanesi ({iid})"
            k = max(3, int(len(specialist_depts) * rng.uniform(0.5, 1.0)))
            depts = [family_dept] + rng.sample(specialist_depts, min(k, len(specialist_depts)))
        ctx.emit("Institution", (iid, name, itype, city, district))
        institutions.append((iid, itype))
        inst_depts[iid] = depts
        for d in depts:
            ctx.emit("InstitutionDepartment", (iid, d))
    pairs = [(i, d) for i, ds in inst_depts.items() for d in ds]

    # ---------- Kişiler ----------
    used_emails = set()

    def new_person(role, fixed_email=None):
        pid = ctx.next_id("Person")
        gender = rng.choice(["KADIN", "ERKEK"])
        first = rng.choice(FIRST_F if gender == "KADIN" else FIRST_M)
        last = rng.choice(LAST)
        if role == "HASTA":
            birth = date(1940, 1, 1) + timedelta(days=rng.randint(0, 365 * 84))
        else:
            birth = date(1960, 1, 1) + timedelta(days=rng.randint(0, 365 * 38))
        # Sahte TC: kişi numarasından türetilir, gerçek TC algoritmasına uyması amaçlanmadı.
        tc_no = str(10_000_000_000 + pid * 104_729)
        phone = f"5{rng.randint(300000000, 599999999)}"
        email = fixed_email or f"{ascii_slug(first)}.{ascii_slug(last)}{pid}@ornek.test"
        assert email not in used_emails
        used_emails.add(email)
        ctx.emit("Person", (pid, tc_no, first, last, birth.isoformat(), gender, phone,
                            email, ctx.password_hash(pid), role))
        return pid

    # Yöneticiler
    admins = []
    for i in range(sc["admins"]):
        pid = new_person("ADMIN", "admin@demo.test" if i == 0 else None)
        ctx.emit("Admin", (pid, 2 if i == 0 else 1))
        admins.append(pid)

    # Doktorlar: önce her (kurum, poliklinik) çiftine bir doktor, kalanı rastgele
    doctors = []
    for i in range(sc["doctors"]):
        inst, dept = pairs[i] if i < len(pairs) else rng.choice(pairs)
        pid = new_person("DOKTOR", "doktor@demo.test" if i == 0 else None)
        title = "Dr." if dept == family_dept else rng.choice(
            ["Uzm. Dr.", "Uzm. Dr.", "Uzm. Dr.", "Doç. Dr.", "Prof. Dr."])
        ctx.emit("Doctor", (pid, f"DIP-{100000 + pid}", title, inst, dept))
        doctors.append((pid, inst, dept))
    family_doctors = [d for d, _, dept in doctors if dept == family_dept]

    # Hastalar (%90'ının aile hekimi var)
    patients = []
    for i in range(sc["patients"]):
        pid = new_person("HASTA", "hasta@demo.test" if i == 0 else None)
        fam = rng.choice(family_doctors) if family_doctors and rng.random() < 0.9 else None
        ctx.emit("Patient", (pid, rng.choice(BLOOD), fam))
        patients.append(pid)

    ctx.shared.update(
        institutions=institutions,
        departments=departments,
        doctors=doctors,
        patients=patients,
        admins=admins,
        demo_users={"ADMIN": admins[0], "DOKTOR": doctors[0][0], "HASTA": patients[0]},
    )
