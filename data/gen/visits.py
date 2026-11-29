"""
Muayene, tanı ve reçete verisi: Visit, IcdCode, Diagnosis, Medicine, Prescription,
PrescriptionItem.                                           Sahibi: Delfin

Girdi (ctx.shared, core.py ve appointments.py'den):
  completed_appointments : [(appointment_id, patient_id, doctor_id, institution_id, slot_start)]
  doctors                : [(doctor_id, institution_id, department_id)]
  departments            : [(department_id, ad)]
  demo_users             : {'ADMIN'|'DOKTOR'|'HASTA': person_id}

Model (raporda "Veri yükleme" bölümüne aktarılacak):
  * Visit: her TAMAMLANDI randevu için tam bir satır (appointment_id UNIQUE).
    patient_id / doctor_id / institution_id randevudakiyle aynıdır
    (trg_visit_consistency bunu yükleme sırasında da denetler). visit_date = slot_start.
    Şikâyet ve tanılar polikliniğe göre seçilir (Kardiyoloji'de hipertansiyon,
    Dermatoloji'de akne gibi), böylece veri gerçekçi görünür.
  * IcdCode: profillerde geçen ICD-10 kodlarından oluşan tanı kataloğu (kod -> standart ad).
  * Diagnosis: muayene başına 1 (%70), 2 (%25) ya da 3 (%5) tanı; yalnızca kod saklanır
    (adı IcdCode'dan gelir). Tanıların ~%15'inde doktorun kısa notu (note) vardır.
  * Medicine: ~70 satırlık ilaç kataloğu (etken madde x doz x form).
  * Prescription: muayenenin reçeteyle bitme olasılığı polikliniğe göre değişir
    (Psikiyatri yüksek, Göz düşük). Her doktorun kendi "reçete yazma eğilimi" vardır.
    Doktorların ~%5'i hiç reçete yazmaz -> Q3 (hiç reçete yazmamış doktorlar) anlamlı olur.
    Demo doktoru her zaman reçete yazar (ekranlar dolu görünsün).
  * PrescriptionItem: reçete başına 1-4 farklı ilaç (PK: prescription_id + medicine_id),
    ilaçlar tanının ilaç grubundan seçilir.

ctx.shared'e bırakılanlar:
  visits : [(visit_id, patient_id, doctor_id, visit_date)]   # labs.py kullanır
  visit_department : {visit_id: department_id}               # labs.py isterse (poliklinige göre tahlil)
"""

from datetime import timedelta

from gen.common import fmt_ts

NON_PRESCRIBER_RATIO = 0.05          # hiç reçete yazmayan doktor oranı (Q3)
DIAGNOSES_PER_VISIT = [(1, 70), (2, 25), (3, 5)]
ITEMS_PER_PRESCRIPTION = [(1, 35), (2, 35), (3, 20), (4, 10)]
NOTE_RATE = 0.35                     # muayenelerin bu kadarında doktor notu var
DX_NOTE_RATE = 0.15                  # tanıların bu kadarında tanıya özel not var
DX_NOTES = ["Sağ taraf.", "Sol taraf.", "Kronik, takipte.", "Yeni tanı.", "Kontrolde değerlendirilecek.",
            "Hafif seyirli.", "Tekrarlayan atak.", "Ayırıcı tanı için tetkik istendi."]

# ---------------------------------------------------------------------------
# Katalog: ilaç grupları. (etken madde, ticari ad kökü, dozlar, formlar)
# Ticari adlar uydurmadır.
# ---------------------------------------------------------------------------
MEDICINE_GROUPS = {
    "agri":        [("Parasetamol", "Paramol", ["500 mg"], ["Tablet"]),
                    ("İbuprofen", "Ibufen", ["200 mg", "400 mg"], ["Tablet", "Şurup"]),
                    ("Naproksen", "Naprosol", ["275 mg", "550 mg"], ["Tablet"]),
                    ("Diklofenak", "Diklomed", ["50 mg", "75 mg"], ["Tablet", "Jel"]),
                    ("Metamizol", "Novamin", ["500 mg"], ["Tablet"])],
    "antibiyotik": [("Amoksisilin + Klavulanik asit", "Amoklav", ["625 mg", "1000 mg"], ["Tablet"]),
                    ("Sefuroksim", "Sefurin", ["250 mg", "500 mg"], ["Tablet"]),
                    ("Azitromisin", "Azitro", ["500 mg"], ["Tablet"]),
                    ("Siprofloksasin", "Siprolin", ["500 mg"], ["Tablet"]),
                    ("Klaritromisin", "Klaritek", ["500 mg"], ["Tablet"])],
    "solunum":     [("Salbutamol", "Salbumed", ["100 mcg"], ["İnhaler"]),
                    ("Budesonid", "Budecort", ["200 mcg"], ["İnhaler"]),
                    ("Montelukast", "Montekast", ["10 mg"], ["Tablet"]),
                    ("Asetilsistein", "Asist", ["600 mg"], ["Efervesan tablet"]),
                    ("Desloratadin", "Deslor", ["5 mg"], ["Tablet", "Şurup"])],
    "kalp":        [("Amlodipin", "Amlodin", ["5 mg", "10 mg"], ["Tablet"]),
                    ("Ramipril", "Ramiprex", ["2.5 mg", "5 mg"], ["Tablet"]),
                    ("Metoprolol", "Metoprol", ["50 mg"], ["Tablet"]),
                    ("Atorvastatin", "Atorvas", ["20 mg", "40 mg"], ["Tablet"]),
                    ("Asetilsalisilik asit", "Kardiyosal", ["100 mg"], ["Tablet"]),
                    ("Losartan", "Losarten", ["50 mg"], ["Tablet"])],
    "diyabet":     [("Metformin", "Metfor", ["500 mg", "850 mg", "1000 mg"], ["Tablet"]),
                    ("Gliklazid", "Diaglik", ["30 mg", "60 mg"], ["Tablet"]),
                    ("Levotiroksin", "Tiroksin", ["50 mcg", "100 mcg"], ["Tablet"]),
                    ("İnsülin glarjin", "Glarin", ["100 IU/ml"], ["Kalem"])],
    "mide":        [("Pantoprazol", "Pantozol", ["20 mg", "40 mg"], ["Tablet"]),
                    ("Lansoprazol", "Lanzop", ["30 mg"], ["Kapsül"]),
                    ("Domperidon", "Domper", ["10 mg"], ["Tablet"]),
                    ("Trimebutin", "Trimeb", ["200 mg"], ["Tablet"])],
    "noro_psiko":  [("Sertralin", "Sertra", ["50 mg", "100 mg"], ["Tablet"]),
                    ("Essitalopram", "Essita", ["10 mg", "20 mg"], ["Tablet"]),
                    ("Ketiapin", "Ketiap", ["25 mg", "100 mg"], ["Tablet"]),
                    ("Gabapentin", "Gabatin", ["300 mg"], ["Kapsül"]),
                    ("Levetirasetam", "Levetra", ["500 mg"], ["Tablet"]),
                    ("Sumatriptan", "Sumigran", ["50 mg"], ["Tablet"])],
    "kas_iskelet": [("Tiyokolşikosid", "Tiyokol", ["4 mg", "8 mg"], ["Kapsül"]),
                    ("Kalsiyum + D3 vitamini", "Kalsivit", ["1000 mg/880 IU"], ["Efervesan tablet"]),
                    ("Glukozamin", "Glukoflex", ["1500 mg"], ["Saşe"])],
    "cilt_goz":    [("Mometazon", "Mometa", ["%0.1"], ["Krem"]),
                    ("Fusidik asit", "Fusiderm", ["%2"], ["Krem"]),
                    ("İzotretinoin", "Izotren", ["20 mg"], ["Kapsül"]),
                    ("Adapalen", "Adapal", ["%0.1"], ["Jel"]),
                    ("Tobramisin", "Tobrex", ["%0.3"], ["Göz damlası"]),
                    ("Suni gözyaşı", "Lakrimed", ["%0.5"], ["Göz damlası"])],
    "uroloji":     [("Tamsulosin", "Tamsul", ["0.4 mg"], ["Kapsül"]),
                    ("Fosfomisin", "Fosfo", ["3 g"], ["Saşe"]),
                    ("Solifenasin", "Solifen", ["5 mg"], ["Tablet"])],
}

# ---------------------------------------------------------------------------
# Poliklinik profilleri:
#   rx  : muayenenin reçeteyle bitme olasılığı
#   dx  : [(ICD-10 kodu, açıklama, ilaç grubu, ağırlık)]
#   cc  : şikâyet örnekleri
# Profilde olmayan poliklinikler "Dahiliye" profilini kullanır.
# ---------------------------------------------------------------------------
PROFILES = {
    "Aile Hekimliği": dict(rx=0.65, cc=["Boğaz ağrısı", "Ateş ve halsizlik", "Öksürük", "Kontrol",
                                        "Tansiyon takibi", "Baş ağrısı", "Burun akıntısı"], dx=[
        ("J06.9", "Akut üst solunum yolu enfeksiyonu", "antibiyotik", 30),
        ("J02.9", "Akut farenjit", "antibiyotik", 15),
        ("I10", "Esansiyel (primer) hipertansiyon", "kalp", 15),
        ("E11.9", "Tip 2 diabetes mellitus, komplikasyonsuz", "diyabet", 10),
        ("R51", "Baş ağrısı", "agri", 10),
        ("Z00.0", "Genel tıbbi muayene", None, 12),
        ("K30", "Fonksiyonel dispepsi", "mide", 8)]),
    "Dahiliye": dict(rx=0.60, cc=["Halsizlik", "Karın ağrısı", "Kontrol", "İştahsızlık",
                                  "Kilo kaybı", "Yorgunluk"], dx=[
        ("I10", "Esansiyel (primer) hipertansiyon", "kalp", 20),
        ("E11.9", "Tip 2 diabetes mellitus, komplikasyonsuz", "diyabet", 18),
        ("E78.5", "Hiperlipidemi", "kalp", 12),
        ("D50.9", "Demir eksikliği anemisi", None, 10),
        ("K21.9", "Gastroözofageal reflü hastalığı", "mide", 12),
        ("E03.9", "Hipotiroidi", "diyabet", 10),
        ("R53", "Halsizlik ve yorgunluk", None, 8)]),
    "Kardiyoloji": dict(rx=0.70, cc=["Göğüs ağrısı", "Çarpıntı", "Nefes darlığı", "Tansiyon yüksekliği",
                                     "Kontrol"], dx=[
        ("I10", "Esansiyel (primer) hipertansiyon", "kalp", 35),
        ("I25.1", "Aterosklerotik kalp hastalığı", "kalp", 15),
        ("I48", "Atriyal fibrilasyon", "kalp", 10),
        ("R07.4", "Göğüs ağrısı, tanımlanmamış", None, 15),
        ("I50.9", "Kalp yetmezliği", "kalp", 8),
        ("E78.5", "Hiperlipidemi", "kalp", 12)]),
    "Göğüs Hastalıkları": dict(rx=0.70, cc=["Öksürük", "Nefes darlığı", "Hırıltılı solunum", "Balgam"], dx=[
        ("J45.9", "Astım", "solunum", 30),
        ("J44.9", "Kronik obstrüktif akciğer hastalığı", "solunum", 20),
        ("J18.9", "Pnömoni", "antibiyotik", 15),
        ("J20.9", "Akut bronşit", "antibiyotik", 20),
        ("G47.3", "Uyku apnesi", None, 8)]),
    "Nöroloji": dict(rx=0.55, cc=["Baş ağrısı", "Baş dönmesi", "Uyuşma", "Unutkanlık", "Nöbet"], dx=[
        ("G43.9", "Migren", "noro_psiko", 35),
        ("G44.2", "Gerilim tipi baş ağrısı", "agri", 20),
        ("G40.9", "Epilepsi", "noro_psiko", 10),
        ("R42", "Baş dönmesi", None, 15),
        ("G56.0", "Karpal tünel sendromu", "agri", 10)]),
    "Ortopedi": dict(rx=0.60, cc=["Bel ağrısı", "Diz ağrısı", "Omuz ağrısı", "Burkulma", "Boyun ağrısı"], dx=[
        ("M54.5", "Bel ağrısı", "kas_iskelet", 30),
        ("M17.9", "Diz osteoartriti", "agri", 20),
        ("M75.1", "Rotator manşet sendromu", "agri", 12),
        ("S93.4", "Ayak bileği burkulması", "agri", 12),
        ("M81.0", "Postmenopozal osteoporoz", "kas_iskelet", 8),
        ("M54.2", "Boyun ağrısı", "kas_iskelet", 12)]),
    "Genel Cerrahi": dict(rx=0.45, cc=["Karın ağrısı", "Kasıkta şişlik", "Ameliyat sonrası kontrol",
                                       "Makatta ağrı"], dx=[
        ("K40.9", "Kasık fıtığı", None, 25),
        ("K80.2", "Safra kesesi taşı", "mide", 20),
        ("K64.9", "Hemoroid", "agri", 20),
        ("Z48.0", "Cerrahi pansuman ve dikiş kontrolü", None, 15),
        ("L02.9", "Apse", "antibiyotik", 10)]),
    "Göz Hastalıkları": dict(rx=0.35, cc=["Bulanık görme", "Gözde kızarıklık", "Gözde kaşıntı",
                                          "Gözlük kontrolü"], dx=[
        ("H52.1", "Miyopi", None, 30),
        ("H10.9", "Konjonktivit", "cilt_goz", 25),
        ("H04.1", "Kuru göz sendromu", "cilt_goz", 20),
        ("H40.9", "Glokom", "cilt_goz", 8),
        ("H25.9", "Senil katarakt", None, 10)]),
    "Kulak Burun Boğaz": dict(rx=0.65, cc=["Kulak ağrısı", "Burun tıkanıklığı", "Boğaz ağrısı",
                                           "İşitme azlığı", "Horlama"], dx=[
        ("H66.9", "Orta kulak iltihabı", "antibiyotik", 25),
        ("J32.9", "Kronik sinüzit", "antibiyotik", 20),
        ("J03.9", "Akut tonsillit", "antibiyotik", 20),
        ("J30.4", "Alerjik rinit", "solunum", 20),
        ("H61.2", "Buşon", None, 10)]),
    "Dermatoloji": dict(rx=0.75, cc=["Ciltte kaşıntı", "Sivilce", "Ciltte döküntü", "Saç dökülmesi",
                                     "Ben kontrolü"], dx=[
        ("L70.0", "Akne vulgaris", "cilt_goz", 30),
        ("L30.9", "Dermatit", "cilt_goz", 25),
        ("L40.9", "Sedef hastalığı", "cilt_goz", 10),
        ("B35.1", "Tırnak mantarı", "cilt_goz", 10),
        ("L63.9", "Alopesi areata", None, 8),
        ("D22.9", "Melanositik nevüs", None, 10)]),
    "Psikiyatri": dict(rx=0.85, cc=["Uykusuzluk", "Kaygı", "Mutsuzluk", "Kontrol", "Odaklanma güçlüğü"], dx=[
        ("F32.9", "Depresif epizod", "noro_psiko", 35),
        ("F41.1", "Yaygın anksiyete bozukluğu", "noro_psiko", 30),
        ("F51.0", "İnorganik uykusuzluk", "noro_psiko", 15),
        ("F90.0", "Dikkat eksikliği ve hiperaktivite bozukluğu", "noro_psiko", 10)]),
    "Üroloji": dict(rx=0.65, cc=["İdrarda yanma", "Sık idrara çıkma", "Böğür ağrısı", "Kontrol"], dx=[
        ("N39.0", "İdrar yolu enfeksiyonu", "uroloji", 35),
        ("N40", "Benign prostat hiperplazisi", "uroloji", 25),
        ("N20.0", "Böbrek taşı", "agri", 20),
        ("N32.8", "Aşırı aktif mesane", "uroloji", 10)]),
    "Fizik Tedavi": dict(rx=0.40, cc=["Bel ağrısı", "Boyun ağrısı", "Eklem ağrısı", "Fizik tedavi kontrolü"], dx=[
        ("M54.5", "Bel ağrısı", "kas_iskelet", 30),
        ("M54.2", "Boyun ağrısı", "kas_iskelet", 25),
        ("M79.1", "Miyalji", "agri", 20),
        ("M17.9", "Diz osteoartriti", "agri", 15)]),
    "Endokrinoloji": dict(rx=0.80, cc=["Kontrol", "Kilo artışı", "Ağız kuruluğu", "Boyunda şişlik"], dx=[
        ("E11.9", "Tip 2 diabetes mellitus, komplikasyonsuz", "diyabet", 35),
        ("E03.9", "Hipotiroidi", "diyabet", 25),
        ("E05.9", "Hipertiroidi", "diyabet", 10),
        ("E66.9", "Obezite", None, 15),
        ("E55.9", "D vitamini eksikliği", "kas_iskelet", 15)]),
    "Gastroenteroloji": dict(rx=0.70, cc=["Mide yanması", "Karın ağrısı", "Şişkinlik", "Kabızlık",
                                          "İshal"], dx=[
        ("K21.9", "Gastroözofageal reflü hastalığı", "mide", 30),
        ("K29.7", "Gastrit", "mide", 25),
        ("K58.9", "İrritabl bağırsak sendromu", "mide", 20),
        ("K59.0", "Kabızlık", "mide", 10),
        ("A09", "Enfeksiyöz gastroenterit", "antibiyotik", 10)]),
}
DEFAULT_PROFILE = "Dahiliye"

NOTES = ["Hasta bilgilendirildi.", "Kontrole çağrıldı.", "Diyet önerildi.",
         "Tahlil istendi, sonuçlarla kontrole gelecek.", "Şikâyetler azaldı.",
         "İlaç kullanımı anlatıldı.", "Bir ay sonra kontrol.", "Fizik muayene olağan.",
         "Sevk önerildi.", "Yaşam tarzı değişikliği önerildi."]

# Doz kalıpları: (sıklık, süre gün)
FREQUENCIES = ["Günde 1 kez", "Günde 2 kez", "Günde 3 kez", "Sabah-akşam", "Gerektiğinde"]
DURATIONS = [(5, 20), (7, 30), (10, 25), (14, 15), (30, 10)]
CHRONIC_GROUPS = {"kalp", "diyabet", "noro_psiko"}     # uzun süreli kullanılan gruplar


def _pick(rng, weighted):
    return rng.choices([w[:-1] if len(w) > 2 else w[0] for w in weighted],
                       weights=[w[-1] for w in weighted], k=1)[0]


def _emit_icd_codes(ctx):
    """Profillerde geçen tüm ICD-10 kodlarını katalog olarak yazar (her kod bir kez)."""
    names = {}
    for prof in PROFILES.values():
        for code, name, _, _ in prof["dx"]:
            if names.setdefault(code, name) != name:
                raise ValueError(f"{code} iki farklı adla tanımlanmış: {names[code]} / {name}")
    for code in sorted(names):
        ctx.emit("IcdCode", (code, names[code]))


def _emit_medicines(ctx):
    """İlaç kataloğunu yazar. Döner: {ilaç grubu: [medicine_id, ...]}"""
    by_group = {}
    for group, entries in MEDICINE_GROUPS.items():
        for ingredient, brand, doses, forms in entries:
            for dose in doses:
                for form in forms:
                    mid = ctx.next_id("Medicine")
                    ctx.emit("Medicine", (mid, f"{brand} {dose} {form}", ingredient, form))
                    by_group.setdefault(group, []).append((mid, form, ingredient))
    return by_group


def generate(ctx):
    rng = ctx.rng_for("visits")
    sh = ctx.shared
    completed = sh["completed_appointments"]
    dept_names = dict(sh["departments"])          # {department_id: ad}
    doctor_dept = {d: dept for d, _, dept in sh["doctors"]}
    demo_doctor = sh.get("demo_users", {}).get("DOKTOR")

    _emit_icd_codes(ctx)
    med_by_group = _emit_medicines(ctx)
    med_group = {mid: g for g, meds in med_by_group.items() for mid, _, _ in meds}

    # --- Doktor başına reçete eğilimi ---------------------------------------
    # Çarpan 0 -> o doktor hiç reçete yazmaz (Q3). Demo doktoru hariç tutulur.
    doctor_ids = sorted(doctor_dept)
    candidates = [d for d in doctor_ids if d != demo_doctor]
    n_non = max(1, round(len(doctor_ids) * NON_PRESCRIBER_RATIO))
    non_prescribers = set(rng.sample(candidates, n_non))
    rx_factor = {d: (0.0 if d in non_prescribers else rng.uniform(0.6, 1.3)) for d in doctor_ids}
    if demo_doctor in rx_factor:
        rx_factor[demo_doctor] = 1.4

    profiles = {dept: PROFILES.get(name, PROFILES[DEFAULT_PROFILE]) for dept, name in dept_names.items()}

    visits_out = []
    visit_department = {}
    rx_year_seq = {}

    # Randevular zamana göre sıralı işlenir -> visit_id ve prescription_no kronolojik artar.
    for appt_id, patient_id, doctor_id, inst_id, slot_start in sorted(completed, key=lambda a: (a[4], a[0])):
        dept = doctor_dept[doctor_id]
        prof = profiles[dept]
        visit_id = ctx.next_id("Visit")
        notes = rng.choice(NOTES) if rng.random() < NOTE_RATE else None
        ctx.emit("Visit", (visit_id, appt_id, patient_id, doctor_id, inst_id,
                           fmt_ts(slot_start), rng.choice(prof["cc"]), notes))
        visits_out.append((visit_id, patient_id, doctor_id, slot_start))
        visit_department[visit_id] = dept

        # --- Diagnosis: aynı muayenede aynı kod iki kez olmaz ---------------
        n_dx = min(_pick(rng, DIAGNOSES_PER_VISIT), len(prof["dx"]))
        chosen = []
        while len(chosen) < n_dx:
            code, desc, group = _pick(rng, prof["dx"])
            if all(code != c[0] for c in chosen):
                chosen.append((code, desc, group))
        for code, desc, _ in chosen:
            note = rng.choice(DX_NOTES) if rng.random() < DX_NOTE_RATE else None
            ctx.emit("Diagnosis", (ctx.next_id("Diagnosis"), visit_id, code, note))

        # --- Prescription ---------------------------------------------------
        groups = [g for _, _, g in chosen if g]
        if not groups or rng.random() >= prof["rx"] * rx_factor[doctor_id]:
            continue
        pres_id = ctx.next_id("Prescription")
        issued = slot_start + timedelta(minutes=rng.randint(5, 14))
        year = issued.year
        rx_year_seq[year] = rx_year_seq.get(year, 0) + 1
        ctx.emit("Prescription", (pres_id, visit_id, fmt_ts(issued),
                                  f"ER{year}-{rx_year_seq[year]:07d}"))

        n_items = _pick(rng, ITEMS_PER_PRESCRIPTION)
        pool = [m for g in groups for m in med_by_group[g]]
        used = set()          # aynı etken madde bir reçetede iki kez olmaz (ör. iki farklı dozda Pantoprazol)
        for k in range(n_items):
            # İlk ilaç tanının grubundan; sonrakiler çoğunlukla aynı gruptan, bazen destekleyici ağrı kesici.
            src = pool if (k == 0 or rng.random() < 0.7) else med_by_group["agri"]
            mid, form, ingredient = rng.choice(src)
            if ingredient in used:
                continue
            used.add(ingredient)
            if med_group[mid] in CHRONIC_GROUPS:
                days = rng.choice([30, 60, 90])
            else:
                days = _pick(rng, DURATIONS)
            dose = "1 uygulama" if form in ("Krem", "Jel", "Göz damlası", "İnhaler") else "1 adet"
            ctx.emit("PrescriptionItem", (pres_id, mid, dose, rng.choice(FREQUENCIES), days))

    sh["visits"] = visits_out
    sh["visit_department"] = visit_department
    sh["non_prescriber_doctors"] = sorted(non_prescribers)
