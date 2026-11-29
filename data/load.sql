-- =========================================================
-- BIL372 — Üretilen CSV'leri toplu yükler (COPY).
-- Kullanım (repo KÖK dizininden; \copy yolları oradan çözülür):
--   python3 data/generate.py --scale small
--   psql -U postgres -d bil372 -f data/load.sql
-- Önkoşul: db/setup.sql ile kurulmuş, BOŞ bir veritabanı.
--
-- Neden \copy? Sunucu tarafı COPY dosyayı sunucunun diskinden okur ve
-- süper kullanıcı ister; \copy dosyayı psql istemcisinden gönderir.
-- İkisi de satır satır INSERT'e göre çok daha hızlıdır (tek komut, toplu akış).
--
-- Tüm yükleme TEK transaction'dır: bir tablo hata verirse hiçbir şey
-- yüklenmez (ROLLBACK), veritabanı yarım veriyle kalmaz. Ayrıca
-- Person ile alt tabloların ertelenmiş (DEFERRED) özelleştirme denetimi
-- COMMIT anında çalıştığı için aynı transaction içinde olmaları gerekir.
-- =========================================================

\set ON_ERROR_STOP on
\timing on

BEGIN;

-- Sıra yabancı anahtar bağımlılıklarına göre.
\copy Person                FROM 'data/out/person.csv'                WITH (FORMAT csv, HEADER true)
\copy Institution           FROM 'data/out/institution.csv'           WITH (FORMAT csv, HEADER true)
\copy Department            FROM 'data/out/department.csv'            WITH (FORMAT csv, HEADER true)
\copy InstitutionDepartment FROM 'data/out/institutiondepartment.csv' WITH (FORMAT csv, HEADER true)
\copy Doctor                FROM 'data/out/doctor.csv'                WITH (FORMAT csv, HEADER true)
\copy Patient               FROM 'data/out/patient.csv'               WITH (FORMAT csv, HEADER true)
\copy Admin                 FROM 'data/out/admin.csv'                 WITH (FORMAT csv, HEADER true)
\copy DoctorSchedule        FROM 'data/out/doctorschedule.csv'        WITH (FORMAT csv, HEADER true)
\copy Appointment           FROM 'data/out/appointment.csv'           WITH (FORMAT csv, HEADER true)
\copy Visit                 FROM 'data/out/visit.csv'                 WITH (FORMAT csv, HEADER true)
\copy IcdCode               FROM 'data/out/icdcode.csv'               WITH (FORMAT csv, HEADER true)
\copy Diagnosis             FROM 'data/out/diagnosis.csv'             WITH (FORMAT csv, HEADER true)
\copy Medicine              FROM 'data/out/medicine.csv'              WITH (FORMAT csv, HEADER true)
\copy Prescription          FROM 'data/out/prescription.csv'          WITH (FORMAT csv, HEADER true)
\copy PrescriptionItem      FROM 'data/out/prescriptionitem.csv'      WITH (FORMAT csv, HEADER true)
\copy LabTest               FROM 'data/out/labtest.csv'               WITH (FORMAT csv, HEADER true)
\copy LabResult             FROM 'data/out/labresult.csv'             WITH (FORMAT csv, HEADER true)
\copy DataShare             FROM 'data/out/datashare.csv'             WITH (FORMAT csv, HEADER true)

-- ID'leri üretici verdiği için SERIAL sayaçları geride kaldı.
-- Uygulamanın ekleyeceği yeni satırlar çakışmasın diye sayaçları en büyük ID'ye çekiyoruz.
SELECT setval(pg_get_serial_sequence('person', 'person_id'),             COALESCE(MAX(person_id), 0) + 1, false)             FROM Person;
SELECT setval(pg_get_serial_sequence('institution', 'institution_id'),   COALESCE(MAX(institution_id), 0) + 1, false)   FROM Institution;
SELECT setval(pg_get_serial_sequence('department', 'department_id'),     COALESCE(MAX(department_id), 0) + 1, false)     FROM Department;
SELECT setval(pg_get_serial_sequence('doctorschedule', 'slot_id'),       COALESCE(MAX(slot_id), 0) + 1, false)       FROM DoctorSchedule;
SELECT setval(pg_get_serial_sequence('appointment', 'appointment_id'),   COALESCE(MAX(appointment_id), 0) + 1, false)   FROM Appointment;
SELECT setval(pg_get_serial_sequence('visit', 'visit_id'),               COALESCE(MAX(visit_id), 0) + 1, false)               FROM Visit;
SELECT setval(pg_get_serial_sequence('diagnosis', 'diagnosis_id'),       COALESCE(MAX(diagnosis_id), 0) + 1, false)       FROM Diagnosis;
SELECT setval(pg_get_serial_sequence('medicine', 'medicine_id'),         COALESCE(MAX(medicine_id), 0) + 1, false)         FROM Medicine;
SELECT setval(pg_get_serial_sequence('prescription', 'prescription_id'), COALESCE(MAX(prescription_id), 0) + 1, false) FROM Prescription;
SELECT setval(pg_get_serial_sequence('labtest', 'test_id'),              COALESCE(MAX(test_id), 0) + 1, false)              FROM LabTest;
SELECT setval(pg_get_serial_sequence('labresult', 'result_id'),          COALESCE(MAX(result_id), 0) + 1, false)          FROM LabResult;
SELECT setval(pg_get_serial_sequence('datashare', 'share_id'),           COALESCE(MAX(share_id), 0) + 1, false)           FROM DataShare;

COMMIT;

-- Planlayıcı istatistiklerini güncelle (EXPLAIN çıktılarının gerçekçi olması için).
ANALYZE;
