-- =========================================================
-- BIL372 MHRS + e-Nabız veritabanı şeması v3 (PostgreSQL 16)
-- Tablolar ve bütünlük kısıtları.
-- Trigger'lar: 01_triggers.sql · Performans indeksleri: 02_indexes.sql
--
-- v2 -> v3 değişiklikleri ("v3:" yorumlarıyla işaretli):
--   1. Appointment.slot_id UNIQUE kaldırıldı; yerine iptal edilmemiş
--      randevular için partial unique index (uq_appointment_active_slot).
--   2. Visit.appointment_id NOT NULL (randevusuz ziyaret yok), ON DELETE RESTRICT.
--   3. Doctor.person_id -> Person açıkça ON DELETE RESTRICT.
--   4. Yeni CHECK'ler: LabTest ref_min <= ref_max, DataShare.scope,
--      Patient.blood_type, Appointment IPTAL <-> cancelled_at.
--   5. Person.role ile alt sınıf uyumu (disjoint + total) -> 01_triggers.sql
--   6. Visit'teki patient/doctor/institution tutarlılığı -> 01_triggers.sql
-- =========================================================

-- =========================================================
-- Kimlik ve kurum
-- =========================================================

CREATE TABLE Person (
    person_id     SERIAL PRIMARY KEY,
    tc_no         CHAR(11)     NOT NULL UNIQUE,
    first_name    VARCHAR(50)  NOT NULL,
    last_name     VARCHAR(50)  NOT NULL,
    birth_date    DATE         NOT NULL,
    gender        VARCHAR(10),
    phone         VARCHAR(20)  NOT NULL,
    email         VARCHAR(100) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role          VARCHAR(10)  NOT NULL
                  CHECK (role IN ('HASTA', 'DOKTOR', 'ADMIN'))
);

CREATE TABLE Institution (
    institution_id SERIAL PRIMARY KEY,
    name           VARCHAR(150) NOT NULL,
    type           VARCHAR(30)  NOT NULL,   -- hastane, ASM
    city           VARCHAR(50)  NOT NULL,
    district       VARCHAR(50)
);

CREATE TABLE Department (
    department_id SERIAL PRIMARY KEY,
    name          VARCHAR(100) NOT NULL     -- poliklinik
);

CREATE TABLE InstitutionDepartment (
    institution_id INT NOT NULL REFERENCES Institution(institution_id),
    department_id  INT NOT NULL REFERENCES Department(department_id),
    PRIMARY KEY (institution_id, department_id)
);

CREATE TABLE Doctor (
    -- v3: açıkça RESTRICT — doktorun tıbbi kayıtları olduğu için kişi satırı silinemez
    person_id      INT PRIMARY KEY REFERENCES Person(person_id) ON DELETE RESTRICT,
    diploma_no     VARCHAR(30) NOT NULL UNIQUE,
    title          VARCHAR(50),
    institution_id INT NOT NULL,
    department_id  INT NOT NULL,
    FOREIGN KEY (institution_id, department_id)
        REFERENCES InstitutionDepartment (institution_id, department_id)
);

CREATE TABLE Patient (
    person_id        INT PRIMARY KEY REFERENCES Person(person_id) ON DELETE CASCADE,
    -- v3: değer listesi (Türkiye'de 0 grubu "0" ile yazılır)
    blood_type       VARCHAR(3)
                     CHECK (blood_type IN ('A+','A-','B+','B-','AB+','AB-','0+','0-')),
    family_doctor_id INT REFERENCES Doctor(person_id) ON DELETE SET NULL
);

CREATE TABLE Admin (
    person_id   INT PRIMARY KEY REFERENCES Person(person_id) ON DELETE CASCADE,
    admin_level INT NOT NULL DEFAULT 1
);

-- =========================================================
-- Randevu (MHRS)
-- =========================================================

CREATE TABLE DoctorSchedule (
    slot_id        SERIAL PRIMARY KEY,
    doctor_id      INT       NOT NULL REFERENCES Doctor(person_id),
    slot_start     TIMESTAMP NOT NULL,
    slot_end       TIMESTAMP NOT NULL,
    -- Bilinçli denormalizasyon: aktif randevu varlığıyla aynı bilgi;
    -- randevu alma/iptal transaction'larında birlikte güncellenir.
    is_available   BOOLEAN   NOT NULL DEFAULT TRUE,
    UNIQUE (doctor_id, slot_start),
    CHECK (slot_end > slot_start)
);

CREATE TABLE Appointment (
    appointment_id SERIAL PRIMARY KEY,
    patient_id     INT NOT NULL REFERENCES Patient(person_id),
    -- v3: UNIQUE kaldırıldı (aşağıdaki partial unique index'e bakın)
    slot_id        INT NOT NULL
                   REFERENCES DoctorSchedule(slot_id) ON DELETE RESTRICT,
    status         VARCHAR(12) NOT NULL DEFAULT 'ALINDI'
                   CHECK (status IN ('ALINDI', 'IPTAL', 'GELMEDI', 'TAMAMLANDI')),
    created_at     TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_at   TIMESTAMP,
    -- v3: iptal tarihi yalnızca ve yalnızca iptal edilmiş randevuda dolu
    CONSTRAINT chk_appointment_cancelled
        CHECK ((status = 'IPTAL') = (cancelled_at IS NOT NULL))
);

-- v3: Bir slotta aynı anda en fazla bir aktif (iptal edilmemiş) randevu olabilir.
-- İptal edilen randevular geçmiş olarak kalır, slot yeniden alınabilir.
-- Bu bir performans indeksi değil bütünlük kısıtı olduğu için burada duruyor.
CREATE UNIQUE INDEX uq_appointment_active_slot
    ON Appointment (slot_id)
    WHERE status <> 'IPTAL';

-- =========================================================
-- Muayene ve reçete (e-Nabız)
-- =========================================================

CREATE TABLE Visit (
    visit_id       SERIAL PRIMARY KEY,
    -- v3: randevusuz ziyaret yok -> NOT NULL; muayenesi olan randevu silinemez -> RESTRICT
    appointment_id INT NOT NULL UNIQUE
                   REFERENCES Appointment(appointment_id) ON DELETE RESTRICT,
    -- Bilinçli denormalizasyon (tarihsel kurum bilgisi + sorgu performansı).
    -- Randevu/slot/doktor ile tutarlılığı 01_triggers.sql denetler.
    patient_id     INT NOT NULL REFERENCES Patient(person_id),
    doctor_id      INT NOT NULL REFERENCES Doctor(person_id),
    institution_id INT NOT NULL REFERENCES Institution(institution_id),
    visit_date     TIMESTAMP NOT NULL,
    complaint      TEXT,
    notes          TEXT
);

-- v3: ICD-10 tanı kataloğu. Tanının standart adı Diagnosis'te tekrar tekrar saklanmaz;
-- aksi hâlde icd_code -> ad bağımlılığı Diagnosis'i 3NF dışına çıkarırdı (rapor 4.6).
CREATE TABLE IcdCode (
    icd_code VARCHAR(10)  PRIMARY KEY,
    name     VARCHAR(200) NOT NULL
);

CREATE TABLE Diagnosis (
    diagnosis_id SERIAL PRIMARY KEY,
    visit_id     INT NOT NULL REFERENCES Visit(visit_id) ON DELETE CASCADE,
    icd_code     VARCHAR(10) NOT NULL REFERENCES IcdCode(icd_code),
    note         TEXT,                     -- doktorun bu tanıya özel serbest notu (isteğe bağlı)
    -- Aynı muayenede aynı tanı iki kez konmaz (EER'de VISIT-ICD_CODE M:N ilişkisi)
    CONSTRAINT uq_diagnosis_visit_code UNIQUE (visit_id, icd_code)
);

CREATE TABLE Medicine (
    medicine_id       SERIAL PRIMARY KEY,
    name              VARCHAR(150) NOT NULL,
    active_ingredient VARCHAR(150),
    form              VARCHAR(50)
);

CREATE TABLE Prescription (
    prescription_id SERIAL PRIMARY KEY,
    -- Reçete yasal belge: muayene silinirken reçete yanlışlıkla silinmesin (RESTRICT)
    visit_id        INT NOT NULL REFERENCES Visit(visit_id) ON DELETE RESTRICT,
    issued_at       TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    prescription_no VARCHAR(30) NOT NULL UNIQUE
);

CREATE TABLE PrescriptionItem (
    prescription_id INT NOT NULL REFERENCES Prescription(prescription_id) ON DELETE CASCADE,
    medicine_id     INT NOT NULL REFERENCES Medicine(medicine_id),
    dose            VARCHAR(50),
    frequency       VARCHAR(50),
    duration_days   INT CHECK (duration_days > 0),
    PRIMARY KEY (prescription_id, medicine_id)
);

-- =========================================================
-- Tahlil
-- =========================================================

CREATE TABLE LabTest (
    test_id SERIAL PRIMARY KEY,
    name    VARCHAR(100) NOT NULL,
    unit    VARCHAR(20),
    ref_min NUMERIC(10,2),
    ref_max NUMERIC(10,2),
    -- v3: referans aralığı tutarlı olmalı (biri NULL ise CHECK geçer)
    CONSTRAINT chk_labtest_ref_range CHECK (ref_min <= ref_max)
);

CREATE TABLE LabResult (
    result_id    SERIAL PRIMARY KEY,
    visit_id     INT NOT NULL REFERENCES Visit(visit_id) ON DELETE CASCADE,
    test_id      INT NOT NULL REFERENCES LabTest(test_id),
    result_value NUMERIC(10,2) NOT NULL,
    result_date  TIMESTAMP NOT NULL
);

-- =========================================================
-- Veri paylaşım izni
-- =========================================================

CREATE TABLE DataShare (
    share_id   SERIAL PRIMARY KEY,
    patient_id INT NOT NULL REFERENCES Patient(person_id) ON DELETE CASCADE,
    doctor_id  INT NOT NULL REFERENCES Doctor(person_id),
    -- v3: değer listesi
    scope      VARCHAR(50) NOT NULL
               CHECK (scope IN ('TUMU', 'MUAYENE', 'RECETE', 'TAHLIL')),
    granted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP NOT NULL,
    CHECK (expires_at > granted_at)
);
