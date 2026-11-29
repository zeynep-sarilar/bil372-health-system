-- =========================================================
-- Q3 indeks performans karşılaştırması                (Delfin)
-- Kullanım (repo kökünden, --scale full veriyle):
--   psql -U postgres -d bil372 -f db/perf/q3_explain.sql > db/perf/q3_explain.txt
--
-- 1) İndeksler varken EXPLAIN (ANALYZE, BUFFERS)
-- 2) Aynı sorgu, Q3'ün kullandığı iki indeks DROP edilmişken.
--    DROP INDEX bir transaction içinde yapılır ve sonda ROLLBACK edilir:
--    indeksler geri gelir, veritabanı değişmez.
-- Önce sorgu bir kez çalıştırılır (ısınma), böylece iki ölçüm de veri
-- önbellekteyken alınır ve yalnızca indeksin etkisi karşılaştırılır.
-- =========================================================

\pset pager off
-- Sorgu metni dosyadan okunur; böylece EXPLAIN edilen sorgu Q3 dosyasıyla birebir aynıdır.
\set q3 `cat db/queries/q3_doctors_without_prescriptions.sql`
\o /dev/null
:q3
\o

\echo '=================== 1) İNDEKSLİ ==================='
\echo 'idx_visit_doctor_date ON Visit (doctor_id, visit_date)'
\echo 'idx_prescription_visit ON Prescription (visit_id)'
EXPLAIN (ANALYZE, BUFFERS, COSTS) :q3

BEGIN;
DROP INDEX idx_visit_doctor_date;
DROP INDEX idx_prescription_visit;

\echo '=================== 2) İNDEKSSİZ =================='
EXPLAIN (ANALYZE, BUFFERS, COSTS) :q3

ROLLBACK;
\echo 'İndeksler geri alındı (ROLLBACK).'
