-- BIL372 MHRS + e-Nabız veritabanı şeması (PostgreSQL)
-- Kaynak: BIL372_Ara_Rapor, Bölüm 3-4 ve 6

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
    phone         VARCHAR(20) NOT NULL,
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
    person_id      INT PRIMARY KEY REFERENCES Person(person_id),
    diploma_no     VARCHAR(30) NOT NULL UNIQUE,
    title          VARCHAR(50),
    institution_id INT NOT NULL,
    department_id  INT NOT NULL,
    FOREIGN KEY (institution_id, department_id)
        REFERENCES InstitutionDepartment (institution_id, department_id)
);

CREATE TABLE Patient (
    person_id        INT PRIMARY KEY REFERENCES Person(person_id) ON DELETE CASCADE,
    blood_type       VARCHAR(3),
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
    is_available   BOOLEAN   NOT NULL DEFAULT TRUE,
    UNIQUE (doctor_id, slot_start),
    CHECK (slot_end > slot_start)
);

CREATE TABLE Appointment (
    appointment_id SERIAL PRIMARY KEY,
    patient_id     INT NOT NULL REFERENCES Patient(person_id),
    slot_id        INT NOT NULL UNIQUE
                   REFERENCES DoctorSchedule(slot_id) ON DELETE RESTRICT,
    status         VARCHAR(12) NOT NULL DEFAULT 'ALINDI'
                   CHECK (status IN ('ALINDI', 'IPTAL', 'GELMEDI', 'TAMAMLANDI')),
    created_at     TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_at   TIMESTAMP
);

-- =========================================================
-- Muayene ve reçete (e-Nabız)
-- =========================================================

CREATE TABLE Visit (
    visit_id       SERIAL PRIMARY KEY,
    appointment_id INT UNIQUE
                   REFERENCES Appointment(appointment_id) ON DELETE SET NULL,  -- randevusuz (acil) ziyaret için NULL
    patient_id     INT NOT NULL REFERENCES Patient(person_id),
    doctor_id      INT NOT NULL REFERENCES Doctor(person_id),
    institution_id INT NOT NULL REFERENCES Institution(institution_id),
    visit_date     TIMESTAMP NOT NULL,
    complaint      TEXT,
    notes          TEXT
);

CREATE TABLE Diagnosis (
    diagnosis_id SERIAL PRIMARY KEY,
    visit_id     INT NOT NULL REFERENCES Visit(visit_id) ON DELETE CASCADE,
    icd_code     VARCHAR(10) NOT NULL,
    description  TEXT
);

CREATE TABLE Medicine (
    medicine_id       SERIAL PRIMARY KEY,
    name              VARCHAR(150) NOT NULL,
    active_ingredient VARCHAR(150),
    form              VARCHAR(50)
);

CREATE TABLE Prescription (
    prescription_id SERIAL PRIMARY KEY,
    visit_id        INT NOT NULL REFERENCES Visit(visit_id),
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
    ref_max NUMERIC(10,2)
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
    scope      VARCHAR(50) NOT NULL,
    granted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP NOT NULL,
    CHECK (expires_at > granted_at)
);

-- =========================================================
-- İndeksler (Bölüm 6)
-- =========================================================

CREATE INDEX idx_appointment_patient_status ON Appointment (patient_id, status);
CREATE INDEX idx_visit_patient_date         ON Visit (patient_id, visit_date);
CREATE INDEX idx_labresult_visit            ON LabResult (visit_id);
CREATE INDEX idx_labresult_test_date        ON LabResult (test_id, result_date);
CREATE INDEX idx_diagnosis_visit            ON Diagnosis (visit_id);
CREATE INDEX idx_schedule_doctor_start      ON DoctorSchedule (doctor_id, slot_start);
