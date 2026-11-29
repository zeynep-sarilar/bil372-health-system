-- =========================================================
-- BIL372 şema v3 — Roller, yetkiler (GRANT/REVOKE) ve satır düzeyi güvenlik (RLS)
-- Sahip: İpek. setup.sql tarafından 03_views.sql'den sonra çalıştırılır.
-- Ara rapor Bölüm 7'deki rol planının uygulaması.
--
-- İki katman:
--   1. GRANT/REVOKE (tablo ve sütun düzeyi): bir rol hangi tabloda hangi işlemi yapabilir?
--   2. RLS (satır düzeyi): o tablonun HANGİ satırlarını görebilir / değiştirebilir?
--      "Hasta yalnızca kendi kayıtlarını görür", "doktor yalnızca kendi muayenelerini ve
--      kendisine izin verilmiş hastaların kayıtlarını görür" kuralları burada.
--
-- Kimlik: Roller kişi değil, rol gruplarıdır (NOLOGIN). Sorguyu yapan kişinin person_id'si
-- oturum ayarı ile verilir:
--     SET ROLE patient_role;
--     SELECT set_config('app.person_id', '43', false);
-- Politikalar bu değeri app_person_id() ile okur. Ayar yoksa app_person_id() NULL döner
-- ve hiçbir satır eşleşmez (güvenli varsayılan).
--
-- Uygulama ile ilişkisi: Uygulama superuser (postgres) ile bağlanır; superuser RLS'den
-- etkilenmez. Uygulamada "kendi kaydı" kısıtı sayfa sorgularında PreparedStatement ile
-- konur (WHERE patient_id = ?). Bu dosyadaki model veritabanı katmanında ikinci bir
-- güvence olarak tasarlandı ve psql'de SET ROLE ile gösterilir (db/tests/roles_test.sql).
-- Gerçek bir dağıtımda uygulama her istekte SET LOCAL ROLE + set_config(..., true)
-- çalıştırarak bu modeli doğrudan kullanır.
--
-- Bilinen sınır: app.person_id'yi oturumu açan herkes değiştirebilir. Bu yüzden model,
-- kimliği güvenilir bir uygulamanın ayarladığı varsayımına dayanır; veritabanına kişi başı
-- doğrudan giriş verilecek olsaydı her kişi için LOGIN rolü ve current_user eşlemesi gerekirdi.
--
-- Dosya tekrar çalıştırılabilir: roller varsa yeniden oluşturulmaz (roller veritabanına değil
-- sunucuya aittir, dropdb ile silinmez), politikalar DROP POLICY IF EXISTS ile yenilenir.
-- =========================================================

-- İlk kurulumda DROP POLICY IF EXISTS'in "does not exist, skipping" bildirimlerini gizle;
-- uyarılar (WARNING) ve hatalar yine görünür. Dosyanın sonunda eski hâline döner.
SET client_min_messages = warning;


-- ---------------------------------------------------------
-- 1. Roller
-- ---------------------------------------------------------
DO $$
DECLARE
    r TEXT;
BEGIN
    FOREACH r IN ARRAY ARRAY['admin_role', 'doctor_role', 'patient_role'] LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
            EXECUTE format('CREATE ROLE %I NOLOGIN', r);
        END IF;
    END LOOP;
END $$;


-- ---------------------------------------------------------
-- 2. Kimlik ve yardımcı fonksiyonlar
-- ---------------------------------------------------------

-- Oturumdaki kişinin person_id'si (ayar yoksa ya da boşsa NULL).
CREATE OR REPLACE FUNCTION app_person_id() RETURNS INT
LANGUAGE sql STABLE AS $$
    SELECT NULLIF(current_setting('app.person_id', true), '')::INT
$$;

-- Oturumdaki doktorun, verilen kapsam için görebildiği muayenelerin id'leri:
--   kendi muayeneleri  +  kapsamı içeren (aynı kapsam ya da TUMU) GEÇERLİ bir izin vermiş
--   hastaların tüm muayeneleri. Geçerli: granted_at <= şimdi < expires_at.
-- Politikalar bunu "visit_id IN (SELECT doctor_visible_visits('TAHLIL'))" diye kullanır.
--
-- Neden küme döndüren bir fonksiyon? İlk sürümde politika her satır için "bu doktor bu
-- muayeneyi görebilir mi?" diye bir fonksiyon çağırıyordu. Tam ölçekte (262.000 muayene)
-- bu, satır başına bir DataShare araması demekti ve doktor rolüyle tek bir COUNT dakikalarca
-- sürdü. Bu sürüm soruyu sorgu başına BİR kez cevaplar; planlayıcı sonucu idx_visit_doctor_date,
-- idx_visit_patient_date ve visit_id indeksleriyle birleştirir (milisaniyeler).
--
-- Neden SECURITY DEFINER? Fonksiyon sahibinin (kurulumu yapan superuser) yetkisiyle çalışır
-- ve Visit'i RLS'ye takılmadan okur. Okumasaydı LabResult politikası Visit politikasına
-- takılırdı: doktora yalnızca TAHLIL izni verilmişse Visit satırını göremez, dolayısıyla
-- tahlili de göremezdi. Ayrıca politikaların birbirini çağırması sonsuz döngü riskidir.
-- search_path sabitlenir: başka şemadaki aynı adlı bir tablonun araya sokulmasını önler.
CREATE OR REPLACE FUNCTION doctor_visible_visits(p_scope TEXT) RETURNS SETOF INT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT v.visit_id
      FROM Visit v
     WHERE v.doctor_id = app_person_id()
    UNION
    SELECT v.visit_id
      FROM DataShare s
      JOIN Visit v ON v.patient_id = s.patient_id
     WHERE s.doctor_id = app_person_id()
       AND s.scope IN ('TUMU', p_scope)
       AND s.granted_at <= LOCALTIMESTAMP
       AND s.expires_at >  LOCALTIMESTAMP
$$;

-- INSERT denetimi için: eklenen satırın muayenesi kimin? (Yalnızca eklenen satır için
-- çağrılır, satır başına maliyeti sorun değildir.)
CREATE OR REPLACE FUNCTION visit_doctor(p_visit_id INT) RETURNS INT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT doctor_id FROM Visit WHERE visit_id = p_visit_id
$$;

CREATE OR REPLACE FUNCTION prescription_visit(p_prescription_id INT) RETURNS INT
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public AS $$
    SELECT visit_id FROM Prescription WHERE prescription_id = p_prescription_id
$$;

-- Fonksiyonları herkes çalıştırabilir (varsayılan); yalnızca id döndürürler.


-- ---------------------------------------------------------
-- 3. Tablo ve sütun yetkileri (GRANT / REVOKE)
-- ---------------------------------------------------------

-- Önce her şey kapalı: PUBLIC (tüm roller) hiçbir tabloya erişemez.
REVOKE ALL ON ALL TABLES    IN SCHEMA public FROM PUBLIC;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO admin_role, doctor_role, patient_role;

-- ---- admin_role: tüm yetkiler (ara rapor Bölüm 7) ----
GRANT ALL PRIVILEGES ON ALL TABLES    IN SCHEMA public TO admin_role;
GRANT ALL PRIVILEGES ON ALL SEQUENCES IN SCHEMA public TO admin_role;

-- ---- Ortak okuma (doktor ve hasta): katalog ve kurum bilgileri ----
GRANT SELECT ON Institution, Department, InstitutionDepartment, Doctor, Patient,
                DoctorSchedule, LabTest, Medicine, IcdCode
      TO doctor_role, patient_role;
-- Person: sütun düzeyinde. TC no, telefon, e-posta ve şifre özeti başkalarına kapalı.
GRANT SELECT (person_id, first_name, last_name, gender, role) ON Person
      TO doctor_role, patient_role;

-- ---- doctor_role ----
-- Ara rapor: kendi hastalarının Visit, Diagnosis, Prescription, LabResult kayıtlarında
-- SELECT/INSERT; Appointment üzerinde SELECT. Hangi satırlar: RLS (aşağıda).
GRANT SELECT, INSERT ON Visit, Diagnosis, Prescription, PrescriptionItem, LabResult
      TO doctor_role;
GRANT SELECT ON Appointment, DataShare TO doctor_role;
-- Günlük Randevular: randevuyu TAMAMLANDI / GELMEDI işaretleme -> yalnızca status sütunu.
GRANT UPDATE (status) ON Appointment TO doctor_role;
GRANT USAGE ON SEQUENCE visit_visit_id_seq, diagnosis_diagnosis_id_seq,
                        prescription_prescription_id_seq, labresult_result_id_seq
      TO doctor_role;

-- ---- patient_role ----
-- Ara rapor: kendi sağlık kayıtları üzerinde SELECT; Appointment üzerinde INSERT/UPDATE;
-- DataShare üzerinde SELECT/INSERT ve izni geri alma.
GRANT SELECT ON Visit, Diagnosis, Prescription, PrescriptionItem, LabResult TO patient_role;
GRANT SELECT, INSERT ON Appointment, DataShare TO patient_role;
-- Randevu iptali (TX2): yalnızca durum ve iptal zamanı değişebilir.
GRANT UPDATE (status, cancelled_at) ON Appointment TO patient_role;
-- Randevu alma/iptal (TX1/TX2) slotun is_available bilgisini de günceller.
GRANT UPDATE (is_available) ON DoctorSchedule TO patient_role;
-- İzni geri alma: satır silinmez, expires_at geri alma anına çekilir (geçmiş korunur,
-- Q5 gibi sorgular geçmiş izinleri de sayabilir). Bu yüzden DELETE yerine yalnızca bu sütun.
GRANT UPDATE (expires_at) ON DataShare TO patient_role;
GRANT USAGE ON SEQUENCE appointment_appointment_id_seq, datashare_share_id_seq
      TO patient_role;

-- ---- View'lar ----
-- Tüm view'lar security_invoker = true ile tanımlı (03_views.sql kuralı): view'ı okuyan rol,
-- alttaki tablolarda da yetkili olmalı ve RLS view üzerinden de uygulanır. Bu yüzden
-- view'lara SELECT vermek ek bir erişim açmaz. Kural ihlal edilmişse (security_invoker
-- olmayan bir view) uyarı verilir ve o view'a yetki verilmez: öyle bir view sahibinin
-- (superuser) yetkisiyle çalışıp RLS'yi atlardı.
DO $$
DECLARE
    v RECORD;
BEGIN
    FOR v IN
        SELECT c.relname,
               coalesce('security_invoker=true' = ANY (c.reloptions), false) AS invoker
          FROM pg_class c
          JOIN pg_namespace n ON n.oid = c.relnamespace
         WHERE n.nspname = 'public' AND c.relkind = 'v'
    LOOP
        IF v.invoker THEN
            EXECUTE format('GRANT SELECT ON %I TO doctor_role, patient_role', v.relname);
        ELSE
            RAISE WARNING '% security_invoker değil; doctor_role/patient_role yetkisi verilmedi',
                          v.relname;
        END IF;
    END LOOP;
END $$;


-- ---------------------------------------------------------
-- 4. Satır düzeyi güvenlik (RLS)
-- ---------------------------------------------------------
-- RLS açık bir tabloda, bir rol için hiçbir politika yoksa o rol HİÇBİR satırı göremez.
-- Politikalar "TO <rol>" ile role özeldir; aynı rol ve işlem için birden fazla politika
-- varsa OR ile birleşir. USING: hangi mevcut satırlar görülür/değiştirilir.
-- WITH CHECK: eklenen ya da güncellenen satırın yeni hâli bu koşulu sağlamalı.
-- Tablo sahibi ve superuser RLS'den etkilenmez (uygulama ve toplu yükleme bu yüzden etkilenmez).

-- Hasta tarafı: muayeneye bağlı tablolarda (Diagnosis, Prescription, LabResult) koşul
-- "visit_id IN (hastanın kendi muayeneleri)" biçimindedir. Alt sorgu Visit'i hasta rolüyle
-- okur (Visit politikası da aynı koşulu uygular) ve idx_visit_patient_date'i kullanır.
-- Doktor tarafı: "visit_id IN (SELECT doctor_visible_visits('<kapsam>'))" (bkz. 2. bölüm).
-- Her iki biçim de sorgu başına bir kez hesaplanır; satır başına fonksiyon çağrısı yoktur.

-- ---- Appointment ----
ALTER TABLE Appointment ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS appointment_admin   ON Appointment;
DROP POLICY IF EXISTS appointment_patient ON Appointment;
DROP POLICY IF EXISTS appointment_doctor  ON Appointment;
CREATE POLICY appointment_admin ON Appointment TO admin_role
    USING (true) WITH CHECK (true);
-- Hasta: yalnızca kendi randevuları; başkası adına randevu alamaz/değiştiremez.
CREATE POLICY appointment_patient ON Appointment TO patient_role
    USING (patient_id = app_person_id())
    WITH CHECK (patient_id = app_person_id());
-- Doktor: kendi slotlarındaki randevular (görme ve durum işaretleme).
-- Slotlar UNIQUE (doctor_id, slot_start) indeksiyle bulunur.
CREATE POLICY appointment_doctor ON Appointment TO doctor_role
    USING (slot_id IN (SELECT s.slot_id FROM DoctorSchedule s
                        WHERE s.doctor_id = app_person_id()));

-- ---- Visit (kapsam: MUAYENE) ----
ALTER TABLE Visit ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS visit_admin          ON Visit;
DROP POLICY IF EXISTS visit_patient        ON Visit;
DROP POLICY IF EXISTS visit_doctor_select  ON Visit;
DROP POLICY IF EXISTS visit_doctor_insert  ON Visit;
CREATE POLICY visit_admin ON Visit TO admin_role USING (true) WITH CHECK (true);
CREATE POLICY visit_patient ON Visit FOR SELECT TO patient_role
    USING (patient_id = app_person_id());
CREATE POLICY visit_doctor_select ON Visit FOR SELECT TO doctor_role
    USING (visit_id IN (SELECT doctor_visible_visits('MUAYENE')));
CREATE POLICY visit_doctor_insert ON Visit FOR INSERT TO doctor_role
    WITH CHECK (doctor_id = app_person_id());

-- ---- Diagnosis (kapsam: MUAYENE) ----
ALTER TABLE Diagnosis ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS diagnosis_admin          ON Diagnosis;
DROP POLICY IF EXISTS diagnosis_patient        ON Diagnosis;
DROP POLICY IF EXISTS diagnosis_doctor_select  ON Diagnosis;
DROP POLICY IF EXISTS diagnosis_doctor_insert  ON Diagnosis;
CREATE POLICY diagnosis_admin ON Diagnosis TO admin_role USING (true) WITH CHECK (true);
CREATE POLICY diagnosis_patient ON Diagnosis FOR SELECT TO patient_role
    USING (visit_id IN (SELECT v.visit_id FROM Visit v WHERE v.patient_id = app_person_id()));
CREATE POLICY diagnosis_doctor_select ON Diagnosis FOR SELECT TO doctor_role
    USING (visit_id IN (SELECT doctor_visible_visits('MUAYENE')));
CREATE POLICY diagnosis_doctor_insert ON Diagnosis FOR INSERT TO doctor_role
    WITH CHECK (visit_doctor(visit_id) = app_person_id());

-- ---- Prescription (kapsam: RECETE) ----
ALTER TABLE Prescription ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS prescription_admin          ON Prescription;
DROP POLICY IF EXISTS prescription_patient        ON Prescription;
DROP POLICY IF EXISTS prescription_doctor_select  ON Prescription;
DROP POLICY IF EXISTS prescription_doctor_insert  ON Prescription;
CREATE POLICY prescription_admin ON Prescription TO admin_role USING (true) WITH CHECK (true);
CREATE POLICY prescription_patient ON Prescription FOR SELECT TO patient_role
    USING (visit_id IN (SELECT v.visit_id FROM Visit v WHERE v.patient_id = app_person_id()));
CREATE POLICY prescription_doctor_select ON Prescription FOR SELECT TO doctor_role
    USING (visit_id IN (SELECT doctor_visible_visits('RECETE')));
CREATE POLICY prescription_doctor_insert ON Prescription FOR INSERT TO doctor_role
    WITH CHECK (visit_doctor(visit_id) = app_person_id());

-- ---- PrescriptionItem (reçetesi üzerinden, kapsam: RECETE) ----
-- Alt sorgu Prescription'ı sorguyu yapan rolle okur; Prescription'ın politikası (hasta: kendi
-- reçeteleri, doktor: RECETE kapsamı) burada da geçerli olur. Ayrı bir kural yazılmaz.
ALTER TABLE PrescriptionItem ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS prescriptionitem_admin          ON PrescriptionItem;
DROP POLICY IF EXISTS prescriptionitem_patient        ON PrescriptionItem;
DROP POLICY IF EXISTS prescriptionitem_doctor_select  ON PrescriptionItem;
DROP POLICY IF EXISTS prescriptionitem_doctor_insert  ON PrescriptionItem;
CREATE POLICY prescriptionitem_admin ON PrescriptionItem TO admin_role
    USING (true) WITH CHECK (true);
CREATE POLICY prescriptionitem_patient ON PrescriptionItem FOR SELECT TO patient_role
    USING (prescription_id IN (SELECT pr.prescription_id FROM Prescription pr));
CREATE POLICY prescriptionitem_doctor_select ON PrescriptionItem FOR SELECT TO doctor_role
    USING (prescription_id IN (SELECT pr.prescription_id FROM Prescription pr));
CREATE POLICY prescriptionitem_doctor_insert ON PrescriptionItem FOR INSERT TO doctor_role
    WITH CHECK (visit_doctor(prescription_visit(prescription_id)) = app_person_id());

-- ---- LabResult (kapsam: TAHLIL) ----
-- Not: Yalnızca TAHLIL izni veren hastanın sonuçları LabResult'ta doktora görünür, ama
-- v_lab_result_detail'de görünmez: view sonucu muayene bilgileriyle (tarih, kurum, doktor)
-- birleştirir ve muayene satırı MUAYENE kapsamındadır. Bu bilinçli bir sonuçtur: TAHLIL izni
-- sonuç değerlerini açar, muayene kaydını (şikâyet, not) açmaz.
ALTER TABLE LabResult ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS labresult_admin          ON LabResult;
DROP POLICY IF EXISTS labresult_patient        ON LabResult;
DROP POLICY IF EXISTS labresult_doctor_select  ON LabResult;
DROP POLICY IF EXISTS labresult_doctor_insert  ON LabResult;
CREATE POLICY labresult_admin ON LabResult TO admin_role USING (true) WITH CHECK (true);
CREATE POLICY labresult_patient ON LabResult FOR SELECT TO patient_role
    USING (visit_id IN (SELECT v.visit_id FROM Visit v WHERE v.patient_id = app_person_id()));
CREATE POLICY labresult_doctor_select ON LabResult FOR SELECT TO doctor_role
    USING (visit_id IN (SELECT doctor_visible_visits('TAHLIL')));
-- Doktor yalnızca kendi muayenesine sonuç girer (izinli hastanın başka doktordaki
-- muayenesine değil).
CREATE POLICY labresult_doctor_insert ON LabResult FOR INSERT TO doctor_role
    WITH CHECK (visit_doctor(visit_id) = app_person_id());

-- ---- DataShare ----
ALTER TABLE DataShare ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS datashare_admin   ON DataShare;
DROP POLICY IF EXISTS datashare_patient ON DataShare;
DROP POLICY IF EXISTS datashare_doctor  ON DataShare;
CREATE POLICY datashare_admin ON DataShare TO admin_role USING (true) WITH CHECK (true);
-- Hasta: yalnızca kendi verdiği izinler; başkası adına izin veremez.
CREATE POLICY datashare_patient ON DataShare TO patient_role
    USING (patient_id = app_person_id())
    WITH CHECK (patient_id = app_person_id());
-- Doktor: yalnızca kendisine verilmiş izinleri görür (SELECT dışında yetkisi yok).
CREATE POLICY datashare_doctor ON DataShare FOR SELECT TO doctor_role
    USING (doctor_id = app_person_id());

-- İlk sürümdeki satır başına fonksiyonlar (yerlerini doctor_visible_visits aldı). Dosya eski
-- sürümle kurulmuş bir veritabanında tekrar çalıştırılırsa kaldırılır; yeni kurulumda yoktur.
DROP FUNCTION IF EXISTS doctor_can_see_visit(INT, TEXT);
DROP FUNCTION IF EXISTS doctor_has_share(INT, TEXT);
DROP FUNCTION IF EXISTS visit_patient(INT);

RESET client_min_messages;
