"""
Randevu verisi: DoctorSchedule + Appointment.          Sahibi: Zeynep

YAPILACAK. Şu an hiç satır üretmiyor; çatı bu haliyle de çalışır
(CSV'ler yalnızca başlık satırıyla yazılır, load.sql boş tabloyu yükler).

Girdi (ctx.shared, core.py'den):
  doctors  : [(person_id, institution_id, department_id)]
  patients : [person_id, ...]

Üretilecekler:
  * DoctorSchedule: doktor başına geçmiş + gelecek günlerde 15/20 dk'lık slotlar.
    slot_id = ctx.next_id("DoctorSchedule"); is_available, slotta aktif
    (iptal edilmemiş) randevu yoksa True olmalı.
  * Appointment: toplam yaklaşık ctx.scale["appointments"] satır.
    - Geçmiş slotlar: TAMAMLANDI (çoğunluk), GELMEDI, IPTAL
    - Gelecek slotlar: ALINDI veya IPTAL
    - GELMEDI oranı poliklinikten polikliniğe değişmeli; bazıları %20'yi geçmeli (Q2).
    - IPTAL ise cancelled_at dolu, değilse None (CHECK kısıtı).
    - Bir slotta en fazla bir iptal edilmemiş randevu (partial unique index).
  * İpucu: demo hesapları (ctx.shared["demo_users"]) için de birkaç randevu üretin,
    uygulamada giriş yapınca boş ekran görülmesin.

ctx.shared'e bırakılacak:
  completed_appointments : [(appointment_id, patient_id, doctor_id, institution_id,
                             slot_start)]   # TAMAMLANDI olanlar, visits.py kullanır
"""


def generate(ctx):
    rng = ctx.rng_for("appointments")  # noqa: F841  (modül kendi rng'sini kullanır)
    ctx.shared["completed_appointments"] = []
