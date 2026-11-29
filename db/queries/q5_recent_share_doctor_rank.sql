-- =========================================================
-- Q5 — Son 30 günde veri paylaşım izni alan doktorların izin sayısına göre sıralanması
-- Sahip: İpek (Paylaşım modülü)
-- Ara rapor Bölüm 9, madde 5
--
-- Soru: Son 30 günde hastalardan en çok veri paylaşım izni alan doktorlar kimler?
-- Hem tüm doktorlar arasında hem de kendi poliklinikleri içinde kaçıncılar?
--
-- Tasarım kararları:
--   * "Son 30 gün": izin verilme zamanı (granted_at) şimdiden en fazla 30 gün önce.
--     İznin hâlâ geçerli olup olmadığına bakılmaz; soru, izin ALMA sayısıdır. Hasta sonradan
--     geri aldıysa da (expires_at geri alma anına çekilir, satır silinmez) sayılır.
--   * "Şimdi" = LOCALTIMESTAMP (granted_at saat dilimsiz TIMESTAMP). Sentetik verinin "bugün"ü
--     28.11.2026'dır; sorgu çok sonra çalıştırılırsa pencere boşalır. Demo öncesi veri
--     güncel tarihle yeniden üretilmelidir (v_available_slots için de geçerli).
--   * İki sıralama: RANK() tüm doktorlar arasında, ikinci RANK() poliklinik içinde
--     (PARTITION BY department_id). Aile hekimleri gibi kalabalık poliklinikleri tek bir
--     listede küçük branşlarla kıyaslamak yanıltıcı olabilir.
--   * RANK() eşit izin sayısına aynı sırayı verir ve sonraki sırayı atlar (1, 2, 2, 4).
--   * Farklı hasta sayısı da verilir: bir hasta aynı doktora tek izin verir (uygulama kuralı),
--     ama eski veride aynı hastadan birden fazla izin olabilir; ikisi arasındaki fark bunu gösterir.
--   * Önce izinler doktor başına sayılır (CTE), sonra isim/poliklinik bilgisi eklenir:
--     JOIN'ler 30 günlük az sayıda satır yerine doktor başına tek satırda yapılır.
--
-- Non-trivial öğeler: 5 tablo JOIN (DataShare, Doctor, Person, Department, Institution),
-- GROUP BY, iki window function (RANK, biri PARTITION BY ile), subquery (CTE).
--
-- Çalıştırma: psql -d bil372 -f db/queries/q5_recent_share_doctor_rank.sql
-- =========================================================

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
