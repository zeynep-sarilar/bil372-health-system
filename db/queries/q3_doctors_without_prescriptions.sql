-- =========================================================
-- Q3: Hiç reçete yazmamış doktorlar                  (Delfin)
--
-- Soru: Hangi doktorlar hasta muayene ettiği hâlde bugüne kadar hiç reçete
-- yazmamış? Yönetici "Raporlar" ekranında doktorun kurumu, polikliniği ve
-- muayene sayısıyla birlikte listelenir.
--
-- Teknikler:
--   * 4 tablo JOIN: Doctor, Person, Department, Institution
--   * NOT EXISTS ile bağlı alt sorgu (anti-join): Visit ⨝ Prescription
--   * SELECT içinde bağlı alt sorgu: doktorun muayene sayısı
--   * CTE + GROUP BY: polikliniklerde muayenelerin reçeteyle bitme oranı
--     (karşılaştırma için: "poliklinikte %54 iken bu doktor hiç yazmamış").
--     Oran CTE'de bir kez hesaplanır; SELECT içinde bağlı alt sorgu olarak
--     yazılsaydı her doktor satırı için Visit ve Prescription baştan taranırdı
--     (denendi: ~1,4 sn). MATERIALIZED, PostgreSQL'in CTE'yi ana sorguya gömüp
--     iç döngüde tekrar tekrar çalıştırmasını engeller (EXPLAIN'de loops=60 görüldü).
--
-- Neden NOT IN değil de NOT EXISTS? Alt sorgu NULL döndürebilseydi NOT IN hiç
-- satır döndürmezdi; NOT EXISTS NULL'dan etkilenmez ve planlayıcı onu doğrudan
-- "anti join" olarak çalıştırır.
--
-- Kullanılan indeksler: idx_visit_doctor_date (Visit.doctor_id),
--                       idx_prescription_visit (Prescription.visit_id)
-- =========================================================

WITH department_rx AS MATERIALIZED (   -- bir kez hesaplanır (aşağıdaki nota bkz.)
    SELECT d2.department_id,
           round(100.0 * count(pr.prescription_id) / count(*), 1) AS rx_rate_pct
      FROM Visit v2
      JOIN Doctor d2            ON d2.person_id = v2.doctor_id
      LEFT JOIN Prescription pr ON pr.visit_id = v2.visit_id
     GROUP BY d2.department_id
)
SELECT d.person_id                                         AS doctor_id,
       concat_ws(' ', d.title, p.first_name, p.last_name)  AS doctor_name,
       dep.name                                            AS department,
       i.name                                              AS institution,
       (SELECT count(*) FROM Visit v
         WHERE v.doctor_id = d.person_id)                  AS visit_count,
       drx.rx_rate_pct                                     AS department_rx_rate_pct
FROM Doctor d
JOIN Person p        ON p.person_id = d.person_id
JOIN Department dep  ON dep.department_id = d.department_id
JOIN Institution i   ON i.institution_id = d.institution_id
LEFT JOIN department_rx drx ON drx.department_id = d.department_id
WHERE NOT EXISTS (
        SELECT 1
          FROM Visit v
          JOIN Prescription pr ON pr.visit_id = v.visit_id
         WHERE v.doctor_id = d.person_id
      )
ORDER BY visit_count DESC, doctor_name;
