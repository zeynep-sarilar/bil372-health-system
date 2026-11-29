-- =========================================================
-- Tahlil modülü — indeksli / indekssiz performans karşılaştırması ve sorgu maliyeti
-- Sahip: İpek
--
-- Çalıştırma (tam ölçekte veri yüklendikten sonra; çıktı dosyaya kaydedilir):
--   psql -d bil372 -f db/perf/lab_index_perf.sql > db/perf/lab_index_perf.out.txt
--
-- Yöntem (appointment_index_perf.sql ile aynı):
--   Her sorgu önce indeksle, sonra indeks kaldırılmış hâlde EXPLAIN (ANALYZE, BUFFERS)
--   ile çalıştırılır. İndeks BEGIN; DROP INDEX ...; EXPLAIN ...; ROLLBACK; ile kaldırılır:
--   PostgreSQL'de DDL transaction'a dahildir, ROLLBACK indeksi geri getirir.
--   Her ölçümden önce sorgu bir kez çalıştırılır (ısınma), sayfalar önbellekte olur.
--
-- Test edilen indeksler (02_indexes.sql, Tahlil bölümü):
--   P3: idx_labresult_visit      ON LabResult (visit_id)
--   P4: idx_labresult_test_date  ON LabResult (test_id, result_date)
--
-- Sorgu maliyeti (Q4, Q5): indeks karşılaştırması yapılmaz. Q4'ün ilk adımı tüm tahlil
-- sonuçlarını okur (seçicilik %100); bu durumda tabloyu baştan sona okumak (Seq Scan)
-- indeksten ucuzdur ve planlayıcı indeksi bilerek kullanmaz. Q4'ün son adımı (LATERAL)
-- ise yalnızca 100 hasta için indeksleri kullanır. Q5 küçük bir tabloyu (DataShare) okur.
-- İkisinin planı, maliyetin nereden geldiğini (Seq Scan, Hash Join, HashAggregate,
-- WindowAgg, Sort) göstermek için bir kez EXPLAIN (ANALYZE, BUFFERS) ile alınır.
--
-- Örnek kişi veri üreticinin demo hastasıdır (sabit seed ile her kurulumda aynı).
-- =========================================================

\set ON_ERROR_STOP on
\pset pager off

SELECT person_id AS demo_patient FROM Person WHERE email = 'hasta@demo.test' \gset
SELECT test_id AS hb_test FROM LabTest WHERE name = 'Hemoglobin' \gset
-- Son 30 gün: verideki en son tahlil tarihine göre (veri tarihi sabit olduğu için
-- LOCALTIMESTAMP yerine bu kullanılır; ölçüm her gün aynı satırları okur).
SELECT (max(result_date) - INTERVAL '30 days')::timestamp AS since FROM LabResult \gset

\echo 'demo_patient =' :demo_patient ', hb_test =' :hb_test ', since =' :'since'
SELECT count(*) AS labresult_satir FROM LabResult;

-- =========================================================
-- P3 — "Tahlil Sonuçlarım" (hasta): bir hastanın tüm tahlil sonuçları
-- Önce hastanın muayeneleri bulunur (idx_visit_patient_date), sonra her muayenenin
-- sonuçları LabResult'tan visit_id ile çekilir. Test edilen: idx_labresult_visit.
-- İndeks yokken LabResult'ın tamamı okunmak zorundadır (Seq Scan + Hash Join).
-- =========================================================
CREATE TEMP VIEW p3_my_lab_results AS
SELECT r.result_id, r.result_date, t.name, r.result_value, t.unit, t.ref_min, t.ref_max
FROM Visit v
JOIN LabResult r ON r.visit_id = v.visit_id
JOIN LabTest t   ON t.test_id  = r.test_id
WHERE v.patient_id = :demo_patient
ORDER BY r.result_date DESC;

-- =========================================================
-- P4 — Bir tahlilin son 30 gündeki referans dışı sonuçları (Q4'ün dar kapsamlı hâli:
-- ör. "son bir ayda hemoglobini düşük çıkanlar"). Test edilen: idx_labresult_test_date.
-- (test_id, result_date) bileşik indeksi: önce test_id eşitliği, sonra tarih aralığı;
-- 300.000 satırdan yalnızca bir tahlilin son 30 günü okunur.
-- =========================================================
CREATE TEMP VIEW p4_recent_out_of_range AS
SELECT r.result_id, r.result_date, r.result_value, v.patient_id
FROM LabResult r
JOIN LabTest t ON t.test_id  = r.test_id
JOIN Visit v   ON v.visit_id = r.visit_id
WHERE r.test_id = :hb_test
  AND r.result_date >= :'since'::timestamp
  AND (r.result_value < t.ref_min OR r.result_value > t.ref_max)
ORDER BY r.result_date DESC;


\echo
\echo '========== P3 Tahlil Sonuçlarım — İNDEKSLİ =========='
SELECT count(*) AS isinma FROM p3_my_lab_results;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p3_my_lab_results;

\echo
\echo '========== P3 Tahlil Sonuçlarım — İNDEKSSİZ (DROP INDEX + ROLLBACK) =========='
BEGIN;
DROP INDEX idx_labresult_visit;
SELECT count(*) AS isinma FROM p3_my_lab_results;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p3_my_lab_results;
ROLLBACK;

\echo
\echo '========== P4 Son 30 gün referans dışı (tek tahlil) — İNDEKSLİ =========='
SELECT count(*) AS isinma FROM p4_recent_out_of_range;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p4_recent_out_of_range;

\echo
\echo '========== P4 Son 30 gün referans dışı (tek tahlil) — İNDEKSSİZ (DROP INDEX + ROLLBACK) =========='
BEGIN;
DROP INDEX idx_labresult_test_date;
SELECT count(*) AS isinma FROM p4_recent_out_of_range;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM p4_recent_out_of_range;
ROLLBACK;

-- =========================================================
-- Q4 ve Q5 sorgu maliyeti: db/queries/ altındaki sorguların birebir aynısı
-- (dosyalarla aynı kalmalı; sorgu değişirse burası da güncellenir).
-- =========================================================
CREATE TEMP VIEW q4_cost AS
WITH per_patient AS (
    -- 1. adım: hasta başına toplam ve aralık dışı sonuç sayısı
    SELECT v.patient_id,
           COUNT(*)                                                    AS total_count,
           COUNT(*) FILTER (WHERE r.result_value < t.ref_min
                               OR r.result_value > t.ref_max)          AS out_count,
           MAX(r.result_date) FILTER (WHERE r.result_value < t.ref_min
                                         OR r.result_value > t.ref_max) AS last_out
    FROM LabResult r
    JOIN LabTest t ON t.test_id  = r.test_id
    JOIN Visit v   ON v.visit_id = r.visit_id
    GROUP BY v.patient_id
    HAVING COUNT(*) FILTER (WHERE r.result_value < t.ref_min
                               OR r.result_value > t.ref_max) >= 3
),
top_patients AS (
    -- 2. adım: en çok aralık dışı sonucu olan 100 hasta
    SELECT pp.*,
           ROUND(100.0 * pp.out_count / pp.total_count, 1) AS out_percent
    FROM per_patient pp
    ORDER BY pp.out_count DESC, out_percent DESC, pp.patient_id
    LIMIT 100
)
SELECT tp.patient_id                              AS hasta_id,
       concat_ws(' ', p.first_name, p.last_name)  AS hasta,
       pt.blood_type                              AS kan_grubu,
       tp.total_count                             AS toplam_sonuc,
       tp.out_count                               AS aralik_disi,
       tp.out_percent                             AS aralik_disi_yuzde,
       worst.test_name                            AS en_sik_aralik_disi_tahlil,
       tp.last_out::date                          AS son_aralik_disi
FROM top_patients tp
JOIN Patient pt ON pt.person_id = tp.patient_id
JOIN Person p   ON p.person_id  = tp.patient_id
CROSS JOIN LATERAL (
    -- 3. adım: bu hastanın en sık aralık dışı çıkan tahlili (eşitlikte ada göre)
    SELECT t2.name AS test_name
    FROM Visit v2
    JOIN LabResult r2 ON r2.visit_id = v2.visit_id
    JOIN LabTest t2   ON t2.test_id  = r2.test_id
    WHERE v2.patient_id = tp.patient_id
      AND (r2.result_value < t2.ref_min OR r2.result_value > t2.ref_max)
    GROUP BY t2.name
    ORDER BY COUNT(*) DESC, t2.name
    LIMIT 1
) worst
ORDER BY tp.out_count DESC, tp.out_percent DESC, tp.patient_id;

CREATE TEMP VIEW q5_cost AS
WITH recent AS (
    -- 1. adım: son 30 günde doktor başına alınan izin sayısı
    SELECT s.doctor_id,
           COUNT(*)                     AS share_count,
           COUNT(DISTINCT s.patient_id) AS patient_count
    FROM DataShare s
    WHERE s.granted_at >  LOCALTIMESTAMP - INTERVAL '30 days'
      AND s.granted_at <= LOCALTIMESTAMP
    GROUP BY s.doctor_id
)
SELECT RANK() OVER (ORDER BY r.share_count DESC)                AS genel_sira,
       RANK() OVER (PARTITION BY d.department_id
                    ORDER BY r.share_count DESC)                AS poliklinik_ici_sira,
       concat_ws(' ', d.title, p.first_name, p.last_name)       AS doktor,
       dep.name                                                 AS poliklinik,
       i.name                                                   AS kurum,
       r.share_count                                            AS izin_sayisi,
       r.patient_count                                          AS farkli_hasta
FROM recent r
JOIN Doctor d       ON d.person_id       = r.doctor_id
JOIN Person p       ON p.person_id       = d.person_id
JOIN Department dep ON dep.department_id = d.department_id
JOIN Institution i  ON i.institution_id  = d.institution_id
ORDER BY genel_sira, poliklinik, doktor;

\echo
\echo '========== Q4 sorgu maliyeti (referans dışı sonucu olan hastalar) =========='
SELECT count(*) AS isinma FROM q4_cost;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM q4_cost;

\echo
\echo '========== Q5 sorgu maliyeti (son 30 günde izin alan doktorlar) =========='
SELECT count(*) AS isinma FROM q5_cost;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM q5_cost;
