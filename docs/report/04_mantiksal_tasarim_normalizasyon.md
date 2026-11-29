# 4. Mantıksal Tasarım ve Normalizasyon

> Sorumlu: Delfin Kütükcü · Şema: `db/00_schema.sql` (v3) · Diyagram: `docs/diagrams/relational_schema_v3.png`
> (veritabanı kataloğundan üretilir: `docs/diagrams/relational_build.py`; draw.io sürümü
> `docs/diagrams/relational_schema_v3.drawio`)

## 4.1 EER'den ilişkisel şemaya dönüşüm

Elmasri & Navathe'nin 7 adımlı ER→ilişkisel eşleme algoritması ve özelleştirme için 8. adım uygulandı:

| Adım | EER yapısı | Sonuç |
|---|---|---|
| 1. Güçlü varlıklar | PERSON, INSTITUTION, DEPARTMENT, APPOINTMENT, VISIT, PRESCRIPTION, MEDICINE, ICD_CODE → `IcdCode`, LAB_TEST, LAB_RESULT, DATA_SHARE | Her biri bir tablo. Bileşik öznitelikler (`name`, `address`, `ref_range`) bileşenlerine açıldı; türetilmiş `age` saklanmadı |
| 2. Zayıf varlıklar | SLOT → `DoctorSchedule` | Sahibin anahtarı yabancı anahtar olarak eklendi (`doctor_id`). Kısa ve kararlı bir satır kimliği için yapay anahtar `slot_id` verildi; doğal anahtar `UNIQUE (doctor_id, slot_start)` olarak korundu |
| 3. 1:1 ilişkiler | RESULTS_IN | Tam katılan taraf VISIT'e `appointment_id` yabancı anahtarı + UNIQUE + NOT NULL |
| 4. 1:N ilişkiler | FAMILY_DOCTOR, BOOKS, FOR_SLOT, HELD_AT, WRITTEN_IN, ORDERED_IN, OF_TEST, GRANTS, GRANTED_TO | N tarafına yabancı anahtar. Tam katılım → NOT NULL |
| 5. M:N ilişkiler | OFFERS → `InstitutionDepartment`, CONTAINS → `PrescriptionItem`, DIAGNOSIS → `Diagnosis` | İki tarafın anahtarlarıyla ayrı tablo; ilişkinin öznitelikleri (`dose`, `frequency`, `duration_days`; `note`) bu tabloya. `Diagnosis`'e ayrıca yapay anahtar `diagnosis_id` verildi (tahlil ve RLS politikaları satıra tek sayıyla başvurur); iki tarafın anahtarı `UNIQUE (visit_id, icd_code)` olarak korunur |
| — Birleştirme | WORKS_IN → OFFERS | `Doctor(institution_id, department_id)` → `InstitutionDepartment` **bileşik** yabancı anahtar. Böylece bir doktor yalnızca kurumunda gerçekten bulunan bir polikliniğe atanabilir |
| 8. Özelleştirme | PERSON → PATIENT / DOCTOR / ADMIN | **8A seçeneği:** üst sınıf için bir tablo, her alt sınıf için ayrı tablo; alt sınıfın birincil anahtarı aynı zamanda `Person`'a yabancı anahtar. 8C (tek tablo + boş sütunlar) seçilmedi çünkü hastaların `diploma_no`, doktorların `blood_type` sütunu hep NULL kalırdı; alt sınıflara özgü ilişkiler (ör. `Appointment.patient_id → Patient`) de doğrudan doğru alt sınıfı gösteremezdi |

Sonuç: 18 tablo. Silme kuralları ve kısıtlar Bölüm 5'te.

## 4.2 Fonksiyonel bağımlılıklar

Aşağıda her tablonun aday anahtarları ve anahtar dışındaki anlamlı fonksiyonel bağımlılıkları (FD) var.
Bir tablo BCNF'dedir ancak ve ancak her önemsiz olmayan FD'nin sol tarafı bir süper anahtar ise.

| Tablo | Aday anahtarlar | Diğer FD'ler | En yüksek normal form |
|---|---|---|---|
| Person | `person_id`, `tc_no`, `email` | Yok (tüm öznitelikler anahtarlara bağlı) | BCNF |
| Patient | `person_id` | Yok | BCNF |
| Doctor | `person_id`, `diploma_no` | Yok | BCNF |
| Admin | `person_id` | Yok | BCNF |
| Institution | `institution_id` | `district → city`? **Hayır:** aynı ilçe adı farklı illerde olabilir (ör. "Merkez"), bu yüzden FD yok | BCNF |
| Department | `department_id` | Yok | BCNF |
| InstitutionDepartment | `(institution_id, department_id)` | Yok (anahtar dışı öznitelik yok) | BCNF |
| DoctorSchedule | `slot_id`, `(doctor_id, slot_start)` | Yok | BCNF |
| Appointment | `appointment_id` | Yok (bkz. 4.4: aktif slot kuralı FD değil) | BCNF |
| Visit | `visit_id`, `appointment_id` | `appointment_id → patient_id, doctor_id, institution_id` (sol taraf aday anahtar) | BCNF (bkz. 4.5) |
| IcdCode | `icd_code` | Yok | BCNF |
| Diagnosis | `diagnosis_id`, `(visit_id, icd_code)` | Yok (tanının adı IcdCode'da; bkz. 4.6) | BCNF |
| Medicine | `medicine_id` | Yok | BCNF |
| Prescription | `prescription_id`, `prescription_no` | Yok | BCNF |
| PrescriptionItem | `(prescription_id, medicine_id)` | Yok | BCNF |
| LabTest | `test_id` | Yok | BCNF |
| LabResult | `result_id` | Yok | BCNF |
| DataShare | `share_id` | Yok | BCNF |

## 4.3 Normal formlar adım adım

**1NF (atomik değerler, tekrarlayan grup yok).** Tüm sütunlar atomik. Bileşik öznitelikler (`name`, `address`,
`ref_range`) ayrı sütunlara bölündü. Çok değerli olabilecek bilgiler ayrı tablolara alındı: bir muayenenin
birden çok tanısı `Diagnosis`, bir reçetenin birden çok ilacı `PrescriptionItem`, bir kurumun birden çok
polikliniği `InstitutionDepartment` tablosunda. Örneğin `Visit` tablosunda "tanılar" diye virgülle ayrılmış bir
sütun yoktur. Muayene Geçmişi ekranındaki "J06.9; J02.9" gösterimi saklanmaz, `v_visit_history` view'ında
`string_agg` ile sorgu anında üretilir.

**2NF (anahtar dışı öznitelik, anahtarın bir parçasına bağlı değil).** Kısmi bağımlılık ancak bileşik anahtarlı
tablolarda olabilir. Bunlar iki tane:
- `InstitutionDepartment(institution_id, department_id)`: anahtar dışı sütunu yok, 2NF kendiliğinden sağlanır.
- `PrescriptionItem(prescription_id, medicine_id, dose, frequency, duration_days)`: doz, sıklık ve süre
  *o reçetedeki o ilaca* aittir. Aynı ilaç başka reçetede başka dozda yazılabilir, aynı reçetedeki başka ilaç başka
  dozdadır. Yani bu öznitelikler anahtarın tamamına bağlıdır. İlacın kendi bilgileri (`name`, `active_ingredient`,
  `form`) yalnızca `medicine_id`'ye bağlı olacağı için `PrescriptionItem`'a değil `Medicine` tablosuna konuldu;
  aksi hâlde `medicine_id → name` kısmi bağımlılığı 2NF'yi bozardı.

**3NF (geçişli bağımlılık yok).** Anahtar olmayan bir öznitelik başka bir anahtar olmayan özniteliği
belirlemiyor. Tasarımda bilinçli olarak kaçınılan örnekler:
- Doktorun kurum ve poliklinik *adı* `Doctor`'da tutulmaz (`department_id → name` geçişli bağımlılık olurdu);
  yalnızca kimlikler tutulur.
- Hastanın yaşı saklanmaz (`birth_date → age` türetilmiş ve zamanla değişen bir değer).
- Randevunun doktoru `Appointment`'ta tutulmaz; `slot_id → doctor_id` zaten `DoctorSchedule`'da.

**BCNF (her determinant bir süper anahtar).** 4.2'deki tabloda görüldüğü gibi, birden fazla aday anahtarı olan
tablolarda (Person, Doctor, DoctorSchedule, Visit, Prescription, Diagnosis) bile tüm FD'lerin sol tarafı bir
aday anahtardır. Bu yüzden tüm tablolar BCNF'dedir. 3NF olup BCNF olmayan klasik durum
(anahtarın bir parçasını anahtar olmayan bir özniteliğin belirlemesi) hiçbir tabloda yok.

## 4.4 FD olmayan ama dikkat edilen kurallar

- **Aktif slot kuralı:** "Bir slotta en fazla bir aktif randevu" bir FD değildir; çünkü iptal edilmiş randevular da
  aynı `slot_id` ile tabloda kalır (`slot_id → appointment_id` geçerli değil). Bu kural *koşullu tekillik*tir ve
  `CREATE UNIQUE INDEX uq_appointment_active_slot ON Appointment(slot_id) WHERE status <> 'IPTAL'` ile uygulanır.
- **İptal tutarlılığı:** `cancelled_at` doluysa durum IPTAL'dir. Bu tek yönlü bir FD gibi görünse de
  `cancelled_at` boşken durum dört değerden biri olabildiği için tam bir FD değildir; satır içi bir CHECK
  kısıtıdır: `(status = 'IPTAL') = (cancelled_at IS NOT NULL)`.

## 4.5 Bilinçli denormalizasyon

Normalizasyon tek bir tablonun içindeki fazlalığı inceler. Bizim şemada iki yerde **tablolar arası** fazlalık
bilerek bırakıldı:

**1. `Visit.patient_id`, `Visit.doctor_id`, `Visit.institution_id`**

`Visit` tablosu kendi içinde BCNF'dedir: `appointment_id` bir aday anahtar (UNIQUE NOT NULL) olduğu için
`appointment_id → patient_id` FD'si BCNF'yi bozmaz. Ancak `patient_id` ve `doctor_id`, Appointment → DoctorSchedule
zinciri üzerinden zaten bulunabilir; yani aynı bilgi iki yerde tutulur. Neden kaldı:

- **Tarihsel doğruluk (`institution_id`):** Bu sütun aslında türetilebilir değildir. Doktorun *şu anki* kurumu
  `Doctor` tablosundadır; doktor tayin olursa eski muayenelerin kurumu değişmemelidir. `Visit.institution_id`
  muayenenin yapıldığı anı kaydeder; EER'deki HELD_AT ilişkisinin karşılığıdır.
- **Sorgu performansı:** En sık çalışan sorgular "hastanın muayeneleri" ve "doktorun muayeneleri"dir. Bu alanlar
  Visit'te olunca 263.000 satırlık Visit tablosunda `idx_visit_patient_date (patient_id, visit_date)` ve
  `idx_visit_doctor_date (doctor_id, visit_date)` indeksleri doğrudan kullanılır; 360.000 satırlık Appointment ve
  426.000 satırlık DoctorSchedule ile JOIN gerekmez. Örneğin Q3'te doktor başına muayene sayısı yalnızca indeks
  taramasıyla (`idx_visit_doctor_date`) bulunur.
- **Tutarlılığın güvencesi:** Fazlalığın riski güncelleme anomalisidir (Visit'teki hasta randevudakinden farklı
  olabilir). Bunu `trg_visit_consistency` trigger'ı önler: Visit eklenirken ya da bu sütunlar güncellenirken
  değerlerin randevudaki hasta, slotun doktoru ve doktorun o anki kurumu ile aynı olduğu denetlenir.

**2. `DoctorSchedule.is_available`**

Slotun boş olup olmadığı, o slotta aktif randevu olup olmamasından türetilebilir. Randevu arama ekranında
binlerce slot için her seferinde Appointment'a bakmamak için saklanır. Randevu alma ve iptal transaction'ları
(TX1, TX2) Appointment ile birlikte bu sütunu da aynı transaction içinde günceller.

## 4.6 Normalizasyonla yapılan düzeltme: `Diagnosis` → `IcdCode` + `Diagnosis`

Ara rapordaki tasarımda tanı tablosu `Diagnosis(diagnosis_id, visit_id, icd_code, description)` idi ve
`description` ICD-10'un standart tanı adını tutuyordu (ör. J06.9 → "Akut üst solunum yolu enfeksiyonu").

**Sorun.** Bu durumda `icd_code → description` bir fonksiyonel bağımlılıktır. Sol taraf (`icd_code`) bu
tabloda anahtar olmadığı için `diagnosis_id → icd_code → description` **geçişli bağımlılığı** oluşur; tablo
2NF'dedir ama **3NF'de (dolayısıyla BCNF'de) değildir**. Sonuçları klasik anomalilerdir:
- *Fazlalık:* aynı tanı adı tam ölçekte ~355.000 tanı satırında tekrar tekrar saklanır.
- *Güncelleme anomalisi:* bir tanı adını düzeltmek binlerce satırı güncellemeyi gerektirir; biri unutulursa
  aynı kodun iki farklı adı olur.
- *Ekleme anomalisi:* henüz hiçbir muayenede konmamış bir tanı kodu sisteme eklenemez.

**Ayrıştırma.** Tablo, bağımlılığın sol tarafı üzerinden ikiye bölündü:

```
IcdCode   (icd_code PK, name)
Diagnosis (diagnosis_id PK, visit_id FK -> Visit, icd_code FK -> IcdCode, note,
           UNIQUE (visit_id, icd_code))
```

- **Kayıpsız birleştirme (lossless join):** iki tablonun ortak sütunu `icd_code`, `IcdCode`'un anahtarıdır;
  bu yüzden `Diagnosis ⨝ IcdCode` eski tabloyu birebir geri verir, sahte satır oluşmaz.
- **Bağımlılık koruma:** `icd_code → name` artık tamamen `IcdCode` içinde, diğer bağımlılıklar `Diagnosis`
  içinde kalır; hiçbir FD'yi denetlemek için JOIN gerekmez.
- `note` sütunu doktorun o tanıya özel serbest notudur (ör. "sağ taraf"); aynı kod farklı muayenelerde farklı
  notlar alabildiği için `icd_code → note` FD'si yoktur.
- `UNIQUE (visit_id, icd_code)`: bir muayenede aynı tanı iki kez konamaz (EER'deki M:N ilişkinin anahtarı).
- Yabancı anahtar sayesinde doktor katalogda olmayan bir kod giremez; uygulamadaki tanı formu kodları bu
  katalogdan önerir.

Bu yapı, ilaçlar için baştan kullanılan `Medicine` (katalog) + `PrescriptionItem` (ilişki) yapısının aynısıdır.
