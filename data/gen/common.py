"""
Veri üretici çatısı: tüm modüllerin ortak kullandığı yardımcılar.

Kurallar (her modül bunlara uyar):
  * Her tablo için tek bir CSV dosyası yazılır: data/out/<tablo_adı_küçük>.csv
    Sütun sırası COLUMNS sözlüğündeki gibidir (00_schema.sql ile aynı).
  * ID'ler veritabanına bırakılmaz, üretici verir: ctx.next_id("Visit").
    Böylece bir modül, başka modülün ürettiği satırlara FK ile bağlanabilir.
    load.sql yüklemeden sonra SERIAL sayaçlarını (setval) günceller.
  * Satırlar belleğe toplanmaz, ctx.emit(...) ile hemen dosyaya yazılır.
    Sonraki modüllerin ihtiyaç duyduğu bilgiler (ör. doktor listesi)
    ctx.shared sözlüğünde saklanır.
  * NULL değer için None verilir (CSV'de boş alan olur, COPY bunu NULL okur).
  * Her modül kendi rastgele sayı üretecini kullanır: ctx.rng_for("visits").
    Seed sabittir; bir modülü değiştirmek diğer modüllerin verisini değiştirmez.
"""

import base64
import csv
import hashlib
import random
from pathlib import Path

# Tablo -> CSV sütunları (00_schema.sql ile aynı sırada).
COLUMNS = {
    "Person": ["person_id", "tc_no", "first_name", "last_name", "birth_date", "gender",
               "phone", "email", "password_hash", "role"],
    "Institution": ["institution_id", "name", "type", "city", "district"],
    "Department": ["department_id", "name"],
    "InstitutionDepartment": ["institution_id", "department_id"],
    "Doctor": ["person_id", "diploma_no", "title", "institution_id", "department_id"],
    "Patient": ["person_id", "blood_type", "family_doctor_id"],
    "Admin": ["person_id", "admin_level"],
    "DoctorSchedule": ["slot_id", "doctor_id", "slot_start", "slot_end", "is_available"],
    "Appointment": ["appointment_id", "patient_id", "slot_id", "status", "created_at",
                    "cancelled_at"],
    "Visit": ["visit_id", "appointment_id", "patient_id", "doctor_id", "institution_id",
              "visit_date", "complaint", "notes"],
    "IcdCode": ["icd_code", "name"],
    "Diagnosis": ["diagnosis_id", "visit_id", "icd_code", "note"],
    "Medicine": ["medicine_id", "name", "active_ingredient", "form"],
    "Prescription": ["prescription_id", "visit_id", "issued_at", "prescription_no"],
    "PrescriptionItem": ["prescription_id", "medicine_id", "dose", "frequency",
                         "duration_days"],
    "LabTest": ["test_id", "name", "unit", "ref_min", "ref_max"],
    "LabResult": ["result_id", "visit_id", "test_id", "result_value", "result_date"],
    "DataShare": ["share_id", "patient_id", "doctor_id", "scope", "granted_at",
                  "expires_at"],
}

# Ölçek ayarları. Modüller hedef sayıları buradan okur.
# "full" ölçekte Appointment, Visit, Diagnosis, LabResult >= 250.000 satır olmalı.
SCALES = {
    "small": {
        "institutions": 5,
        "departments": 8,
        "doctors": 40,
        "patients": 1_000,
        "admins": 2,
        "appointments": 3_000,
        "lab_results_per_visit": 1.2,
    },
    "full": {
        "institutions": 25,
        "departments": 15,
        "doctors": 400,
        "patients": 60_000,
        "admins": 5,
        "appointments": 360_000,   # ~%73'ü TAMAMLANDI (GELMEDI/IPTAL/gelecek ALINDI hariç) -> ~262k Visit
        "lab_results_per_visit": 1.2,
    },
}

# Tüm sentetik kullanıcıların şifresi (demo için). Uygulama girişinde kullanılır.
DEMO_PASSWORD = "Parola123"
PBKDF2_ITERATIONS = 120_000


def hash_password(password: str, salt: bytes) -> str:
    """PBKDF2-SHA256. Biçim uygulamadaki PasswordHasher.java ile aynıdır:
    pbkdf2_sha256$<iterasyon>$<salt base64>$<hash base64>"""
    digest = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, PBKDF2_ITERATIONS)
    return "pbkdf2_sha256${}${}${}".format(
        PBKDF2_ITERATIONS,
        base64.b64encode(salt).decode(),
        base64.b64encode(digest).decode(),
    )


class Context:
    def __init__(self, scale: str, seed: int, out_dir: Path):
        self.scale_name = scale
        self.scale = SCALES[scale]
        self.seed = seed
        self.out_dir = out_dir
        self.shared = {}            # modüller arası paylaşılan bilgiler
        self._ids = {}
        self._files = {}
        self._writers = {}
        self.counts = {t: 0 for t in COLUMNS}
        out_dir.mkdir(parents=True, exist_ok=True)
        for table, cols in COLUMNS.items():
            f = open(out_dir / f"{table.lower()}.csv", "w", newline="", encoding="utf-8")
            w = csv.writer(f)
            w.writerow(cols)
            self._files[table] = f
            self._writers[table] = w
        # Her kişi için ayrı PBKDF2 hesaplamak çok yavaş (60.000 kişi).
        # Bunun yerine farklı salt'larla 64 hash'lik bir havuz hazırlanır.
        rng = self.rng_for("password-pool")
        self._password_pool = [hash_password(DEMO_PASSWORD, rng.randbytes(16))
                               for _ in range(64)]

    def rng_for(self, module: str) -> random.Random:
        """Modüle özel, sabit seed'li rastgele sayı üreteci."""
        return random.Random(f"{self.seed}-{module}")

    def next_id(self, table: str) -> int:
        self._ids[table] = self._ids.get(table, 0) + 1
        return self._ids[table]

    def emit(self, table: str, row) -> None:
        """Bir satırı tablonun CSV dosyasına yazar. row: COLUMNS[table] sırasında tuple."""
        expected = len(COLUMNS[table])
        if len(row) != expected:
            raise ValueError(f"{table}: {expected} sütun bekleniyordu, {len(row)} geldi: {row}")
        self._writers[table].writerow(
            ["t" if v is True else "f" if v is False else v for v in row])
        self.counts[table] += 1

    def password_hash(self, person_id: int) -> str:
        return self._password_pool[person_id % len(self._password_pool)]

    def close(self) -> None:
        for f in self._files.values():
            f.close()


def fmt_ts(dt) -> str:
    return dt.strftime("%Y-%m-%d %H:%M:%S")
