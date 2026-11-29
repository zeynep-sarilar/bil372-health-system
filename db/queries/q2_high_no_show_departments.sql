-- =========================================================
-- Q2 — Gelmeme (GELMEDI) oranı %20'yi geçen poliklinikler
-- Sahip: Zeynep (Randevu modülü)
-- Ara rapor Bölüm 9, madde 2
--
-- Soru: Hangi polikliniklerde (branşlarda) hastaların %20'sinden fazlası randevusuna
-- gelmiyor?
--
-- Tasarım kararları:
--   * Oran = GELMEDI / (GELMEDI + TAMAMLANDI). Payda yalnızca sonucu belli olan
--     randevulardır: iptal edilen (IPTAL) ve henüz gerçekleşmemiş (ALINDI) randevularda
--     hastanın gelip gelmediği bilinmez. Bunlar paydaya girseydi oran yapay olarak düşerdi
--     (ör. Göz Hastalıkları %20,6 yerine %17,6 çıkardı).
--   * Bu yüzden filtre WHERE'de yapılır (status IN ...); satırlar gruplamadan önce elenir.
--     %20 eşiği ise grup sonucuna bağlı olduğundan HAVING'dedir.
--   * Poliklinik = Department (branş düzeyi). Tüm kurumlardaki aynı branş tek satırdır.
--   * 100.0 ile çarpım, tam sayı bölmesini önler (PostgreSQL'de 5/20 = 0).
--
-- Non-trivial öğeler: 4 tablo / 3 JOIN (Appointment, DoctorSchedule, Doctor, Department),
-- GROUP BY + HAVING, koşullu toplama (COUNT ... FILTER).
--
-- Çalıştırma: psql -d bil372 -f db/queries/q2_high_no_show_departments.sql
-- =========================================================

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
