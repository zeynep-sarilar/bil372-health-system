"""
Tahlil ve veri paylaşım verisi: LabTest, LabResult, DataShare.   Sahibi: İpek

Girdi (ctx.shared):
  visits   : [(visit_id, patient_id, doctor_id, visit_date)]   # visits.py'den
  patients, doctors, departments, demo_users, ref_date        # core.py'den

Model (raporda "Veri yükleme" bölümüne aktarılacak):
  * LabTest: 25 tahlillik sabit katalog. Birimler ve referans aralıkları erişkin
    değerlerine yakın seçildi; ref_min <= ref_max (chk_labtest_ref_range).
  * LabResult: her muayeneye ortalama ctx.scale["lab_results_per_visit"] (1,2) tahlil,
    Poisson dağılımıyla (muayenelerin ~%30'unda hiç tahlil yok). Hangi tahlilin
    isteneceği polikliniğe göre ağırlıklıdır (ör. Endokrinoloji -> TSH, HbA1c).
    Sonuç değeri, referans aralığının ortasında normal dağılımla üretilir; böylece
    sonuçların ~%10'u kendiliğinden aralık dışına düşer. Ayrıca hastaların ~%12'sinin
    1-2 tahlilde kronik sapması vardır (ör. hep yüksek şeker): bu hastalar Q4'te
    tekrar tekrar referans dışı sonuçla öne çıkar.
    Tam ölçekte ~262.000 muayene x 1,2 -> ~314.000 LabResult (>= 250.000).
  * DataShare: hastaların ~%25'i 1-3 farklı doktora süreli izin verir. İzin tarihi
    ref_date'ten önceki 12 aya yayılır; izinlerin ~%20'si son 30 gündedir (Q5).
    Doktorların popülerliği eşit değildir (Pareto ağırlığı) ve ~%10'u hiç izin almaz;
    böylece Q5'teki RANK() sıralaması anlamlı olur. Aynı hasta aynı doktora tek izin verir.
  * Demo hesapları: demo hastası demo doktoruna TUMU kapsamlı aktif izin vermiştir;
    demo doktoru ayrıca birkaç hastadan aktif izin almıştır. Böylece "Paylaşım İzinleri"
    ve "Hasta Kayıtları" ekranları demoda boş görünmez.

ctx.shared'e bıraktıkları: yok (son modül).
"""

import math
from datetime import datetime, time, timedelta

from .common import fmt_ts

# (ad, birim, ref_min, ref_max, ondalık basamak, genel istenme ağırlığı)
LAB_TESTS = [
    ("Hemoglobin",                   "g/dL",     12.0,  17.5, 1, 10),
    ("Lökosit (WBC)",                "10^3/µL",   4.0,  10.5, 1, 10),
    ("Trombosit (PLT)",              "10^3/µL", 150.0, 400.0, 0,  8),
    ("Açlık Kan Şekeri",             "mg/dL",    70.0, 100.0, 0, 10),
    ("HbA1c",                        "%",         4.0,   5.6, 1,  3),
    ("Total Kolesterol",             "mg/dL",   120.0, 200.0, 0,  5),
    ("LDL Kolesterol",               "mg/dL",    50.0, 130.0, 0,  4),
    ("HDL Kolesterol",               "mg/dL",    40.0,  60.0, 0,  4),
    ("Trigliserid",                  "mg/dL",    50.0, 150.0, 0,  4),
    ("Kreatinin",                    "mg/dL",     0.6,   1.2, 2,  6),
    ("Üre",                          "mg/dL",    15.0,  45.0, 0,  5),
    ("ALT",                          "U/L",       7.0,  56.0, 0,  6),
    ("AST",                          "U/L",      10.0,  40.0, 0,  5),
    ("TSH",                          "mIU/L",     0.4,   4.0, 2,  4),
    ("Serbest T4",                   "ng/dL",     0.8,   1.8, 2,  2),
    ("Ferritin",                     "ng/mL",    15.0, 150.0, 0,  3),
    ("B12 Vitamini",                 "pg/mL",   200.0, 900.0, 0,  3),
    ("D Vitamini (25-OH)",           "ng/mL",    30.0, 100.0, 1,  3),
    ("CRP",                          "mg/L",      0.0,   5.0, 1,  6),
    ("Sodyum",                       "mmol/L",  135.0, 145.0, 0,  4),
    ("Potasyum",                     "mmol/L",    3.5,   5.1, 1,  4),
    ("Kalsiyum",                     "mg/dL",     8.5,  10.5, 1,  3),
    ("Ürik Asit",                    "mg/dL",     3.5,   7.2, 1,  2),
    ("Demir",                        "µg/dL",    60.0, 170.0, 0,  3),
    ("Sedimantasyon",                "mm/saat",   0.0,  20.0, 0,  3),
]

# Poliklinik -> o poliklinikte daha sık istenen tahliller (ağırlık x4).
DEPARTMENT_FOCUS = {
    "Dahiliye":           ["Açlık Kan Şekeri", "HbA1c", "Kreatinin", "ALT", "Hemoglobin"],
    "Endokrinoloji":      ["TSH", "Serbest T4", "HbA1c", "Açlık Kan Şekeri", "D Vitamini (25-OH)"],
    "Kardiyoloji":        ["Total Kolesterol", "LDL Kolesterol", "HDL Kolesterol", "Trigliserid", "Potasyum"],
    "Gastroenteroloji":   ["ALT", "AST", "Ferritin", "Demir", "B12 Vitamini"],
    "Nöroloji":           ["B12 Vitamini", "D Vitamini (25-OH)", "Sodyum"],
    "Üroloji":            ["Kreatinin", "Üre", "Ürik Asit"],
    "Göğüs Hastalıkları": ["CRP", "Sedimantasyon", "Lökosit (WBC)"],
    "Ortopedi":           ["Kalsiyum", "D Vitamini (25-OH)", "Sedimantasyon"],
    "Fizik Tedavi":       ["Kalsiyum", "D Vitamini (25-OH)", "CRP"],
    "Genel Cerrahi":      ["Hemoglobin", "Lökosit (WBC)", "Trombosit (PLT)", "CRP"],
    "Aile Hekimliği":     ["Hemoglobin", "Açlık Kan Şekeri", "Total Kolesterol", "TSH"],
}
FOCUS_BOOST = 4.0

NORMAL_SPREAD = 1.6         # sd = (aralık yarı genişliği) / 1.6  -> ~%11 aralık dışı
CHRONIC_PATIENT_RATIO = 0.12
CHRONIC_SHIFT = 1.8         # kronik sapmada ortalama, yarı genişliğin 1.8 katı kayar
MAX_TESTS_PER_VISIT = 6

# --- DataShare ---
SHARE_PATIENT_RATIO = 0.25
SHARES_PER_PATIENT = [(1, 0.60), (2, 0.30), (3, 0.10)]
RECENT_SHARE_RATIO = 0.20   # son 30 gün (Q5)
SHARE_HISTORY_DAYS = 365
NO_SHARE_DOCTOR_RATIO = 0.10
SCOPES = [("TUMU", 0.40), ("MUAYENE", 0.20), ("RECETE", 0.15), ("TAHLIL", 0.25)]
DURATIONS_DAYS = [(7, 2), (30, 4), (90, 3), (180, 2), (365, 1)]
DEMO_DOCTOR_EXTRA_SHARES = 8


def _weighted(rng, pairs):
    values, weights = zip(*pairs)
    return rng.choices(values, weights=weights, k=1)[0]


def _poisson(rng, mean):
    """Knuth yöntemi (küçük ortalamalar için yeterli)."""
    limit, k, p = math.exp(-mean), 0, 1.0
    while True:
        p *= rng.random()
        if p <= limit:
            return k
        k += 1


def _as_datetime(value):
    if isinstance(value, datetime):
        return value
    return datetime.fromisoformat(str(value))


def generate(ctx):
    rng = ctx.rng_for("labs")
    sh = ctx.shared
    now = datetime.combine(sh["ref_date"], time(0, 0))

    tests = _generate_lab_tests(ctx)
    _generate_data_shares(ctx, rng, now)
    _generate_lab_results(ctx, rng, tests)


# ---------------------------------------------------------------------------
# LabTest
# ---------------------------------------------------------------------------
def _generate_lab_tests(ctx):
    tests = []   # (test_id, name, ref_min, ref_max, decimals, weight)
    for name, unit, ref_min, ref_max, decimals, weight in LAB_TESTS:
        test_id = ctx.next_id("LabTest")
        ctx.emit("LabTest", (test_id, name, unit, ref_min, ref_max))
        tests.append((test_id, name, ref_min, ref_max, decimals, weight))
    return tests


# ---------------------------------------------------------------------------
# LabResult
# ---------------------------------------------------------------------------
def _generate_lab_results(ctx, rng, tests):
    sh = ctx.shared
    visits = sh.get("visits", [])
    if not visits:
        return

    mean_per_visit = ctx.scale["lab_results_per_visit"]
    test_ids = [t[0] for t in tests]
    by_id = {t[0]: t for t in tests}
    id_by_name = {t[1]: t[0] for t in tests}

    # Poliklinik bazında tahlil ağırlıkları (önceden hesaplanır: 300k muayene).
    dept_name = dict(sh["departments"])
    doctor_dept = {doc_id: dept_id for doc_id, _inst, dept_id in sh["doctors"]}
    base = [t[5] for t in tests]
    weights_by_dept = {}
    for dept_id, name in dept_name.items():
        w = list(base)
        for test_name in DEPARTMENT_FOCUS.get(name, []):
            w[test_ids.index(id_by_name[test_name])] *= FOCUS_BOOST
        weights_by_dept[dept_id] = w

    # Kronik sapmalar: hasta ilk tahlilinde belirlenir, sonra hep aynı kalır.
    chronic = {}

    def chronic_shift(patient_id):
        if patient_id not in chronic:
            shifts = {}
            if rng.random() < CHRONIC_PATIENT_RATIO:
                for test_id in rng.sample(test_ids, k=rng.choice((1, 2))):
                    shifts[test_id] = rng.choice((-1, 1)) * CHRONIC_SHIFT
            chronic[patient_id] = shifts
        return chronic[patient_id]

    for visit_id, patient_id, doctor_id, visit_date in visits:
        k = min(_poisson(rng, mean_per_visit), MAX_TESTS_PER_VISIT)
        if k == 0:
            continue
        weights = weights_by_dept.get(doctor_dept.get(doctor_id), base)
        chosen = set()
        while len(chosen) < k:
            chosen.add(rng.choices(test_ids, weights=weights, k=1)[0])

        visit_dt = _as_datetime(visit_date)
        shifts = chronic_shift(patient_id)
        for test_id in sorted(chosen):
            _tid, _name, ref_min, ref_max, decimals, _w = by_id[test_id]
            half = (ref_max - ref_min) / 2
            center = ref_min + half + shifts.get(test_id, 0.0) * half
            value = rng.gauss(center, half / NORMAL_SPREAD)
            value = round(max(value, 0.0), decimals)
            # Sonuç, muayeneden 30 dakika - 6 saat sonra çıkar.
            result_dt = visit_dt + timedelta(minutes=rng.randint(30, 360))
            ctx.emit("LabResult", (ctx.next_id("LabResult"), visit_id, test_id,
                                   value, fmt_ts(result_dt)))


# ---------------------------------------------------------------------------
# DataShare
# ---------------------------------------------------------------------------
def _generate_data_shares(ctx, rng, now):
    sh = ctx.shared
    doctor_ids = [d[0] for d in sh["doctors"]]
    demo_patient = sh["demo_users"]["HASTA"]
    demo_doctor = sh["demo_users"]["DOKTOR"]

    # Doktor popülerliği: bazı doktorlar çok izin alır, ~%10'u hiç almaz.
    doctor_weights = [0.0 if rng.random() < NO_SHARE_DOCTOR_RATIO else rng.paretovariate(1.5)
                      for _ in doctor_ids]

    def emit_share(patient_id, doctor_id, scope, granted, days):
        ctx.emit("DataShare", (ctx.next_id("DataShare"), patient_id, doctor_id, scope,
                               fmt_ts(granted), fmt_ts(granted + timedelta(days=days))))

    def random_granted_at():
        if rng.random() < RECENT_SHARE_RATIO:
            days_ago = rng.uniform(0.5, 30)
        else:
            days_ago = rng.uniform(30, SHARE_HISTORY_DAYS)
        granted = now - timedelta(days=days_ago)
        return granted.replace(hour=rng.randint(8, 22), minute=rng.randint(0, 59), second=0,
                               microsecond=0)

    # --- Demo hesapları (sabit, ekranlar boş görünmesin) ---
    others = [d for d in doctor_ids if d != demo_doctor]
    emit_share(demo_patient, demo_doctor, "TUMU", now - timedelta(days=5) + timedelta(hours=10), 90)
    emit_share(demo_patient, others[0], "TAHLIL", now - timedelta(days=20) + timedelta(hours=14), 30)
    # süresi dolmuş bir izin (listede "süresi doldu" olarak görünür)
    emit_share(demo_patient, others[-1], "RECETE", now - timedelta(days=200) + timedelta(hours=9), 30)

    patients = [p for p in sh["patients"] if p != demo_patient]
    demo_doctor_patients = set(rng.sample(patients, k=min(DEMO_DOCTOR_EXTRA_SHARES, len(patients))))
    for patient_id in sorted(demo_doctor_patients):
        granted = now - timedelta(days=rng.uniform(1, 25))
        granted = granted.replace(second=0, microsecond=0)
        emit_share(patient_id, demo_doctor, _weighted(rng, SCOPES), granted, 90)

    # --- Diğer hastalar ---
    eligible = sum(1 for w in doctor_weights if w > 0)
    for patient_id in patients:
        if rng.random() >= SHARE_PATIENT_RATIO:
            continue
        # Demo doktoruna zaten izin vermiş hasta, ona ikinci kez izin vermez.
        exclude = {demo_doctor} if patient_id in demo_doctor_patients else set()
        n = min(_weighted(rng, SHARES_PER_PATIENT), eligible - len(exclude))
        chosen = set()
        while len(chosen) < n:
            doctor_id = rng.choices(doctor_ids, weights=doctor_weights, k=1)[0]
            if doctor_id not in exclude:
                chosen.add(doctor_id)
        for doctor_id in sorted(chosen):
            emit_share(patient_id, doctor_id, _weighted(rng, SCOPES), random_granted_at(),
                       _weighted(rng, DURATIONS_DAYS))
