# BIL372 MHRS + e-Nabız — Yol Haritası

Son teslim: **3 Aralık 2026, 23:59** (son rapor + tüm tasarım/uyarlama/kod dosyaları).
Kaynaklar: `docs/Proje_Tanimi.pdf` (şartlar), `docs/BIL372_Ara_Rapor1.pdf` (ara rapor), `db/00_schema.sql` (şema v3; kurulum: `db/setup.sql`).

> **Proje rehberinden iki bağlayıcı kural**
> 1. *"Ekip üyelerinin projeye katkısı eşit olacak ve her üye projenin tüm aşamalarında görev alacaktır."*
>    Bu yüzden iş katmana göre değil **modüle göre** bölündü: herkes kendi modülünün veritabanı, veri,
>    uygulama ve rapor işlerini baştan sona yapar.
> 2. *"Uygulama programı iki ya da üç katmanlı olacak ve ODBC/JDBC kullanarak veritabanına ulaşacaktır."*
>    Bu yüzden uygulama Java + JDBC ile yazılır.

---

## 1. Alınan kararlar

| Konu | Karar | Gerekçe (rapora girecek) |
|---|---|---|
| Uygulama | **Java 17 + Spring Boot 3 + düz JDBC + Thymeleaf** | ODBC/JDBC şartını birebir karşılar. PostgreSQL JDBC sürücüsü Maven bağımlılığı olarak gelir, ek kurulum gerekmez. Transaction'lar `setAutoCommit(false)` / `commit()` / `rollback()` ile kodda açıkça görünür. |
| Mimari | 3 katman: Tarayıcı → Spring Boot (sunucu tarafında üretilen HTML) → PostgreSQL | Ayrı frontend derlemesi yok, kurulumu basit. |
| VTYS | PostgreSQL 16 veya üstü (ortak alt sınır) | Partial index, RLS, `COPY`, window function desteği. |
| Veri üretimi | Python 3 (yalnızca standart kütüphane) → CSV → `COPY` | Ek paket kurulumu yok; `COPY` toplu yükleme şartını karşılar. |
| İptal edilen slot | `Appointment.slot_id` üzerindeki UNIQUE kaldırılır; yerine `UNIQUE INDEX ... WHERE status <> 'IPTAL'` eklenir | İptal geçmişi korunur, slot yeniden alınabilir. |
| Özelleştirme (Person.role) | Trigger ile veritabanında denetlenir | Disjoint + total özelleştirme veritabanı tarafından zorlanır. |
| Visit | **Randevusuz ziyaret yok** → `Visit.appointment_id` NOT NULL olur. `patient_id`, `doctor_id`, `institution_id` sütunları **kalır**. Bir trigger, bu değerlerin randevudaki hasta, slotun doktoru ve doktorun o anki kurumuyla aynı olmasını denetler | **Bilinçli denormalizasyon** (normalizasyon bölümünde tartışılır): (1) `institution_id`, muayenenin yapıldığı kurumu tarihsel olarak saklar; doktor sonradan kurum değiştirse bile kayıt doğru kalır. (2) Hasta geçmişi ve analitik sorgular, büyük tablolarda Appointment → DoctorSchedule zincirine JOIN yapmadan `Visit(patient_id, visit_date)` indeksini kullanır. Tutarlılığı trigger sağlar. Ara rapordaki "randevusuz (acil) ziyaret" ifadesi son raporda güncellenmeli. |

### Onay bekleyen küçük şema kararları (itiraz yoksa şema v3'e böyle girer)

| Konu | Öneri |
|---|---|
| Eksik CHECK'ler | `LabTest: ref_min <= ref_max` · `DataShare.scope IN ('TUMU','MUAYENE','RECETE','TAHLIL')` · `Patient.blood_type IN ('A+','A-','B+','B-','AB+','AB-','0+','0-')` · `Appointment: (status = 'IPTAL') = (cancelled_at IS NOT NULL)` |
| `Doctor.person_id → Person` | Açıkça `ON DELETE RESTRICT`. Doktorun tıbbi kayıtları olduğu için kişi satırı silinemez. |
| `Visit.appointment_id → Appointment` | `SET NULL` artık mümkün değil (NOT NULL) → `ON DELETE RESTRICT`. Muayenesi olan randevu silinemez. |
| `Prescription.visit_id` RESTRICT, Diagnosis/LabResult CASCADE | Olduğu gibi kalsın. Reçete yasal belgedir, yanlışlıkla silinmemeli; raporda gerekçelendirilir. |

---

## 2. Klasör yapısı

```
db/
  setup.sql              -- tüm dosyaları sırayla çalıştırır: psql -d bil372 -f db/setup.sql
  00_schema.sql          -- tablolar ve kısıtlar (v3)
  01_triggers.sql        -- özelleştirme denetimi vb.
  02_indexes.sql
  03_views.sql
  04_roles.sql           -- CREATE ROLE, GRANT/REVOKE, RLS
  queries/q1..q5_*.sql   -- analitik sorgular
  perf/                  -- EXPLAIN (ANALYZE, BUFFERS) betikleri ve çıktıları
data/
  generate.py            -- python3 data/generate.py --scale small|full  (sabit seed)
  gen/                   -- modül başına üretici: core.py, appointments.py, visits.py, labs.py
  load.sql               -- COPY ile toplu yükleme
  out/                   -- üretilen CSV'ler (git'e girmez)
app/                     -- Spring Boot (Maven wrapper: ./mvnw spring-boot:run)
  src/main/java/tr/edu/etu/bil372/health/
    common/              -- JDBC bağlantısı, transaction yardımcısı, giriş, rol kontrolü
    appointment/         -- Zeynep
    visit/               -- Delfin (muayene, tanı, reçete)
    lab/  share/         -- İpek (tahlil, paylaşım)
    admin/               -- yönetici sayfaları (sayfa sahibi tabloda)
  src/main/resources/templates/{common,patient,doctor,admin}/
docs/
  report/                -- rapor bölümleri, her biri ayrı .md (sonda tek .docx'te birleşir)
  diagrams/              -- EER, ilişkisel şema v3 (.drawio)
  screenshots/
```

**Kurallar**
- Herkes yalnızca kendi modül klasöründe çalışır. Böylece çakışma olmaz.
- `00_schema.sql` dosyasını ortak şema sözleşmesi olarak kabul edin. Değişiklik gerekirse önce grupta konuşulur, sonra tek bir PR ile yapılır.
- Rapor .docx'te değil, `docs/report/*.md` dosyalarında yazılır. .docx'e en son gün birleştirilir.

---

## 3. Görev dağılımı (dikey, modül bazlı)

| | **Zeynep: Randevu** | **Delfin: Muayene · Tanı · Reçete** | **İpek: Tahlil · Paylaşım · Güvenlik** |
|---|---|---|---|
| Tablolar | Person, Patient, Doctor, Admin, Institution, Department, InstitutionDepartment, DoctorSchedule, Appointment | Visit, IcdCode, Diagnosis, Medicine, Prescription, PrescriptionItem | LabTest, LabResult, DataShare |
| Veritabanı | Özelleştirme trigger'ı, partial unique index, randevu CHECK'leri; randevu/slot indeksleri; randevu view'ları | Visit tutarlılık trigger'ı, reçete kısıtları; muayene/tanı indeksleri; geçmiş view'ları | `04_roles.sql` (GRANT/REVOKE + RLS); tahlil CHECK'leri; tahlil indeksleri; rol view'ları |
| Analitik sorgular | Q1: doktor başına aylık randevu + `RANK()` · Q2: GELMEDI oranı %20'yi geçen poliklinikler | Q3: hiç reçete yazmamış doktorlar (subquery) | Q4: referans dışı tahlil sonuçları · Q5: son 30 günde izin alan doktorlar + `RANK()` |
| Veri üretimi | `gen/core.py`, `gen/appointments.py` (poliklinik bazında değişen GELMEDI oranı) | `gen/visits.py` (TAMAMLANDI randevulardan), ilaç ve reçeteler (bazı doktorlar hiç reçete yazmaz) | `gen/labs.py` (bir kısmı referans dışı), DataShare |
| Uygulama: Hasta | Randevu Al (**TX1**), Randevularım (**TX2: iptal**) | Muayene Geçmişi, Reçetelerim | Tahlil Sonuçlarım, Paylaşım İzinleri (**TX4**) |
| Uygulama: Doktor | Günlük Randevular | Muayene Kaydı, Reçete Yaz (**TX3**) | Tahlil, Hasta Kayıtları |
| Uygulama: Yönetici | Doktor Yönetimi, Takvim Yönetimi | — | Kurum/Poliklinik Yönetimi, Raporlar (5 sorgu) |
| İndeks performansı | Kendi sorgularının indeksli/indekssiz EXPLAIN çıktısı | Kendi sorgusunun EXPLAIN çıktısı | Kendi sorgularının EXPLAIN çıktısı + **bölümü birleştirir** |
| Rapor | 1. Problem tanımı · 2. Gereksinim analizi · Transaction senaryoları · Veri yükleme | 3. EER diyagramı · 4. Mantıksal tasarım + **normalizasyon** | 5. Uyarlama: ortam/VTYS, view, roller, indeksler, sorgu maliyeti |
| Ortak | 6. Uygulama tanıtımı (herkes kendi ekranlarının görüntüsünü ekler) · 7. Sonuç · 8. Referanslar · demo hazırlığı | | |

**Bağımlılıkları kırmak için**
- Ortak iskelet (Faz 0) önce hazırlanır: şema v3, giriş ve rol yönlendirme, transaction yardımcısı, veri üretici çatısı.
- Delfin ve İpek, büyük veri beklenmeden `--scale small` küçük veri setiyle geliştirir.
- EER'i Delfin çizer; diğer ikisi kendi modüllerinin varlıklarını kontrol eder.

---

## 4. Takvim

| Gün | Hedef |
|---|---|
| **27 Kas Cum** | **Faz 0:** kararlar onaylanır; şema v3, iskelet uygulama, veri üretici çatısı, README `main`'e girer. Herkes repoyu klonlar, `db/setup.sql` ile veritabanını kurar, uygulamayı açar. |
| **28 Kas Cmt** | Modüller paralel ilerler (kendi dallarında). Akşam: herkesin en az bir sayfası küçük veriyle çalışır. |
| **29 Kas Paz** | Paralel geliştirme. `--scale full` ile ≥250k satır yüklenir. 4 transaction çalışır. |
| **30 Kas Pzt** | Birleştirme: her şey büyük veriyle çalışır. 5 sorgu + EXPLAIN çıktıları `db/perf/` altında. |
| **1 Ara Sal** | **Özellik dondurma.** Hata düzeltme, ROLLBACK ve eşzamanlı slot testi, ekran görüntüleri. Rapor bölümlerinin taslakları hazır. |
| **2 Ara Çar** | Rapor birleştirme (.docx). Şema ↔ diyagram ↔ rapor tutarlılık kontrolü. |
| **3 Ara Per** | Temiz bir makinede README adımlarını sıfırdan deneme, son okuma, **23:59'dan önce teslim**. |

## 5. Git akışı

- Faz 0 iskeleti doğrudan `main`'e girer.
- Sonrasında her iş kendi dalında yapılır: `feature/appointment-booking`, `feature/prescription`, `docs/normalization` gibi.
- Dallar kısa ömürlüdür (ideali 1 gün); PR ile `main`'e birleşir.
- Dal açmadan önce `git pull`. Uzun süren dallara ara ara `main` alınır.

## 6. Kurulum gereksinimleri (herkes)

- Git
- PostgreSQL 16 veya üstü (`psql` komutu dahil)
- JDK 17 veya üstü (Maven kurmaya gerek yok; repoda `mvnw` olacak)
- Python 3.10 veya üstü (yalnızca veri üretimi için)
