-- =========================================================
-- Randevu modülü — indeksli / indekssiz performans karşılaştırması
-- Sahip: Zeynep
--
-- Çalıştırma (çıktı dosyaya kaydedilir):
--   psql -d bil372 -f db/perf/appointment_index_perf.sql > db/perf/appointment_index_perf.out.txt
--
-- Yöntem:
--   Her sorgu önce indeksle, sonra indeks kaldırılmış hâlde EXPLAIN (ANALYZE, BUFFERS)
--   ile çalıştırılır. İndeks şu şekilde kaldırılır:
--       BEGIN;  DROP INDEX ...;  EXPLAIN ...;  ROLLBACK;
--   PostgreSQL'de DDL (DROP INDEX dahil) transaction'a dahildir: ROLLBACK indeksi geri
--   getirir, yeniden oluşturmak gerekmez ve yalnızca test edilen indeks devre dışı kalır.
--   (Not: DROP INDEX tabloyu ROLLBACK'e kadar kilitler; test sırasında uygulama bekler.)
--
-- Neden Q1/Q2 değil de bu sorgular?
--   Q1 ve Q2 randevuların %86-92'sini okur. Bu kadar düşük seçicilikte tabloyu baştan
--   sona okumak (Seq Scan) indeksten ucuzdur ve PostgreSQL indeksi bilerek kullanmaz;
--   indeksli/indekssiz süreleri aynıdır. İndeksin etkisi, büyük tablodan az satır seçen
--   sorgularda görülür: uygulamanın "Randevularım" ve "Günlük Randevular" sayfaları.
--
-- Örnek kişiler veri üreticinin demo hesaplarıdır (sabit seed ile her kurulumda aynı).
-- =========================================================

\set ON_ERROR_STOP on
\pset pager off

SELECT person_id AS demo_patient FROM Person WHERE email = 'hasta@demo.test'  \gset
SELECT person_id AS demo_doctor  FROM Person WHERE email = 'doktor@demo.test' \gset
-- Demo doktorunun 16 Kasım 2026'dan sonraki ilk poliklinik günü
SELECT min(slot_start)::date AS demo_day
FROM DoctorSchedule
WHERE doctor_id = :demo_doctor AND slot_start >= DATE '2026-11-16' \gset

\echo 'demo_patient =' :demo_patient ', demo_doctor =' :demo_doctor ', demo_day =' :demo_day

-- Ölçülen sorgular geçici view olarak tanımlanır: metin tek yerde durur, ısınma ve
-- ölçüm aynı sorguyu çalıştırır. PostgreSQL view'ı sorgunun içine açtığı (inline) için
-- plan, sorgu doğrudan yazılmış gibi aynıdır. TEMP view oturum bitince kendiliğinden silinir.
--
-- Isınma: her ölçümden önce sorgu bir kez çalıştırılır (SELECT count(*) FROM ...).
-- Böylece tablo ve indeks sayfaları önbellekte olur; ilk ölçüm diskten, ikincisi
-- bellekten okuyup karşılaştırmayı bozmaz.

-- =========================================================
-- P1 — "Randevularım" (hasta): bir hastanın tüm randevuları
-- Test edilen indeks: idx_appointment_patient_status (patient_id, status)
-- =========================================================
CREATE TEMP VIEW p1_my_appointments AS
SELECT a.appointment_id, s.slot_start, a.status,
       p.first_name, p.last_name, dep.name AS poliklinik
FROM Appointment a
JOIN DoctorSchedule s ON s.slot_id         = a.slot_id
JOIN Doctor d         ON d.person_id       = s.doctor_id
JOIN Person p         ON p.person_id       = d.person_id
JOIN Department dep   ON dep.department_id = d.department_id
WHERE a.patient_id = :demo_patient
ORDER BY s.slot_start DESC;

-- =========================================================
-- P2 — "Günlük Randevular" (doktor): bir doktorun bir günkü slotları ve aktif randevuları
-- Test edilen indeks: doctorschedule_doctor_id_slot_start_key
--   (UNIQUE (doctor_id, slot_start) kısıtının indeksi; kısıta ait olduğu için
--    DROP INDEX yerine ALTER TABLE ... DROP CONSTRAINT ile kaldırılır)
-- Appointment'a bağlanırken uq_appointment_active_slot (partial unique index) kullanılır:
-- sorgudaki "status <> 'IPTAL'" koşulu indeksin WHERE koşuluyla aynıdır.
-- =========================================================
CREATE TEMP VIEW p2_daily_schedule AS
SELECT s.slot_start, s.is_available, a.appointment_id, a.status,
       p.first_name, p.last_name
FROM DoctorSchedule s
LEFT JOIN Appointment a ON a.slot_id   = s.slot_id AND a.status <> 'IPTAL'
LEFT JOIN Person p      ON p.person_id = a.patient_id
WHERE s.doctor_id  = :demo_doctor
  AND s.slot_start >= :'demo_day'::date
  AND s.slot_start <  :'demo_day'::date + 1
ORDER BY s.slot_start;


\echo
\echo '========== P1 Randevularım — İNDEKSLİ =========='
SELECT count(*) AS isinma FROM p1_my_appointments;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p1_my_appointments;

\echo
\echo '========== P1 Randevularım — İNDEKSSİZ (DROP INDEX + ROLLBACK) =========='
BEGIN;
DROP INDEX idx_appointment_patient_status;
SELECT count(*) AS isinma FROM p1_my_appointments;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p1_my_appointments;
ROLLBACK;

\echo
\echo '========== P2 Günlük Randevular — İNDEKSLİ =========='
SELECT count(*) AS isinma FROM p2_daily_schedule;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p2_daily_schedule;

\echo
\echo '========== P2 Günlük Randevular — İNDEKSSİZ (DROP CONSTRAINT + ROLLBACK) =========='
BEGIN;
ALTER TABLE DoctorSchedule DROP CONSTRAINT doctorschedule_doctor_id_slot_start_key;
SELECT count(*) AS isinma FROM p2_daily_schedule;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p2_daily_schedule;
ROLLBACK;
