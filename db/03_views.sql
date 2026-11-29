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


-- ---------- Tahlil / Paylaşım (İpek) ----------
