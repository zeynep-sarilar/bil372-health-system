-- =========================================================
-- BIL372 şema v3 — Performans indeksleri
-- Ara rapor Bölüm 6'daki 6 indeks. Bütünlük amaçlı partial unique index
-- (uq_appointment_active_slot) 00_schema.sql'de.
-- Modüller kendi indekslerini bu dosyada kendi bölümlerine ekler.
-- Toplu yüklemede bu dosyayı veriden SONRA çalıştırmak yüklemeyi hızlandırır.
-- =========================================================

-- ---------- Randevu (Zeynep) ----------
CREATE INDEX idx_appointment_patient_status ON Appointment (patient_id, status);
-- NOT: DoctorSchedule'daki UNIQUE (doctor_id, slot_start) kısıtı zaten aynı
-- sütunlarda bir indeks oluşturuyor; bu indeks onun kopyası. Kaldırılması grupta
-- tartışılacak (performans karşılaştırmasında DROP edilse bile UNIQUE indeksi kalır).
CREATE INDEX idx_schedule_doctor_start      ON DoctorSchedule (doctor_id, slot_start);

-- ---------- Muayene / Tanı / Reçete (Delfin) ----------
CREATE INDEX idx_visit_patient_date         ON Visit (patient_id, visit_date);
CREATE INDEX idx_diagnosis_visit            ON Diagnosis (visit_id);

-- ---------- Tahlil / Paylaşım (İpek) ----------
CREATE INDEX idx_labresult_visit            ON LabResult (visit_id);
CREATE INDEX idx_labresult_test_date        ON LabResult (test_id, result_date);
