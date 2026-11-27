-- =========================================================
-- BIL372 şema v3 — Trigger'lar
-- 00_schema.sql'den sonra çalıştırılır.
-- Hatalar ERRCODE 23514 (check_violation) ile döner; uygulama bunu
-- diğer kısıt ihlalleri gibi yakalayabilir.
-- =========================================================


-- =========================================================
-- 1. Özelleştirme: Person -> Patient / Doctor / Admin
--    Disjoint: bir kişi yalnızca rolüne uygun TEK bir alt tabloda olabilir.
--    Total:    her kişinin rolüne uygun alt tablo satırı olmalıdır.
-- =========================================================

-- 1a. Alt tabloya satır eklenirken Person.role uyumlu mu? (anında denetim)
--     Disjoint özelliği buradan gelir: rolü HASTA olan kişi Doctor'a eklenemez.
CREATE FUNCTION check_subtype_role() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    expected_role TEXT := TG_ARGV[0];
    actual_role   TEXT;
BEGIN
    SELECT role INTO actual_role FROM Person WHERE person_id = NEW.person_id;
    IF NOT FOUND THEN
        RETURN NEW;  -- kişi yok: hatayı yabancı anahtar kısıtı verir
    END IF;
    IF actual_role <> expected_role THEN
        RAISE EXCEPTION '% tablosuna eklenen kişinin (person_id=%) rolü % olmalı, %',
                        TG_TABLE_NAME, NEW.person_id, expected_role, actual_role
              USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_patient_role BEFORE INSERT OR UPDATE OF person_id ON Patient
    FOR EACH ROW EXECUTE FUNCTION check_subtype_role('HASTA');
CREATE TRIGGER trg_doctor_role  BEFORE INSERT OR UPDATE OF person_id ON Doctor
    FOR EACH ROW EXECUTE FUNCTION check_subtype_role('DOKTOR');
CREATE TRIGGER trg_admin_role   BEFORE INSERT OR UPDATE OF person_id ON Admin
    FOR EACH ROW EXECUTE FUNCTION check_subtype_role('ADMIN');


-- 1b. Total özelleştirme (ertelenmiş denetim).
--     Person ve alt tablo satırı aynı transaction içinde art arda eklenir; bu yüzden
--     denetim COMMIT anına ertelenir (DEFERRABLE INITIALLY DEFERRED).
--     Not: toplu yüklemede Person ve alt tabloların COPY'leri aynı
--     BEGIN ... COMMIT bloğunda olmalıdır.
CREATE FUNCTION check_person_specialization(pid INT) RETURNS void
LANGUAGE plpgsql AS $$
DECLARE
    p_role      TEXT;
    has_patient BOOLEAN;
    has_doctor  BOOLEAN;
    has_admin   BOOLEAN;
BEGIN
    SELECT role INTO p_role FROM Person WHERE person_id = pid;
    IF NOT FOUND THEN
        RETURN;  -- kişi de silinmiş: denetlenecek bir şey yok
    END IF;

    has_patient := EXISTS (SELECT 1 FROM Patient WHERE person_id = pid);
    has_doctor  := EXISTS (SELECT 1 FROM Doctor  WHERE person_id = pid);
    has_admin   := EXISTS (SELECT 1 FROM Admin   WHERE person_id = pid);

    -- Total: rolüne uygun alt tablo satırı olmalı
    IF (p_role = 'HASTA'  AND NOT has_patient) OR
       (p_role = 'DOKTOR' AND NOT has_doctor)  OR
       (p_role = 'ADMIN'  AND NOT has_admin) THEN
        RAISE EXCEPTION 'Kişinin (person_id=%) rolü % ama ilgili alt tabloda kaydı yok',
                        pid, p_role
              USING ERRCODE = 'check_violation';
    END IF;

    -- Disjoint: rol sonradan değiştirildiyse eski alt tablo satırı kalmamalı
    IF (has_patient AND p_role <> 'HASTA')  OR
       (has_doctor  AND p_role <> 'DOKTOR') OR
       (has_admin   AND p_role <> 'ADMIN') THEN
        RAISE EXCEPTION 'Kişinin (person_id=%) rolü % ama başka bir alt tabloda da kaydı var',
                        pid, p_role
              USING ERRCODE = 'check_violation';
    END IF;
END;
$$;

-- Person eklendiğinde ya da rolü değiştiğinde
CREATE FUNCTION trg_person_specialization() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM check_person_specialization(NEW.person_id);
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER trg_person_specialization
    AFTER INSERT OR UPDATE OF role ON Person
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION trg_person_specialization();

-- Alt tablo satırı silindiğinde ya da başka kişiye taşındığında
CREATE FUNCTION trg_subtype_specialization() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    PERFORM check_person_specialization(OLD.person_id);
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER trg_patient_specialization
    AFTER DELETE OR UPDATE OF person_id ON Patient
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION trg_subtype_specialization();
CREATE CONSTRAINT TRIGGER trg_doctor_specialization
    AFTER DELETE OR UPDATE OF person_id ON Doctor
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION trg_subtype_specialization();
CREATE CONSTRAINT TRIGGER trg_admin_specialization
    AFTER DELETE OR UPDATE OF person_id ON Admin
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION trg_subtype_specialization();


-- =========================================================
-- 2. Visit tutarlılığı (bilinçli denormalizasyonun güvencesi)
--    Visit.patient_id     = randevudaki hasta
--    Visit.doctor_id      = randevu slotunun doktoru
--    Visit.institution_id = doktorun muayene anındaki kurumu
--    Yalnızca bu sütunlar yazılırken çalışır; doktor sonradan kurum
--    değiştirse bile eski muayenenin notunu güncellemek hata vermez.
-- =========================================================

CREATE FUNCTION check_visit_consistency() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    appt_patient INT;
    slot_doctor  INT;
    doctor_inst  INT;
BEGIN
    SELECT a.patient_id, s.doctor_id
      INTO appt_patient, slot_doctor
      FROM Appointment a
      JOIN DoctorSchedule s ON s.slot_id = a.slot_id
     WHERE a.appointment_id = NEW.appointment_id;
    IF NOT FOUND THEN
        RETURN NEW;  -- randevu yok: hatayı yabancı anahtar kısıtı verir
    END IF;

    IF NEW.patient_id <> appt_patient THEN
        RAISE EXCEPTION 'Visit.patient_id (%) randevudaki hastayla (%) aynı değil',
                        NEW.patient_id, appt_patient
              USING ERRCODE = 'check_violation';
    END IF;

    IF NEW.doctor_id <> slot_doctor THEN
        RAISE EXCEPTION 'Visit.doctor_id (%) randevu slotunun doktoruyla (%) aynı değil',
                        NEW.doctor_id, slot_doctor
              USING ERRCODE = 'check_violation';
    END IF;

    SELECT institution_id INTO doctor_inst FROM Doctor WHERE person_id = NEW.doctor_id;
    IF NEW.institution_id <> doctor_inst THEN
        RAISE EXCEPTION 'Visit.institution_id (%) doktorun kurumuyla (%) aynı değil',
                        NEW.institution_id, doctor_inst
              USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_visit_consistency
    BEFORE INSERT OR UPDATE OF appointment_id, patient_id, doctor_id, institution_id ON Visit
    FOR EACH ROW EXECUTE FUNCTION check_visit_consistency();
