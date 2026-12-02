-- =========================================================
-- BIL372 şema v3 — Performans indeksleri
-- 6 performans indeksi. Ara rapor Bölüm 6'daki plandan iki indeks (idx_schedule_doctor_start,
-- idx_diagnosis_visit) UNIQUE kısıtlarının indeksleriyle örtüştüğü için kaldırıldı (gerekçeler aşağıda).
-- Bütünlük amaçlı partial unique index (uq_appointment_active_slot) 00_schema.sql'de.
-- Modüller kendi indekslerini bu dosyada kendi bölümlerine ekler.
-- Toplu yüklemede bu dosyayı veriden SONRA çalıştırmak yüklemeyi hızlandırır.
-- =========================================================

-- ---------- Randevu (Zeynep) ----------
CREATE INDEX idx_appointment_patient_status ON Appointment (patient_id, status);
-- idx_schedule_doctor_start (doctor_id, slot_start) KALDIRILDI: DoctorSchedule'daki
-- UNIQUE (doctor_id, slot_start) kısıtı aynı sütunlarda zaten bir indeks oluşturuyor
-- (doctorschedule_doctor_id_slot_start_key). Aynı işi gören ikinci indeks yalnızca yer
-- kaplar ve her INSERT'i yavaşlatırdı.

-- ---------- Muayene / Tanı / Reçete (Delfin) ----------
CREATE INDEX idx_visit_patient_date         ON Visit (patient_id, visit_date);
-- idx_diagnosis_visit (visit_id) KALDIRILDI: Diagnosis'teki UNIQUE (visit_id, icd_code)
-- kısıtının indeksi (uq_diagnosis_visit_code) visit_id ile başladığı için WHERE visit_id = ?
-- aramalarında da kullanılıyor. Tam ölçekte idx_scan = 0 idi (7,3 MB); ikinci indeks yalnızca
-- yer kaplar ve her INSERT'i yavaşlatırdı.
-- Doktorun muayeneleri (Muayene Kaydı ekranı, Q3): Visit'i doktora göre arar.
CREATE INDEX idx_visit_doctor_date          ON Visit (doctor_id, visit_date);
-- Prescription.visit_id yabancı anahtarı: PostgreSQL FK sütununa kendiliğinden indeks
-- açmaz. Muayenenin reçeteleri (v_visit_history, Q3) ve Visit silinirken RESTRICT
-- denetimi bu indeksi kullanır.
CREATE INDEX idx_prescription_visit         ON Prescription (visit_id);

-- ---------- Tahlil / Paylaşım (İpek) ----------
CREATE INDEX idx_labresult_visit            ON LabResult (visit_id);
CREATE INDEX idx_labresult_test_date        ON LabResult (test_id, result_date);
