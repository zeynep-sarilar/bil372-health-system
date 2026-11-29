-- =========================================================
-- Şema v3 kısıt ve trigger testleri
-- Kullanım:  psql -U postgres -d bil372 -f db/tests/schema_test.sql
-- Her şey tek transaction içinde çalışır ve sonda ROLLBACK edilir;
-- veritabanında iz bırakmaz. Her satır "OK" ile başlamalı.
-- =========================================================

\set ON_ERROR_STOP on
-- expect_fail() çağrılarının boş sonuç tablolarını basma
\pset tuples_only on
\pset format unaligned
BEGIN;

-- Verilen komut HATA VERMELİ. Verirse OK yazar, vermezse testi düşürür.
-- (İç BEGIN ... EXCEPTION bloğu bir savepoint gibi çalışır: başarısız komutun
--  etkisi geri alınır, dış transaction devam eder.)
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

-- ---------- Geçerli örnek veri ----------
INSERT INTO Institution (institution_id, name, type, city)
VALUES (9001, 'Test Hastanesi', 'HASTANE', 'Ankara'),
       (9002, 'Diğer Hastane',  'HASTANE', 'Ankara');
INSERT INTO Department (department_id, name) VALUES (9001, 'Dahiliye');
INSERT INTO InstitutionDepartment VALUES (9001, 9001), (9002, 9001);

INSERT INTO Person (person_id, tc_no, first_name, last_name, birth_date, phone, email, password_hash, role) VALUES
  (9001, '90000000001', 'Ayşe',  'Doktor', '1980-01-01', '5550000001', 'd1@test.local', 'x', 'DOKTOR'),
  (9002, '90000000002', 'Ali',   'Hasta',  '1990-01-01', '5550000002', 'h1@test.local', 'x', 'HASTA'),
  (9003, '90000000003', 'Veli',  'Hasta',  '1991-01-01', '5550000003', 'h2@test.local', 'x', 'HASTA'),
  (9004, '90000000004', 'Yönet', 'İci',    '1985-01-01', '5550000004', 'a1@test.local', 'x', 'ADMIN');
INSERT INTO Doctor  (person_id, diploma_no, institution_id, department_id) VALUES (9001, 'DIP-9001', 9001, 9001);
INSERT INTO Patient (person_id, blood_type) VALUES (9002, 'A+'), (9003, '0-');
INSERT INTO Admin   (person_id) VALUES (9004);

INSERT INTO DoctorSchedule (slot_id, doctor_id, slot_start, slot_end) VALUES
  (9001, 9001, '2026-12-01 09:00', '2026-12-01 09:15'),
  (9002, 9001, '2026-12-01 09:15', '2026-12-01 09:30');
INSERT INTO Appointment (appointment_id, patient_id, slot_id, status) VALUES
  (9001, 9002, 9001, 'TAMAMLANDI'),
  (9002, 9003, 9002, 'ALINDI');
INSERT INTO Visit (visit_id, appointment_id, patient_id, doctor_id, institution_id, visit_date)
VALUES (9001, 9001, 9002, 9001, 9001, '2026-12-01 09:05');

-- Geçerli verinin total özelleştirme denetimini şimdi geçtiğini doğrula
SET CONSTRAINTS ALL IMMEDIATE;
SET CONSTRAINTS ALL DEFERRED;
\echo 'OK  geçerli örnek veri tüm kısıtları geçti'

-- ---------- 1. Özelleştirme ----------
SELECT pg_temp.expect_fail('disjoint: DOKTOR rolündeki kişi Patient''a eklenemez',
  $$INSERT INTO Patient (person_id) VALUES (9001)$$);

SELECT pg_temp.expect_fail('total: HASTA rolündeki kişinin Patient satırı olmalı',
  $$INSERT INTO Person (person_id, tc_no, first_name, last_name, birth_date, phone, email, password_hash, role)
    VALUES (9005, '90000000005', 'Yalnız', 'Kişi', '1990-01-01', '5550000005', 'p5@test.local', 'x', 'HASTA');
    SET CONSTRAINTS ALL IMMEDIATE$$);
SET CONSTRAINTS ALL DEFERRED;

SELECT pg_temp.expect_fail('disjoint: rol değişince eski alt tablo satırı kalamaz',
  $$UPDATE Person SET role = 'ADMIN' WHERE person_id = 9003;
    INSERT INTO Admin (person_id) VALUES (9003);
    SET CONSTRAINTS ALL IMMEDIATE$$);
SET CONSTRAINTS ALL DEFERRED;

-- ---------- 2. Randevu ----------
SELECT pg_temp.expect_fail('partial unique: aktif randevusu olan slota ikinci randevu alınamaz',
  $$INSERT INTO Appointment (patient_id, slot_id) VALUES (9002, 9002)$$);

SELECT pg_temp.expect_fail('CHECK: IPTAL randevunun cancelled_at değeri dolu olmalı',
  $$UPDATE Appointment SET status = 'IPTAL' WHERE appointment_id = 9002$$);

SELECT pg_temp.expect_fail('CHECK: iptal edilmemiş randevuda cancelled_at boş olmalı',
  $$UPDATE Appointment SET cancelled_at = now() WHERE appointment_id = 9002$$);

-- İptal edilen slot yeniden alınabilmeli (bu komut HATA VERMEMELİ)
UPDATE Appointment SET status = 'IPTAL', cancelled_at = now() WHERE appointment_id = 9002;
INSERT INTO Appointment (appointment_id, patient_id, slot_id) VALUES (9003, 9002, 9002);
\echo 'OK  iptal edilen slot yeniden alınabildi'

-- ---------- 3. Visit ----------
SELECT pg_temp.expect_fail('NOT NULL: randevusuz Visit eklenemez',
  $$INSERT INTO Visit (patient_id, doctor_id, institution_id, visit_date)
    VALUES (9002, 9001, 9001, now())$$);

SELECT pg_temp.expect_fail('trigger: Visit.patient_id randevudaki hastayla aynı olmalı',
  $$INSERT INTO Visit (appointment_id, patient_id, doctor_id, institution_id, visit_date)
    VALUES (9003, 9003, 9001, 9001, now())$$);

SELECT pg_temp.expect_fail('trigger: Visit.institution_id doktorun kurumuyla aynı olmalı',
  $$INSERT INTO Visit (appointment_id, patient_id, doctor_id, institution_id, visit_date)
    VALUES (9003, 9002, 9001, 9002, now())$$);

SELECT pg_temp.expect_fail('RESTRICT: muayenesi olan randevu silinemez',
  $$DELETE FROM Appointment WHERE appointment_id = 9001$$);

SELECT pg_temp.expect_fail('RESTRICT: doktorun Person satırı silinemez',
  $$DELETE FROM Person WHERE person_id = 9001$$);

-- ---------- 3b. Muayene ve reçete kuralları ----------
INSERT INTO DoctorSchedule (slot_id, doctor_id, slot_start, slot_end) VALUES
  (9003, 9001, '2026-12-01 09:30', '2026-12-01 09:45');
INSERT INTO Appointment (appointment_id, patient_id, slot_id, status) VALUES (9004, 9003, 9003, 'GELMEDI');
SELECT pg_temp.expect_fail('trigger: GELMEDI randevuya muayene açılamaz',
  $$INSERT INTO Visit (appointment_id, patient_id, doctor_id, institution_id, visit_date)
    VALUES (9004, 9003, 9001, 9001, '2026-12-01 09:30')$$);

INSERT INTO IcdCode (icd_code, name) VALUES ('T00.0', 'Test tanısı');
INSERT INTO Diagnosis (visit_id, icd_code, note) VALUES (9001, 'T00.0', 'test notu');
SELECT pg_temp.expect_fail('FK: katalogda olmayan ICD kodu ile tanı eklenemez',
  $$INSERT INTO Diagnosis (visit_id, icd_code) VALUES (9001, 'YOK.9')$$);
SELECT pg_temp.expect_fail('UNIQUE: aynı muayenede aynı tanı iki kez konamaz',
  $$INSERT INTO Diagnosis (visit_id, icd_code) VALUES (9001, 'T00.0')$$);

INSERT INTO Medicine (medicine_id, name) VALUES (9001, 'Test İlacı');
SELECT pg_temp.expect_fail('trigger: reçete muayeneden önceki bir tarihte yazılamaz',
  $$INSERT INTO Prescription (visit_id, issued_at, prescription_no)
    VALUES (9001, '2026-11-30 10:00', 'T-0')$$);

SELECT pg_temp.expect_fail('ertelenmiş trigger: kalemsiz (boş) reçete COMMIT edilemez',
  $$INSERT INTO Prescription (prescription_id, visit_id, issued_at, prescription_no)
    VALUES (9001, 9001, '2026-12-01 09:10', 'T-1');
    SET CONSTRAINTS ALL IMMEDIATE$$);
SET CONSTRAINTS ALL DEFERRED;

-- Kalemiyle birlikte eklenen reçete geçmeli (HATA VERMEMELİ)
INSERT INTO Prescription (prescription_id, visit_id, issued_at, prescription_no)
VALUES (9002, 9001, '2026-12-01 09:10', 'T-2');
INSERT INTO PrescriptionItem (prescription_id, medicine_id, dose, frequency, duration_days)
VALUES (9002, 9001, '1 adet', 'Günde 1 kez', 7);
SET CONSTRAINTS ALL IMMEDIATE;
SET CONSTRAINTS ALL DEFERRED;
\echo 'OK  ilacıyla birlikte eklenen reçete kabul edildi'

SELECT pg_temp.expect_fail('ertelenmiş trigger: reçetenin son ilacı silinemez',
  $$DELETE FROM PrescriptionItem WHERE prescription_id = 9002;
    SET CONSTRAINTS ALL IMMEDIATE$$);
SET CONSTRAINTS ALL DEFERRED;

SELECT pg_temp.expect_fail('RESTRICT: reçetesi olan muayene silinemez',
  $$DELETE FROM Visit WHERE visit_id = 9001$$);

SELECT pg_temp.expect_fail('CHECK: ilaç kullanım süresi pozitif olmalı',
  $$UPDATE PrescriptionItem SET duration_days = 0 WHERE prescription_id = 9002$$);

-- ---------- 4. Tahlil ve paylaşım ----------
SELECT pg_temp.expect_fail('CHECK: LabTest ref_min <= ref_max olmalı',
  $$INSERT INTO LabTest (name, ref_min, ref_max) VALUES ('Hatalı', 10, 5)$$);

SELECT pg_temp.expect_fail('CHECK: DataShare.scope listede olmalı',
  $$INSERT INTO DataShare (patient_id, doctor_id, scope, expires_at)
    VALUES (9002, 9001, 'HEPSI', now() + interval '7 days')$$);

SELECT pg_temp.expect_fail('CHECK: Patient.blood_type listede olmalı',
  $$UPDATE Patient SET blood_type = 'O+' WHERE person_id = 9002$$);

\echo 'Tüm testler geçti. Değişiklikler geri alınıyor (ROLLBACK).'
ROLLBACK;
