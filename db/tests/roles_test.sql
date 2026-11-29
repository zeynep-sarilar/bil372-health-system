-- =========================================================
-- Roller, GRANT/REVOKE ve RLS testleri (db/04_roles.sql)
-- Kullanım:  psql -U postgres -d bil372 -f db/tests/roles_test.sql
-- Önkoşul: db/setup.sql çalıştırılmış olmalı. Veri yüklenmiş ya da boş veritabanında çalışır:
-- test kendi kişilerini çok büyük id'lerle (990001...) ekler ve sayımlar yalnızca bu
-- kişilerin gözünden yapılır.
-- Her şey tek transaction içinde çalışır ve sonda ROLLBACK edilir; iz bırakmaz.
-- Her satır "OK" ile başlamalı.
--
-- Demo için: aynı adımlar elle de gösterilebilir
--   SET ROLE patient_role;  SET app.person_id = '43';
--   SELECT count(*) FROM Appointment;      -- yalnızca 43 numaralı hastanın randevuları
--   RESET ROLE;                            -- postgres'e geri dön
-- =========================================================

\set ON_ERROR_STOP on
\pset tuples_only on
\pset format unaligned
BEGIN;

-- Verilen komut HATA VERMELİ (yetki ya da RLS ihlali). Verirse OK yazar.
CREATE FUNCTION pg_temp.expect_fail(label TEXT, stmt TEXT) RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
    EXECUTE stmt;
    RAISE EXCEPTION 'TEST BAŞARISIZ (hata vermeliydi): %', label;
EXCEPTION WHEN OTHERS THEN
    IF SQLERRM LIKE 'TEST BAŞARISIZ%' THEN
        RAISE;
    END IF;
    RAISE NOTICE 'OK  %  ->  %', label, SQLERRM;
END;
$$;

-- Sorgu tek bir sayı döndürür; beklenenle aynı olmalı.
CREATE FUNCTION pg_temp.expect_count(label TEXT, query TEXT, expected BIGINT) RETURNS void
LANGUAGE plpgsql AS $$
DECLARE
    n BIGINT;
BEGIN
    EXECUTE query INTO n;
    IF n IS DISTINCT FROM expected THEN
        RAISE EXCEPTION 'TEST BAŞARISIZ: % (beklenen %, gelen %)', label, expected, n;
    END IF;
    RAISE NOTICE 'OK  %  (% satır)', label, n;
END;
$$;

-- ---------- Örnek veri (superuser olarak) ----------
-- D1, D2: doktor · P1, P2: hasta · A: yönetici
INSERT INTO Institution (institution_id, name, type, city) VALUES (990001, 'Rol Testi Hastanesi', 'HASTANE', 'Ankara');
INSERT INTO Department (department_id, name) VALUES (990001, 'Rol Testi Polikliniği');
INSERT INTO InstitutionDepartment VALUES (990001, 990001);
INSERT INTO Person (person_id, tc_no, first_name, last_name, birth_date, phone, email, password_hash, role) VALUES
  (990001, 'RT000000001', 'Deniz', 'Doktor1', '1980-01-01', '5550000001', 'd1@roles.test', 'x', 'DOKTOR'),
  (990002, 'RT000000002', 'Derya', 'Doktor2', '1981-01-01', '5550000002', 'd2@roles.test', 'x', 'DOKTOR'),
  (990003, 'RT000000003', 'Pelin', 'Hasta1',  '1990-01-01', '5550000003', 'p1@roles.test', 'x', 'HASTA'),
  (990004, 'RT000000004', 'Polat', 'Hasta2',  '1991-01-01', '5550000004', 'p2@roles.test', 'x', 'HASTA'),
  (990005, 'RT000000005', 'Ada',   'Yönetici','1985-01-01', '5550000005', 'a1@roles.test', 'x', 'ADMIN');
INSERT INTO Doctor  (person_id, diploma_no, institution_id, department_id) VALUES
  (990001, 'RT-DIP-1', 990001, 990001), (990002, 'RT-DIP-2', 990001, 990001);
INSERT INTO Patient (person_id, blood_type) VALUES (990003, 'A+'), (990004, '0-');
INSERT INTO Admin   (person_id) VALUES (990005);

INSERT INTO DoctorSchedule (slot_id, doctor_id, slot_start, slot_end) VALUES
  (990001, 990001, '2026-11-02 09:00', '2026-11-02 09:15'),
  (990002, 990001, '2026-11-02 09:15', '2026-11-02 09:30'),
  (990003, 990002, '2026-11-03 09:00', '2026-11-03 09:15');
INSERT INTO Appointment (appointment_id, patient_id, slot_id, status) VALUES
  (990001, 990003, 990001, 'TAMAMLANDI'),   -- P1 @ D1
  (990002, 990004, 990002, 'TAMAMLANDI'),   -- P2 @ D1
  (990003, 990003, 990003, 'TAMAMLANDI');   -- P1 @ D2
INSERT INTO Visit (visit_id, appointment_id, patient_id, doctor_id, institution_id, visit_date) VALUES
  (990001, 990001, 990003, 990001, 990001, '2026-11-02 09:05'),
  (990002, 990002, 990004, 990001, 990001, '2026-11-02 09:20'),
  (990003, 990003, 990003, 990002, 990001, '2026-11-03 09:05');
INSERT INTO IcdCode (icd_code, name) VALUES ('E11', 'Tip 2 diabetes mellitus')
    ON CONFLICT DO NOTHING;
INSERT INTO Diagnosis (diagnosis_id, visit_id, icd_code) VALUES (990001, 990003, 'E11');
INSERT INTO LabTest (test_id, name, unit, ref_min, ref_max) VALUES (990001, 'Rol Testi Glukoz', 'mg/dL', 70, 100);
INSERT INTO LabResult (result_id, visit_id, test_id, result_value, result_date) VALUES
  (990001, 990001, 990001,  92, '2026-11-02 12:00'),
  (990002, 990002, 990001, 141, '2026-11-02 12:00'),   -- P2'nin sonucu (D2'ye TAHLIL izni var)
  (990003, 990003, 990001,  65, '2026-11-03 12:00');
INSERT INTO DataShare (share_id, patient_id, doctor_id, scope, granted_at, expires_at) VALUES
  -- P2 -> D2: yalnızca TAHLIL, geçerli
  (990001, 990004, 990002, 'TAHLIL',  LOCALTIMESTAMP - interval '1 day',   LOCALTIMESTAMP + interval '30 days'),
  -- P2 -> D2: MUAYENE, süresi dolmuş (muayeneyi göstermemeli)
  (990002, 990004, 990002, 'MUAYENE', LOCALTIMESTAMP - interval '60 days', LOCALTIMESTAMP - interval '30 days'),
  -- P1 -> D1: TUMU, geçerli
  (990003, 990003, 990001, 'TUMU',    LOCALTIMESTAMP - interval '2 days',  LOCALTIMESTAMP + interval '90 days');

-- security_invoker farkını göstermek için iki view (biri ayarsız)
CREATE VIEW rt_plain_appointments AS
    SELECT * FROM Appointment WHERE appointment_id BETWEEN 990001 AND 990003;
CREATE VIEW rt_invoker_appointments WITH (security_invoker = true) AS
    SELECT * FROM Appointment WHERE appointment_id BETWEEN 990001 AND 990003;
GRANT SELECT ON rt_plain_appointments, rt_invoker_appointments TO patient_role;

\echo 'OK  örnek veri eklendi'


-- =========================================================
-- 1. Hasta P1 (patient_role, app.person_id = 990003)
-- =========================================================
SET LOCAL ROLE patient_role;
SET LOCAL app.person_id = '990003';

SELECT pg_temp.expect_count('hasta yalnızca kendi randevularını görür',
    'SELECT count(*) FROM Appointment', 2);
SELECT pg_temp.expect_count('hasta yalnızca kendi muayenelerini görür',
    'SELECT count(*) FROM Visit', 2);
SELECT pg_temp.expect_count('hasta yalnızca kendi tahlil sonuçlarını görür',
    'SELECT count(*) FROM LabResult', 2);
SELECT pg_temp.expect_count('RLS view üzerinden de geçerli (v_lab_result_detail)',
    'SELECT count(*) FROM v_lab_result_detail', 2);
SELECT pg_temp.expect_count('hasta yalnızca kendi izinlerini görür',
    'SELECT count(*) FROM DataShare', 1);

SELECT pg_temp.expect_count('security_invoker YOK: view sahibinin (superuser) yetkisiyle çalışır, RLS atlanır',
    'SELECT count(*) FROM rt_plain_appointments', 3);
SELECT pg_temp.expect_count('security_invoker VAR: view hastanın yetkisiyle çalışır, RLS uygulanır',
    'SELECT count(*) FROM rt_invoker_appointments', 2);

SELECT pg_temp.expect_fail('hasta Person.password_hash sütununu okuyamaz (sütun yetkisi)',
    'SELECT password_hash FROM Person LIMIT 1');
SELECT pg_temp.expect_fail('hasta başka hastanın TC numarasını okuyamaz (sütun yetkisi)',
    'SELECT tc_no FROM Person LIMIT 1');
SELECT pg_temp.expect_fail('hasta başka hasta adına izin veremez (RLS WITH CHECK)',
    $q$INSERT INTO DataShare (patient_id, doctor_id, scope, expires_at)
       VALUES (990004, 990001, 'TUMU', LOCALTIMESTAMP + interval '7 days')$q$);
SELECT pg_temp.expect_fail('hasta izni silemez (DELETE yetkisi yok; geri alma = expires_at)',
    'DELETE FROM DataShare');
SELECT pg_temp.expect_fail('hasta randevunun slotunu değiştiremez (yalnızca status, cancelled_at)',
    'UPDATE Appointment SET slot_id = 990002');

INSERT INTO DataShare (patient_id, doctor_id, scope, expires_at)
VALUES (990003, 990002, 'RECETE', LOCALTIMESTAMP + interval '7 days');
\echo 'OK  hasta kendi adına izin verebildi (INSERT)'

-- İzni geri alma: kendi izni güncellenir, başkasınınki RLS yüzünden görünmez (0 satır)
DO $$
DECLARE
    n INT;
BEGIN
    UPDATE DataShare SET expires_at = LOCALTIMESTAMP WHERE share_id = 990003;
    GET DIAGNOSTICS n = ROW_COUNT;
    IF n <> 1 THEN RAISE EXCEPTION 'TEST BAŞARISIZ: kendi izni geri alınamadı'; END IF;
    UPDATE DataShare SET expires_at = LOCALTIMESTAMP WHERE share_id = 990001;
    GET DIAGNOSTICS n = ROW_COUNT;
    IF n <> 0 THEN RAISE EXCEPTION 'TEST BAŞARISIZ: başka hastanın izni değişti'; END IF;
    RAISE NOTICE 'OK  hasta kendi iznini geri alabilir, başkasınınkini göremez/değiştiremez';
END $$;

RESET ROLE;


-- =========================================================
-- 2. Doktor D2 (doctor_role, app.person_id = 990002)
--    Kendi muayenesi: v3 (P1). P2'den yalnızca TAHLIL izni var (MUAYENE izni süresi dolmuş).
-- =========================================================
SET LOCAL ROLE doctor_role;
SET LOCAL app.person_id = '990002';

SELECT pg_temp.expect_count('doktor kendi slotlarındaki randevuları görür',
    'SELECT count(*) FROM Appointment', 1);
SELECT pg_temp.expect_count('doktor kendi muayenesini görür; süresi dolmuş MUAYENE izni muayene göstermez',
    'SELECT count(*) FROM Visit', 1);
SELECT pg_temp.expect_count('doktor: kendi muayenesinin + TAHLIL izni olan hastanın sonuçları',
    'SELECT count(*) FROM LabResult', 2);
SELECT pg_temp.expect_count('doktor kendi muayenesinin tanılarını görür',
    'SELECT count(*) FROM Diagnosis', 1);
SELECT pg_temp.expect_count('doktor yalnızca kendisine verilen izinleri görür',
    'SELECT count(*) FROM DataShare WHERE patient_id IN (990003, 990004)', 3);

SELECT pg_temp.expect_fail('doktor başka doktorun muayenesine tahlil sonucu giremez (RLS WITH CHECK)',
    $q$INSERT INTO LabResult (visit_id, test_id, result_value, result_date)
       VALUES (990002, 990001, 99, LOCALTIMESTAMP)$q$);
SELECT pg_temp.expect_fail('doktor randevunun yalnızca status sütununu güncelleyebilir',
    'UPDATE Appointment SET created_at = LOCALTIMESTAMP');
SELECT pg_temp.expect_fail('doktor izin ekleyemez (DataShare INSERT yetkisi yok)',
    $q$INSERT INTO DataShare (patient_id, doctor_id, scope, expires_at)
       VALUES (990004, 990002, 'TUMU', LOCALTIMESTAMP + interval '7 days')$q$);

INSERT INTO LabResult (visit_id, test_id, result_value, result_date)
VALUES (990003, 990001, 88, LOCALTIMESTAMP);
\echo 'OK  doktor kendi muayenesine tahlil sonucu girebildi (INSERT)'

UPDATE Appointment SET status = 'TAMAMLANDI' WHERE appointment_id = 990003;
\echo 'OK  doktor kendi randevusunun durumunu güncelleyebildi (UPDATE status)'

RESET ROLE;


-- =========================================================
-- 3. Doktor D1: kendi iki muayenesi; P1'in D1'e verdiği TUMU iznini hasta 1. bölümde
--    geri aldı, ama D1 o muayeneleri zaten kendi muayenesi olarak görür.
-- =========================================================
SET LOCAL ROLE doctor_role;
SET LOCAL app.person_id = '990001';
SELECT pg_temp.expect_count('doktor D1 kendi iki muayenesini görür',
    'SELECT count(*) FROM Visit', 2);
SELECT pg_temp.expect_count('doktor D1, D2''nin muayenesindeki tanıyı göremez (izin geri alındı)',
    'SELECT count(*) FROM Diagnosis WHERE diagnosis_id = 990001', 0);
RESET ROLE;


-- =========================================================
-- 4. Kimliği ayarlanmamış oturum ve yönetici
-- =========================================================
SET LOCAL ROLE patient_role;
SET LOCAL app.person_id = '';
SELECT pg_temp.expect_count('kimlik (app.person_id) yoksa hasta hiçbir satır görmez',
    'SELECT count(*) FROM Appointment', 0);
RESET ROLE;

SET LOCAL ROLE admin_role;
SELECT pg_temp.expect_count('yönetici tüm test muayenelerini görür',
    'SELECT count(*) FROM Visit WHERE visit_id BETWEEN 990001 AND 990003', 3);
SELECT pg_temp.expect_count('yönetici tüm test izinlerini görür',
    'SELECT count(*) FROM DataShare WHERE patient_id IN (990003, 990004)', 4);
RESET ROLE;

\echo 'Tüm rol testleri geçti. Değişiklikler geri alınıyor (ROLLBACK).'
ROLLBACK;
