-- =========================================================
-- Q1 ve Q2 — sorgu maliyeti analizi
-- Sahip: İpek (indeks performans bölümünü birleştirirken eklendi; sorgular Zeynep'in)
--
-- Çalıştırma (tam ölçekte veri yüklendikten sonra; çıktı dosyaya kaydedilir):
--   psql -U postgres -d bil372 -f db/perf/q1_q2_cost.sql > db/perf/q1_q2_cost.out.txt
--
-- Neden indeksli/indekssiz karşılaştırma yok?
--   Q1 ve Q2 randevuların büyük kısmını okur (aşağıdaki seçicilik sorgusu: Q1 %92,
--   Q2 %86). Bu kadar düşük seçicilikte tabloyu baştan sona okumak (Seq Scan) indeksten
--   ucuzdur ve planlayıcı indeksi bilerek kullanmaz (appointment_index_perf.sql başındaki
--   nota bakınız). Bu yüzden iki sorgunun planı yalnızca maliyetin nereden geldiğini
--   göstermek için alınır: Seq Scan, Hash Join, HashAggregate, WindowAgg, Sort.
--
-- Q1 için ek deney (work_mem):
--   Q1'deki Appointment ⋈ DoctorSchedule hash join'i varsayılan work_mem (4 MB) değerine
--   sığmaz; hash tablosu parçalara bölünüp geçici dosyaya yazılır ("Batches: 4",
--   "temp read/written"). Aynı sorgu yalnızca bu oturum için work_mem = 32 MB ile tekrar
--   ölçülür. SET oturumla sınırlıdır; sunucu ayarı değişmez, RESET ile geri alınır.
--
-- Sorgu metinleri db/queries/ altındaki dosyaların birebir aynısıdır (yorumlar hariç);
-- sorgu değişirse burası da güncellenir. Her ölçümden önce sorgu bir kez çalıştırılır
-- (ısınma), sayfalar önbellekte olur.
-- =========================================================

\set ON_ERROR_STOP on
\pset pager off

SELECT version();
SHOW work_mem;
SHOW max_parallel_workers_per_gather;

\echo
\echo '========== Seçicilik: Q1 ve Q2 randevuların yüzde kaçını okur? =========='
SELECT count(*)                                                        AS toplam_randevu,
       round(100.0 * count(*) FILTER (WHERE status <> 'IPTAL') / count(*), 1)
                                                                       AS q1_okunan_yuzde,
       round(100.0 * count(*) FILTER (WHERE status IN ('GELMEDI', 'TAMAMLANDI')) / count(*), 1)
                                                                       AS q2_okunan_yuzde
FROM Appointment;

CREATE TEMP VIEW q1_cost AS
WITH monthly AS (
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

CREATE TEMP VIEW q2_cost AS
SELECT dep.name                                                AS poliklinik,
       COUNT(*)                                                AS sonuclanan_randevu,
       COUNT(*) FILTER (WHERE a.status = 'GELMEDI')            AS gelmeyen,
       ROUND(100.0 * COUNT(*) FILTER (WHERE a.status = 'GELMEDI')
             / COUNT(*), 1)                                    AS gelmeme_orani_yuzde
FROM Appointment a
JOIN DoctorSchedule s ON s.slot_id         = a.slot_id
JOIN Doctor d         ON d.person_id       = s.doctor_id
JOIN Department dep   ON dep.department_id = d.department_id
WHERE a.status IN ('GELMEDI', 'TAMAMLANDI')
GROUP BY dep.department_id, dep.name
HAVING 100.0 * COUNT(*) FILTER (WHERE a.status = 'GELMEDI') / COUNT(*) > 20
ORDER BY gelmeme_orani_yuzde DESC;

\echo
\echo '========== Q1 sorgu maliyeti (work_mem varsayılan) =========='
SELECT count(*) AS isinma FROM q1_cost;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM q1_cost;

\echo
\echo '========== Q1 sorgu maliyeti (work_mem = 32MB, yalnızca bu oturum) =========='
SET work_mem = '32MB';
SELECT count(*) AS isinma FROM q1_cost;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM q1_cost;
RESET work_mem;

\echo
\echo '========== Q2 sorgu maliyeti =========='
SELECT count(*) AS isinma FROM q2_cost;
EXPLAIN (ANALYZE, BUFFERS) SELECT * FROM q2_cost;
