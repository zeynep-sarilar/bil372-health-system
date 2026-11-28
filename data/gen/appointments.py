"""
Randevu veri üreticisi: DoctorSchedule (slotlar) ve Appointment.

core.py'den sonra çalışır; ondan şunları kullanır:
    ctx.doctors, ctx.no_show_rate_by_department, ctx.patient_ids,
    ctx.patients_by_family_doctor, ctx.family_department_id, ctx.demo_ids, ctx.ref_date

Model (raporda "Veri yükleme" bölümüne aktarılacak):
  - Her doktorun haftada 1-3 poliklinik günü vardır (aile hekimleri her iş günü).
    O günlerde sabah (09:00) ya da öğleden sonra (13:30) başlayan, 15 dakikalık
    8-16 slotluk bir oturum açılır. Resmî tatillerde slot açılmaz.
  - Geçmiş slotlar (ref_date'ten önce): doktorun popülerliğine göre dolu/boş.
    Dolu slotta randevu ya IPTAL edilir (bir kısmı başka hastaya yeniden verilir)
    ya da GELMEDI / TAMAMLANDI olur. GELMEDI olasılığı = poliklinik oranı + doktor sapması
    -> Q2'de bazı poliklinikler %20'yi geçer.
  - Gelecek slotlar: yakın günler daha dolu; durum ALINDI ya da IPTAL.
  - is_available = slotta aktif (IPTAL olmayan) randevu yok.
    Bir slotta en fazla bir aktif randevu olur (uq_appointment_active_slot ile uyumlu).

Delfin'in visits.py'si için çıktı:
    ctx.completed_appointments = [(appointment_id, patient_id, doctor_id, institution_id, slot_start), ...]

Tek başına çalıştırma (core.py'yi de çalıştırır):
    python3 data/gen/appointments.py --scale small --out data/out
"""

import csv
import itertools
import os
from datetime import date, datetime, time, timedelta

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
BOOKING_LEAD_DAYS = (0, 30)       # randevu, slottan kaç gün önce alınmış
DEMO_PATIENT_WEIGHT = 10          # demo hastası ortalamadan çok randevu alsın (ekran dolu görünsün)


def _write_csv(out_dir, table, header, rows):
    path = os.path.join(out_dir, f"{table.lower()}.csv")
    with open(path, "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(rows)


def _ts(dt):
    return dt.isoformat(sep=" ") if dt is not None else None


def _weighted(rng, pairs):
    values, weights = zip(*pairs)
    return rng.choices(values, weights=weights, k=1)[0]


def generate(ctx):
    rng = ctx.rng
    now = datetime.combine(ctx.ref_date, time(0, 0))
    start_day, end_day = PERIODS[ctx.scale]
    family_dept = ctx.family_department_id

    # Hasta seçimi: bazı hastalar sık randevu alır (kronik hasta), çoğu az.
    # cum_weights önceden hesaplanır -> 400k seçim hızlı olur.
    patient_ids = ctx.patient_ids
    weights = [rng.paretovariate(2.0) for _ in patient_ids]
    weights[patient_ids.index(ctx.demo_ids["HASTA"])] = DEMO_PATIENT_WEIGHT
    cum_weights = list(itertools.accumulate(weights))

    def pick_patient(doctor_id, dept_id, exclude=None):
        while True:
            own = ctx.patients_by_family_doctor.get(doctor_id)
            if dept_id == family_dept and own and rng.random() < FAMILY_OWN_PATIENT:
                pid = rng.choice(own)
            else:
                pid = rng.choices(patient_ids, cum_weights=cum_weights, k=1)[0]
            if pid != exclude:
                return pid

    days = [start_day + timedelta(days=i) for i in range((end_day - start_day).days + 1)]
    work_days = [d for d in days if d.weekday() < 5 and d not in HOLIDAYS]

    slots = []          # (slot_id, doctor_id, slot_start, slot_end, is_available)
    appointments = []   # (appointment_id, patient_id, slot_id, status, created_at, cancelled_at)
    completed = []
    slot_ids = itertools.count(1)
    appt_ids = itertools.count(1)

    def booking_time(slot_start, not_before=None):
        """Randevunun alındığı an: slottan 0-30 gün önce, ama 'bugün'den ve not_before'dan sonra değil."""
        lo = slot_start - timedelta(days=BOOKING_LEAD_DAYS[1])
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

    for doctor_id, institution_id, dept_id in ctx.doctors:
        # --- Doktorun çalışma düzeni ---
        if dept_id == family_dept:
            weekdays = {0, 1, 2, 3, 4}
        else:
            weekdays = set(rng.sample(range(5), _weighted(rng, DAYS_PER_WEEK)))
        session_start = {wd: rng.choice(SESSION_STARTS) for wd in weekdays}
        n_slots = rng.randint(*SLOTS_PER_SESSION)
        occupancy = rng.uniform(*PAST_OCCUPANCY)
        base_rate = ctx.no_show_rate_by_department[dept_id]
        no_show = min(max(base_rate + rng.uniform(-DOCTOR_NO_SHOW_SPREAD, DOCTOR_NO_SHOW_SPREAD), 0.0), 1.0)

        for day in work_days:
            if day.weekday() not in weekdays:
                continue
            first = datetime.combine(day, session_start[day.weekday()])
            for k in range(n_slots):
                s_start = first + timedelta(minutes=SLOT_MINUTES * k)
                s_end = s_start + timedelta(minutes=SLOT_MINUTES)
                slot_id = next(slot_ids)
                past = s_start < now

                if past:
                    booked = rng.random() < occupancy
                else:
                    days_ahead = (s_start - now).days
                    booked = rng.random() < max(0.20, 0.95 - 0.02 * days_ahead)

                active = False
                if booked:
                    pid = pick_patient(doctor_id, dept_id)
                    created = booking_time(s_start)
                    if rng.random() < CANCEL_RATE:
                        cancelled = cancel_time(created, s_start)
                        appointments.append((next(appt_ids), pid, slot_id, "IPTAL", _ts(created), _ts(cancelled)))
                        if rng.random() < REBOOK_RATE and cancelled < s_start - timedelta(minutes=30):
                            # İptal edilen slot başka bir hastaya yeniden verilir.
                            pid = pick_patient(doctor_id, dept_id, exclude=pid)
                            created = booking_time(s_start, not_before=cancelled)
                            active = True
                    else:
                        active = True

                    if active:
                        if past:
                            status = "GELMEDI" if rng.random() < no_show else "TAMAMLANDI"
                        else:
                            status = "ALINDI"
                        a_id = next(appt_ids)
                        appointments.append((a_id, pid, slot_id, status, _ts(created), None))
                        if status == "TAMAMLANDI":
                            completed.append((a_id, pid, doctor_id, institution_id, s_start))

                slots.append((slot_id, doctor_id, _ts(s_start), _ts(s_end), "f" if active else "t"))

    _write_csv(ctx.out_dir, "DoctorSchedule",
               ["slot_id", "doctor_id", "slot_start", "slot_end", "is_available"], slots)
    _write_csv(ctx.out_dir, "Appointment",
               ["appointment_id", "patient_id", "slot_id", "status", "created_at", "cancelled_at"], appointments)

    ctx.completed_appointments = completed

    return {"DoctorSchedule": len(slots), "Appointment": len(appointments),
            "  (TAMAMLANDI)": len(completed)}


if __name__ == "__main__":
    import argparse
    import random
    import sys
    from types import SimpleNamespace

    sys.path.insert(0, os.path.dirname(__file__))
    import core

    p = argparse.ArgumentParser(description="core + randevu tablolarını üretir (tek başına test için).")
    p.add_argument("--scale", choices=core.SCALES, default="small")
    p.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "out"))
    p.add_argument("--seed", type=int, default=372)
    a = p.parse_args()
    ctx = SimpleNamespace(rng=random.Random(a.seed), scale=a.scale, out_dir=a.out)
    counts = core.generate(ctx)
    counts.update(generate(ctx))
    for table, n in counts.items():
        print(f"{table:<22} {n:>8}")
