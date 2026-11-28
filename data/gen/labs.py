"""
Tahlil ve veri paylaşım verisi: LabTest, LabResult, DataShare.   Sahibi: İpek

YAPILACAK. Şu an hiç satır üretmiyor.

Girdi (ctx.shared):
  visits   : [(visit_id, patient_id, doctor_id, visit_date)]   # visits.py'den
  patients, doctors                                          # core.py'den

Üretilecekler:
  * LabTest: tahlil kataloğu (birim + referans aralığı, ref_min <= ref_max).
  * LabResult: muayene başına ortalama ctx.scale["lab_results_per_visit"] sonuç,
    toplam >= 250.000. Bir kısmı referans aralığı dışında olmalı (Q4).
  * DataShare: hastaların bir kısmı doktorlara süreli izin vermiş olsun;
    bir kısmı son 30 gün içinde (Q5). scope IN ('TUMU','MUAYENE','RECETE','TAHLIL'),
    expires_at > granted_at.
"""


def generate(ctx):
    rng = ctx.rng_for("labs")  # noqa: F841
