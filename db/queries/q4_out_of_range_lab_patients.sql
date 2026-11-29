-- =========================================================
-- Q4 — Referans aralığı dışında tahlil sonucu çıkan hastalar
-- Sahip: İpek (Tahlil modülü)
-- Ara rapor Bölüm 9, madde 4
--
-- Soru: Hangi hastaların tahlil sonuçları tekrar tekrar referans aralığının dışına çıkıyor?
-- Her hasta için: kaç sonucu aralık dışı, bunun tüm sonuçlarına oranı, en çok hangi
-- tahlilde aralık dışı çıktığı ve son aralık dışı sonucun tarihi.
--
-- Tasarım kararları:
--   * "Aralık dışı": result_value < ref_min veya > ref_max. Sınırı NULL olan tahlilde o
--     yöndeki karşılaştırma NULL döner ve COUNT ... FILTER bu satırı saymaz (güvenli taraf).
--   * Tek bir aralık dışı sonuç (ör. bir kez yüksek şeker) klinik olarak az şey söyler.
--     Bu yüzden en az 3 aralık dışı sonucu olan hastalar listelenir. Eşik grup sonucuna
--     bağlı olduğu için WHERE'de değil HAVING'dedir.
--   * Oran, hastanın TÜM sonuçlarına göre hesaplanır; bu yüzden aralık dışı filtre WHERE'de
--     değil, COUNT(*) FILTER (WHERE ...) ile yapılır (WHERE'de yapılsaydı payda kaybolurdu).
--   * Hasta, LabResult -> Visit zinciriyle bulunur (LabResult'ta hasta sütunu yok).
--   * Performans (tam ölçekte 315.000 sonuç): Sorgu üç adımdır.
--       1. per_patient: sonuçlar hasta başına sayılır (HashAggregate) ve eşik uygulanır.
--          Ad/kan grubu burada eklenmez: 315.000 satır yerine eşiği geçen ~2.000 hasta
--          için Person/Patient'a gidilir.
--       2. top_patients: en çok aralık dışı sonucu olan 100 hasta seçilir.
--       3. LATERAL alt sorgu: yalnızca bu 100 hasta için en sık aralık dışı tahlil bulunur.
--          Alt sorgu hastanın muayenelerini idx_visit_patient_date, sonuçlarını
--          idx_labresult_visit ile okur.
--     İlk yazımda en sık tahlil mode() WITHIN GROUP ile tüm satırlarda hesaplanıyordu:
--     sıralı küme toplaması hash ile gruplanamadığı için 315.000 satır, Person/Patient ile
--     birleştirildikten sonra diske taşan bir sıralamaya (external merge, ~21 MB) girdi.
--     Aynı sonucu veren bu yazım, geliştirme makinesindeki ölçümde 2-3 kat daha hızlıdır
--     (ilk yazım 4,8-7,9 sn, bu yazım 1,7-2,6 sn). Plan: db/perf/lab_index_perf.sql.
--
-- Non-trivial öğeler: 5 tablo JOIN (LabResult, LabTest, Visit, Patient, Person),
-- GROUP BY + HAVING, koşullu toplama (COUNT ... FILTER), subquery (iki CTE ve
-- LATERAL ile bağlı/correlated alt sorgu).
--
-- Çalıştırma: psql -d bil372 -f db/queries/q4_out_of_range_lab_patients.sql
-- =========================================================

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
