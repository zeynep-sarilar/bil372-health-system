"""
Muayene, tanı ve reçete verisi: Visit, Diagnosis, Medicine, Prescription,
PrescriptionItem.                                           Sahibi: Delfin

YAPILACAK. Şu an hiç satır üretmiyor.

Girdi (ctx.shared):
  completed_appointments : [(appointment_id, patient_id, doctor_id, institution_id,
                             slot_start)]   # appointments.py'den

Üretilecekler:
  * Visit: her TAMAMLANDI randevu için bir satır (appointment_id UNIQUE).
    patient_id/doctor_id/institution_id randevudakiyle aynı olmalı
    (trg_visit_consistency denetler). visit_date = slot_start.
  * Diagnosis: muayene başına 1-2 tanı (ICD-10 kodları), toplam >= 250.000.
  * Medicine: ilaç kataloğu (birkaç yüz satır yeterli).
  * Prescription + PrescriptionItem: muayenelerin bir kısmına reçete.
    Bazı doktorlar HİÇ reçete yazmamış olmalı (Q3).

ctx.shared'e bırakılacak:
  visits : [(visit_id, patient_id, doctor_id, visit_date)]   # labs.py kullanır
"""


def generate(ctx):
    rng = ctx.rng_for("visits")  # noqa: F841
    ctx.shared["visits"] = []
