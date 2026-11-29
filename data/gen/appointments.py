"""
Randevu verisi: DoctorSchedule + Appointment.                     Sahibi: Zeynep

Girdi (ctx.shared, core.py'den):
  doctors, patients, demo_users, family_department_id, no_show_rate_by_department,
  patients_by_family_doctor, ref_date

Model (raporda "Veri yükleme" bölümüne aktarılacak):
  - Her doktorun haftada 1-3 poliklinik günü vardır (aile hekimleri her iş günü).
    O günlerde sabah (09:00) ya da öğleden sonra (13:30) başlayan, 15 dakikalık
    8-16 slotluk bir oturum açılır. Resmî tatillerde slot açılmaz.
  - Doktor bazı poliklinik günlerinde oturum açmaz (izin, ameliyat, nöbet). Bu olasılık,
    toplam randevu sayısı ctx.scale["appointments"] hedefine yaklaşacak şekilde ayarlanır.
  - Geçmiş slotlar (ref_date'ten önce): doktorun popülerliğine göre dolu/boş.
    Dolu slottaki randevu ya IPTAL edilir (bir kısmı başka hastaya yeniden verilir)
    ya da GELMEDI / TAMAMLANDI olur. GELMEDI olasılığı = poliklinik oranı + doktor sapması
    -> Q2'de bazı poliklinikler %20'yi geçer.
  - Gelecek slotlar: yakın günler daha dolu; durum ALINDI ya da IPTAL.
  - is_available = slotta aktif (IPTAL olmayan) randevu yok.
    Bir slotta en fazla bir aktif randevu olur (uq_appointment_active_slot ile uyumlu).

ctx.shared'e bıraktıkları:
  completed_appointments : [(appointment_id, patient_id, doctor_id, institution_id,
                             slot_start)]   # TAMAMLANDI olanlar, visits.py kullanır
"""

import itertools
from datetime import date, datetime, time, timedelta

from .common import fmt_ts

SLOT_MINUTES = 15

PERIODS = {
    "small": (date(2026, 9, 1), date(2026, 12, 31)),
    "full":  (date(2026, 1, 1), date(2026, 12, 31)),
}

# 2026 resmî tatilleri (dini bayram tarihleri yaklaşık).
HOLIDAYS = {
    date(2026, 1, 1), date(2026, 3, 20), date(2026, 3, 21), date(2026, 3, 22),
    date(2026, 4, 23), date(2026, 5, 1), date(2026, 5, 19),
    date(2026, 5, 27), date(2026, 5, 28), date(2026, 5, 29), date(2026, 5, 30),
    date(2026, 7, 15), date(2026, 8, 30), date(2026, 10, 29),
}

SESSION_STARTS = (time(9, 0), time(13, 30))
DAYS_PER_WEEK = [(1, 25), (2, 45), (3, 30)]   # uzman doktorların haftalık poliklinik günü
SLOTS_PER_SESSION = (8, 16)

PAST_OCCUPANCY = (0.70, 0.97)     # doktor popülerliği: geçmiş slotların dolu olma olasılığı
CANCEL_RATE = 0.08                # dolu slottaki randevunun iptal edilme olasılığı
REBOOK_RATE = 0.50                # iptal edilen slotun başka hastaya yeniden verilmesi
DOCTOR_NO_SHOW_SPREAD = 0.03      # doktor bazında GELMEDI oranı sapması (±)
FAMILY_OWN_PATIENT = 0.80         # aile hekimi randevusunun kendi kayıtlı hastasından olma olasılığı
BOOKING_LEAD_DAYS = 30            # randevu, slottan en fazla kaç gün önce alınmış
DEMO_PATIENT_WEIGHT = 10          # demo hastası ortalamadan çok randevu alsın (ekran dolu görünsün)


def _weighted(rng, pairs):
    values, weights = zip(*pairs)
    return rng.choices(values, weights=weights, k=1)[0]


def _future_occupancy(days_ahead):
    return max(0.20, 0.95 - 0.02 * days_ahead)


def generate(ctx):
    rng = ctx.rng_for("appointments")
    sh = ctx.shared
    now = datetime.combine(sh["ref_date"], time(0, 0))
    family_dept = sh["family_department_id"]
    start_day, end_day = PERIODS[ctx.scale_name]
    work_days = [start_day + timedelta(days=i) for i in range((end_day - start_day).days + 1)]
    work_days = [d for d in work_days if d.weekday() < 5 and d not in HOLIDAYS]

    # --- Hasta seçimi: bazı hastalar sık randevu alır (kronik hasta), çoğu az ---
    patient_ids = sh["patients"]
    weights = [rng.paretovariate(2.0) for _ in patient_ids]
    weights[patient_ids.index(sh["demo_users"]["HASTA"])] = DEMO_PATIENT_WEIGHT
    cum_weights = list(itertools.accumulate(weights))       # 300k+ seçim için önceden hesaplanır
    own_patients = sh["patients_by_family_doctor"]

    def pick_patient(doctor_id, dept_id, exclude=None):
        while True:
            own = own_patients.get(doctor_id)
            if dept_id == family_dept and own and rng.random() < FAMILY_OWN_PATIENT:
                pid = rng.choice(own)
            else:
                pid = rng.choices(patient_ids, cum_weights=cum_weights, k=1)[0]
            if pid != exclude:
                return pid

    # --- 1. Doktorların çalışma düzeni ---
    plans = []
    for doctor_id, institution_id, dept_id in sh["doctors"]:
        if dept_id == family_dept:
            weekdays = {0, 1, 2, 3, 4}
        else:
            weekdays = set(rng.sample(range(5), _weighted(rng, DAYS_PER_WEEK)))
        base_rate = sh["no_show_rate_by_department"][dept_id]
        plans.append(dict(
            doctor_id=doctor_id, institution_id=institution_id, dept_id=dept_id,
            weekdays=weekdays,
            session_start={wd: rng.choice(SESSION_STARTS) for wd in weekdays},
            n_slots=rng.randint(*SLOTS_PER_SESSION),
            occupancy=rng.uniform(*PAST_OCCUPANCY),
            no_show=min(max(base_rate + rng.uniform(-DOCTOR_NO_SHOW_SPREAD, DOCTOR_NO_SHOW_SPREAD), 0.0), 1.0),
        ))

    # --- 2. Hedefe göre oturum açma olasılığı ---
    # Her oturum açılsaydı beklenen randevu sayısı; hedef bundan azsa bazı günler boş kalır.
    rebook_factor = 1 + CANCEL_RATE * REBOOK_RATE
    expected = 0.0
    for p in plans:
        for day in work_days:
            if day.weekday() in p["weekdays"]:
                past = datetime.combine(day, time(0, 0)) < now
                occ = p["occupancy"] if past else _future_occupancy((day - now.date()).days)
                expected += p["n_slots"] * occ * rebook_factor
    session_prob = min(1.0, ctx.scale["appointments"] / expected)

    def booking_time(slot_start, not_before=None):
        """Randevunun alındığı an: slottan 0-30 gün önce; 'bugün'den ve not_before'dan sonra değil."""
        lo = slot_start - timedelta(days=BOOKING_LEAD_DAYS)
        if not_before is not None:
            lo = max(lo, not_before)
        hi = min(slot_start - timedelta(minutes=30), now)
        if hi <= lo:
            return hi
        return lo + timedelta(seconds=rng.randint(0, int((hi - lo).total_seconds())))

    def cancel_time(created_at, slot_start):
        hi = min(slot_start, now)
        if hi <= created_at:
            return created_at
        return created_at + timedelta(seconds=rng.randint(1, int((hi - created_at).total_seconds())))

    def new_appointment(pid, slot_id, status, created, cancelled=None):
        a_id = ctx.next_id("Appointment")
        ctx.emit("Appointment", (a_id, pid, slot_id, status, fmt_ts(created),
                                 fmt_ts(cancelled) if cancelled else None))
        return a_id

    # --- 3. Slotlar ve randevular ---
    completed = []
    for p in plans:
        doctor_id, dept_id = p["doctor_id"], p["dept_id"]
        for day in work_days:
            if day.weekday() not in p["weekdays"] or rng.random() >= session_prob:
                continue
            first = datetime.combine(day, p["session_start"][day.weekday()])
            for k in range(p["n_slots"]):
                s_start = first + timedelta(minutes=SLOT_MINUTES * k)
                slot_id = ctx.next_id("DoctorSchedule")
                past = s_start < now
                occ = p["occupancy"] if past else _future_occupancy((s_start - now).days)

                active = False
                if rng.random() < occ:
                    pid = pick_patient(doctor_id, dept_id)
                    created = booking_time(s_start)
                    if rng.random() < CANCEL_RATE:
                        cancelled = cancel_time(created, s_start)
                        new_appointment(pid, slot_id, "IPTAL", created, cancelled)
                        if rng.random() < REBOOK_RATE and cancelled < s_start - timedelta(minutes=30):
                            # İptal edilen slot başka bir hastaya yeniden verilir.
                            pid = pick_patient(doctor_id, dept_id, exclude=pid)
                            created = booking_time(s_start, not_before=cancelled)
                            active = True
                    else:
                        active = True

                    if active:
                        if past:
                            status = "GELMEDI" if rng.random() < p["no_show"] else "TAMAMLANDI"
                        else:
                            status = "ALINDI"
                        a_id = new_appointment(pid, slot_id, status, created)
                        if status == "TAMAMLANDI":
                            completed.append((a_id, pid, doctor_id, p["institution_id"], s_start))

                ctx.emit("DoctorSchedule", (slot_id, doctor_id, fmt_ts(s_start),
                                            fmt_ts(s_start + timedelta(minutes=SLOT_MINUTES)),
                                            not active))

    sh["completed_appointments"] = completed
