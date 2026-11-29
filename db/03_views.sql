-- =========================================================
-- BIL372 şema v3 — View'lar
-- setup.sql tarafından 02_indexes.sql'den sonra çalıştırılır.
--
-- Kurallar:
--   * Herkes yalnızca kendi modülünün bölümüne yazar. Farklı satırlara yazıldığı için
--     PR'lar birleşirken git çakışması çıkmaz.
--   * Adlandırma: v_<anlamlı_ad>, snake_case (ör. v_appointment_detail).
--   * CREATE OR REPLACE VIEW kullanılır; dosya tekrar çalıştırılabilir kalır.
--   * Her view WITH (security_invoker = true) ile oluşturulur:
--       CREATE OR REPLACE VIEW v_ornek WITH (security_invoker = true) AS ...
--     Böylece view, sorguyu yapan rolün yetkileriyle çalışır ve tablolardaki RLS
--     politikaları view üzerinden okurken de geçerli olur (PostgreSQL 15+).
--     Bu ayar olmadan view, sahibinin (kurulumu yapan superuser) yetkileriyle
--     çalışır ve RLS'yi atlar.
--   * Her view'ın üstüne kısa bir yorum: ne gösterir, hangi sayfa/rol kullanır.
--   * View'lar satır filtresi içermez ("hasta yalnızca kendi kayıtlarını görür" yok).
--     Satır düzeyi kısıtlar ve GRANT/REVOKE 04_roles.sql'dedir (İpek): roller ve RLS.
--     Uygulama superuser ile bağlandığı için RLS'den etkilenmez; "kendi kaydı" kısıtı
--     sayfa sorgusunda PreparedStatement ile konur (ör. WHERE patient_id = ?).
--   * Bir view başka bir modülün view'ını kullanıyorsa, kullanılan view dosyada
--     daha yukarıda tanımlı olmalıdır (bölüm sırası: Randevu → Muayene → Tahlil).
-- =========================================================


-- ---------- Randevu (Zeynep) ----------

-- v_appointment_detail: her randevu tek satırda; tarih/saat, hasta, doktor, poliklinik, kurum.
-- Kullanan sayfalar: Randevularım (hasta, WHERE patient_id = ?),
--                    Günlük Randevular (doktor, WHERE doctor_id = ? AND slot_start ...).
-- Tüm durumlar dahildir (IPTAL dahil); sayfa ihtiyacına göre status ile filtreler.
-- Kurum ve poliklinik, doktorun şu anki kaydından gelir (Doctor.institution_id). Muayenenin
-- yapıldığı kurumun tarihsel kaydı Visit.institution_id'dedir.
CREATE OR REPLACE VIEW v_appointment_detail WITH (security_invoker = true) AS
SELECT a.appointment_id,
       a.status,
       a.created_at,
       a.cancelled_at,
       s.slot_id,
       s.slot_start,
       s.slot_end,
       a.patient_id,
       pp.first_name   AS patient_first_name,
       pp.last_name    AS patient_last_name,
       s.doctor_id,
       d.title         AS doctor_title,
       dp.first_name   AS doctor_first_name,
       dp.last_name    AS doctor_last_name,
       d.department_id,
       dep.name        AS department_name,
       d.institution_id,
       i.name          AS institution_name,
       i.city,
       i.district
FROM Appointment a
JOIN DoctorSchedule s ON s.slot_id         = a.slot_id
JOIN Person pp        ON pp.person_id      = a.patient_id
JOIN Doctor d         ON d.person_id       = s.doctor_id
JOIN Person dp        ON dp.person_id      = d.person_id
JOIN Department dep   ON dep.department_id = d.department_id
JOIN Institution i    ON i.institution_id  = d.institution_id;

-- v_available_slots: alınabilecek slotlar (boş ve gelecekte) + doktor, poliklinik, kurum, il.
-- Kullanan sayfa: Randevu Al (hasta). Sayfa il / poliklinik / doktor seçimine göre filtreler.
-- "Boş" bilgisi DoctorSchedule.is_available'dan okunur (bilinçli denormalizasyon:
-- randevu alma/iptal transaction'larında aktif randevuyla birlikte güncellenir).
-- "Gelecekte": LOCALTIMESTAMP, slot_start ile aynı tür (saat dilimsiz TIMESTAMP) olduğu
-- için kullanılır; view her sorgulandığında o anki zamana göre değerlendirilir.
-- DİKKAT: Bu view yalnızca listeleme içindir. Randevu alırken (TX1) slot, doğrudan
-- DoctorSchedule tablosunda SELECT ... FOR UPDATE ile kilitlenip is_available yeniden
-- kontrol edilir; view üzerinden kilitlemek JOIN'deki doktor/kurum satırlarını da kilitlerdi.
CREATE OR REPLACE VIEW v_available_slots WITH (security_invoker = true) AS
SELECT s.slot_id,
       s.slot_start,
       s.slot_end,
       s.doctor_id,
       d.title         AS doctor_title,
       dp.first_name   AS doctor_first_name,
       dp.last_name    AS doctor_last_name,
       d.department_id,
       dep.name        AS department_name,
       d.institution_id,
       i.name          AS institution_name,
       i.type          AS institution_type,
       i.city,
       i.district
FROM DoctorSchedule s
JOIN Doctor d       ON d.person_id       = s.doctor_id
JOIN Person dp      ON dp.person_id      = d.person_id
JOIN Department dep ON dep.department_id = d.department_id
JOIN Institution i  ON i.institution_id  = d.institution_id
WHERE s.is_available
  AND s.slot_start > LOCALTIMESTAMP;

-- v_doctor_schedule: doktorun TÜM slotları (boş ve dolu); doluysa aktif randevu ve hasta.
-- Kullanan sayfalar: Günlük Randevular (doktor, WHERE doctor_id = ? AND slot_start ...),
--                    Takvim Yönetimi (yönetici).
-- Temel tablo DoctorSchedule'dır; randevu LEFT JOIN ile bağlanır, böylece boş slotlar da
-- listelenir (randevu sütunları NULL olur). Geçmiş günler dahildir (TAMAMLANDI/GELMEDI).
-- Yalnızca aktif randevu (status <> 'IPTAL') bağlanır: bir slotta en fazla bir aktif randevu
-- olduğu için (uq_appointment_active_slot) slot başına tek satır çıkar. İptal edilmiş
-- randevusu olan slot boş görünür; gerçekte de yeniden alınabilir. Koşul partial unique
-- index'in WHERE koşuluyla aynı olduğu için JOIN o indeksi kullanır.
-- Sorgu, db/perf/appointment_index_perf.sql'deki P2 ("Günlük Randevular") ile aynıdır.
CREATE OR REPLACE VIEW v_doctor_schedule WITH (security_invoker = true) AS
SELECT s.slot_id,
       s.slot_start,
       s.slot_end,
       s.doctor_id,
       s.is_available,
       a.appointment_id,
       a.status,
       a.created_at,
       a.patient_id,
       pp.first_name   AS patient_first_name,
       pp.last_name    AS patient_last_name
FROM DoctorSchedule s
LEFT JOIN Appointment a ON a.slot_id    = s.slot_id
                       AND a.status    <> 'IPTAL'
LEFT JOIN Person pp     ON pp.person_id = a.patient_id;


-- ---------- Muayene / Tanı / Reçete (Delfin) ----------

-- v_visit_history: hastanın "Muayene Geçmişi" ve doktorun hasta kaydı ekranları.
-- Her muayene için tek satır. Tanılar ve reçete sayısı GROUP BY yerine bağlı alt sorguyla
-- (correlated subquery) alınır: böylece "WHERE patient_id = ?" filtresi doğrudan Visit'e
-- iner ve idx_visit_patient_date kullanılır; büyük tablolar önce birleştirilip sonra
-- gruplanmaz.
-- Not: kurum muayenenin yapıldığı kurumdur (Visit.institution_id, tarihsel); poliklinik
-- doktorun şu anki polikliniğidir (Visit'te ayrıca saklanmaz).
CREATE OR REPLACE VIEW v_visit_history WITH (security_invoker = true) AS
SELECT v.visit_id,
       v.visit_date,
       v.appointment_id,
       v.patient_id,
       pp.first_name || ' ' || pp.last_name                       AS patient_name,
       v.doctor_id,
       concat_ws(' ', d.title, pd.first_name, pd.last_name)      AS doctor_name,
       dep.name                                                   AS department_name,
       v.institution_id,
       i.name                                                     AS institution_name,
       v.complaint,
       v.notes,
       (SELECT string_agg(dg.icd_code || ' ' || ic.name, '; ' ORDER BY dg.diagnosis_id)
          FROM Diagnosis dg JOIN IcdCode ic ON ic.icd_code = dg.icd_code
         WHERE dg.visit_id = v.visit_id)                          AS diagnoses,
       (SELECT count(*) FROM Prescription pr WHERE pr.visit_id = v.visit_id)
                                                                  AS prescription_count
FROM Visit v
JOIN Person pp       ON pp.person_id = v.patient_id
JOIN Doctor d        ON d.person_id = v.doctor_id
JOIN Person pd       ON pd.person_id = d.person_id
JOIN Department dep  ON dep.department_id = d.department_id
JOIN Institution i   ON i.institution_id = v.institution_id;

-- v_prescription_detail: "Reçetelerim" ve muayene ayrıntısı ekranları. Reçetedeki her ilaç için bir satır.
-- ends_on: ilacın kullanım süresinin bittiği gün; is_active ekranda "kullanımda" etiketi için.
CREATE OR REPLACE VIEW v_prescription_detail WITH (security_invoker = true) AS
SELECT pr.prescription_id,
       pr.prescription_no,
       pr.issued_at,
       v.visit_id,
       v.visit_date,
       v.patient_id,
       v.doctor_id,
       concat_ws(' ', d.title, pd.first_name, pd.last_name)      AS doctor_name,
       m.medicine_id,
       m.name                                                     AS medicine_name,
       m.active_ingredient,
       m.form,
       it.dose,
       it.frequency,
       it.duration_days,
       (pr.issued_at::date + it.duration_days)                    AS ends_on,
       (pr.issued_at::date + it.duration_days) >= CURRENT_DATE    AS is_active
FROM Prescription pr
JOIN Visit v             ON v.visit_id = pr.visit_id
JOIN PrescriptionItem it ON it.prescription_id = pr.prescription_id
JOIN Medicine m          ON m.medicine_id = it.medicine_id
JOIN Doctor d            ON d.person_id = v.doctor_id
JOIN Person pd           ON pd.person_id = d.person_id;


-- ---------- Tahlil / Paylaşım (İpek) ----------

-- v_lab_result_detail: her tahlil sonucu tek satırda; tahlil adı, birim, referans aralığı,
-- sonucun aralığa göre durumu ve sonucun ait olduğu muayene (hasta, doktor, kurum).
-- Kullanan sayfalar: Tahlil Sonuçlarım (hasta, WHERE patient_id = ?),
--                    Tahlil (doktor, WHERE doctor_id = ?),
--                    Hasta Kayıtları (doktor, izin kapsamı TAHLIL/TUMU iken WHERE patient_id = ?).
-- result_flag: 'DUSUK' (< ref_min), 'YUKSEK' (> ref_max), 'NORMAL'. Referans sınırı NULL ise
-- o yöndeki karşılaştırma NULL döner ve sonuç NORMAL sayılır.
-- Hasta ve doktor, LabResult -> Visit üzerinden bulunur (LabResult'ta hasta sütunu yok).
CREATE OR REPLACE VIEW v_lab_result_detail WITH (security_invoker = true) AS
SELECT r.result_id,
       r.visit_id,
       r.test_id,
       t.name          AS test_name,
       t.unit,
       t.ref_min,
       t.ref_max,
       r.result_value,
       r.result_date,
       CASE WHEN r.result_value < t.ref_min THEN 'DUSUK'
            WHEN r.result_value > t.ref_max THEN 'YUKSEK'
            ELSE 'NORMAL'
       END             AS result_flag,
       v.visit_date,
       v.patient_id,
       pp.first_name   AS patient_first_name,
       pp.last_name    AS patient_last_name,
       v.doctor_id,
       d.title         AS doctor_title,
       dp.first_name   AS doctor_first_name,
       dp.last_name    AS doctor_last_name,
       v.institution_id,
       i.name          AS institution_name
FROM LabResult r
JOIN LabTest t      ON t.test_id        = r.test_id
JOIN Visit v        ON v.visit_id       = r.visit_id
JOIN Person pp      ON pp.person_id     = v.patient_id
JOIN Doctor d       ON d.person_id      = v.doctor_id
JOIN Person dp      ON dp.person_id     = d.person_id
JOIN Institution i  ON i.institution_id = v.institution_id;

-- v_data_share_detail: her veri paylaşım izni tek satırda; hasta, doktor, doktorun
-- polikliniği ve kurumu, kapsam, süre ve iznin şu an geçerli olup olmadığı.
-- Kullanan sayfalar: Paylaşım İzinleri (hasta, WHERE patient_id = ?),
--                    Hasta Kayıtları (doktor, WHERE doctor_id = ? AND is_active).
-- is_active: granted_at <= şimdi < expires_at. v_available_slots gibi LOCALTIMESTAMP kullanır
-- (sütunlar saat dilimsiz TIMESTAMP); view her sorgulandığında o anki zamana göre hesaplanır.
-- Geri alınan izin silinmez, expires_at geri alma anına çekilir; bu yüzden geçmiş izinler
-- de listelenir (is_active = false).
CREATE OR REPLACE VIEW v_data_share_detail WITH (security_invoker = true) AS
SELECT s.share_id,
       s.patient_id,
       pp.first_name   AS patient_first_name,
       pp.last_name    AS patient_last_name,
       s.doctor_id,
       d.title         AS doctor_title,
       dp.first_name   AS doctor_first_name,
       dp.last_name    AS doctor_last_name,
       d.department_id,
       dep.name        AS department_name,
       d.institution_id,
       i.name          AS institution_name,
       s.scope,
       s.granted_at,
       s.expires_at,
       (s.granted_at <= LOCALTIMESTAMP AND s.expires_at > LOCALTIMESTAMP) AS is_active
FROM DataShare s
JOIN Person pp      ON pp.person_id      = s.patient_id
JOIN Doctor d       ON d.person_id       = s.doctor_id
JOIN Person dp      ON dp.person_id      = d.person_id
JOIN Department dep ON dep.department_id = d.department_id
JOIN Institution i  ON i.institution_id  = d.institution_id;
