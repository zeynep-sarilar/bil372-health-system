-- =========================================================
-- Q1 — Doktor başına aylık randevu sayısı ve poliklinik içi sıralama
-- Sahip: Zeynep (Randevu modülü)
-- Ara rapor Bölüm 9, madde 1
--
-- Soru: Her ay, her poliklinikte en çok randevusu olan ilk 3 doktor kim?
--
-- Tasarım kararları:
--   * İptal edilen randevular sayılmaz (status <> 'IPTAL'). İptal edilen slotların
--     bir kısmı başka hastaya yeniden verildiği için iptaller sayılırsa aynı slot
--     iki kez sayılır ve doktorun iş yükü şişer.
--   * "Ay", muayenenin yapılacağı tarihe göre belirlenir (DoctorSchedule.slot_start),
--     randevunun alındığı tarihe (Appointment.created_at) göre değil.
--   * RANK() poliklinik içinde yapılır (PARTITION BY ay, poliklinik). Her iş günü
--     poliklinik yapan aile hekimini haftada 1-3 gün çalışan bir uzmanla kıyaslamak
--     anlamsız olurdu.
--   * RANK() eşit sayıda randevusu olan doktorlara aynı sırayı verir; bu yüzden bir
--     poliklinikte ayın "ilk 3"ünde 3'ten fazla doktor çıkabilir.
--
-- Non-trivial öğeler: 5 tablo JOIN (Appointment, DoctorSchedule, Doctor, Department,
-- Person), GROUP BY, window function (RANK), subquery (CTE + dış sorguda rnk filtresi;
-- window function sonucu WHERE'de doğrudan kullanılamadığı için gerekli).
--
-- Çalıştırma: psql -d bil372 -f db/queries/q1_doctor_monthly_rank.sql
-- =========================================================

WITH monthly AS (
    -- 1. adım: doktor × ay başına randevu sayısı
    SELECT s.doctor_id,
           d.department_id,
           date_trunc('month', s.slot_start)::date AS month,
           COUNT(*)                                AS appointment_count
    FROM Appointment a
    JOIN DoctorSchedule s ON s.slot_id   = a.slot_id
    JOIN Doctor d         ON d.person_id = s.doctor_id
    WHERE a.status <> 'IPTAL'
    GROUP BY s.doctor_id, d.department_id, date_trunc('month', s.slot_start)
),
ranked AS (
    -- 2. adım: her ay, her poliklinik içinde sıralama
    SELECT m.*,
           RANK() OVER (PARTITION BY m.month, m.department_id
                        ORDER BY m.appointment_count DESC) AS rnk
    FROM monthly m
)
SELECT to_char(r.month, 'YYYY-MM')                       AS ay,
       dep.name                                          AS poliklinik,
       concat_ws(' ', doc.title, p.first_name, p.last_name) AS doktor,
       r.appointment_count                               AS randevu_sayisi,
       r.rnk                                             AS sira
FROM ranked r
JOIN Department dep ON dep.department_id = r.department_id
JOIN Doctor doc     ON doc.person_id     = r.doctor_id
JOIN Person p       ON p.person_id       = r.doctor_id
WHERE r.rnk <= 3
ORDER BY r.month, dep.name, r.rnk, doktor;
