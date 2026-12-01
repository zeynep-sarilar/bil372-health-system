# 5.x Tasarımın Uyarlanması: Ortam, Tablolar, View'lar, Roller, İndeksler ve Sorgular

> Yazan: İpek Atak. Bölüm numarası rapor birleştirilirken kesinleşecek.
> Veri yükleme (Bölüm 5.x Veri Yükleme) ve transaction yönetimi (Bölüm 5.x Transaction
> Yönetimi) ayrı alt bölümlerdedir. Bu bölümdeki ölçümler tam ölçekli veriyle (`--scale full`)
> alınmıştır; çalıştırma komutları README'de ve her betiğin başındadır.

## 5.x.1 Yazılım, donanım ve VTYS

| Bileşen | Seçim | Not |
|---|---|---|
| VTYS | PostgreSQL (grup alt sınırı 16; ölçümler 19.0) | Açık kaynak, Windows / macOS / Linux'ta aynı davranır |
| Uygulama dili ve çatısı | Java 17, Spring Boot 3.5, Thymeleaf | Sunucu tarafında üretilen HTML; ayrı bir ön yüz derlemesi yok |
| Veritabanı erişimi | PostgreSQL JDBC sürücüsü, düz JDBC (`PreparedStatement`), HikariCP bağlantı havuzu (10 bağlantı) | ORM yok; SQL ve transaction sınırları kodda açıkça görünür |
| Mimari | 3 katman: tarayıcı → Spring Boot → PostgreSQL | Proje rehberindeki "iki ya da üç katmanlı, ODBC/JDBC ile erişim" şartı |
| Veri üretimi | Python 3 (yalnızca standart kütüphane) → CSV → `COPY` | Bölüm 5.x Veri Yükleme |

**Neden PostgreSQL?** Tasarımda kullanılan özelliklerin hepsi PostgreSQL'de yerleşik olarak
vardır:

- **Partial unique index** (`... WHERE status <> 'IPTAL'`): İptal edilen slotun yeniden
  alınabilmesi, iptal geçmişi silinmeden sağlanır.
- **Satır düzeyi güvenlik (RLS)** ve **`security_invoker` view'lar** (PostgreSQL 15+): "Hasta
  yalnızca kendi kaydını görür" kuralı veritabanı düzeyinde ifade edilir.
- **`COPY`**: Toplu yükleme.
- **Window function'lar** (`RANK() OVER (PARTITION BY ...)`): Analitik sorgular.
- **Transaction içinde DDL:** `BEGIN; DROP INDEX ...; EXPLAIN ...; ROLLBACK;` ile bir indeks
  yalnızca ölçüm süresince kaldırılabilir. İndeks performans karşılaştırmasının tamamı bu
  yöntemle yapılmıştır (5.x.7).

**Ölçüm ortamı.** Bu bölümdeki P3, P4, Q1, Q2, Q4 ve Q5 ölçümleri şu ortamda alınmıştır:
Intel Core i7-1060NG7 (4 çekirdek, 8 iş parçacığı, 1,2 GHz), 16 GB RAM, macOS 15.7.4,
PostgreSQL 19.0 (Postgres.app). Sunucu ayarları varsayılandır: `shared_buffers` = 128 MB,
`work_mem` = 4 MB, `max_parallel_workers_per_gather` = 2. Veritabanının toplam boyutu
(indeksler dahil) 309 MB'tır. P1, P2 (Zeynep Sarılar) ve Q3 (Delfin Kütükcü) ölçümleri grup
üyelerinin kendi bilgisayarlarında alınmıştır. Mutlak süreler makineden makineye değişir; bu
yüzden her karşılaştırma **aynı makinede alınmış indeksli/indekssiz çift** arasında yapılır.
Her ölçümden önce sorgu bir kez çalıştırılır (ısınma); veri belleğe sığdığı için okumaların
neredeyse hepsi önbellekten gelir (`Buffers: shared hit`). Bu nedenle süre farkı disk
erişiminden değil, **okunan sayfa sayısından** kaynaklanır ve buffer sayısı süreden daha
kararlı bir ölçüttür.

## 5.x.2 Tablolar ve kısıtlar

Şema 18 tablodan oluşur (Bölüm 4). Kurulum `psql -d bil372 -f db/setup.sql` ile tek komuttur
ve dosyaları şu sırayla çalıştırır: `00_schema.sql` (tablolar, kısıtlar) → `01_triggers.sql` →
`02_indexes.sql` → `03_views.sql` → `04_roles.sql`. Kısıtların hepsi `db/tests/schema_test.sql`
ile boş bir veritabanında test edilir.

| Kısıt türü | Sayı | Örnekler |
|---|---:|---|
| Birincil anahtar | 18 | Her tabloda. 12 tabloda yapay anahtar (`GENERATED ... AS IDENTITY`); `Patient`, `Doctor`, `Admin`'de `person_id` hem PK hem FK (özelleştirme); `IcdCode` doğal anahtar (ICD-10 kodu); `InstitutionDepartment` ve `PrescriptionItem` bileşik anahtar |
| Yabancı anahtar | 23 | Bileşik FK: `Doctor (institution_id, department_id) → InstitutionDepartment` (doktor yalnızca kurumunda bulunan bir poliklinikte çalışabilir) |
| UNIQUE | 7 + 1 partial | `Person.tc_no`, `Person.email`, `Doctor.diploma_no`, `DoctorSchedule (doctor_id, slot_start)`, `Visit.appointment_id`, `Diagnosis (visit_id, icd_code)`, `Prescription.prescription_no`; partial: `uq_appointment_active_slot` |
| CHECK | 9 | `Person.role`, `Patient.blood_type` ve `Appointment.status` değer listeleri; `slot_end > slot_start`; `(status = 'IPTAL') = (cancelled_at IS NOT NULL)`; `duration_days > 0`; `ref_min <= ref_max`; `DataShare.scope`; `expires_at > granted_at` |
| Trigger | 12 | Özelleştirme (`Person.role` ile alt sınıf uyumu, 7 trigger); `Visit` tutarlılığı (hasta/doktor/kurum randevuyla aynı); muayene açılınca randevu durumu; reçete tarihi; boş reçete yasağı (ertelenmiş, 2 trigger) |

**Silme kuralları.** Her yabancı anahtar için kural, ilişkinin anlamına göre seçilmiştir:

| Kural | Yabancı anahtarlar | Gerekçe |
|---|---|---|
| `CASCADE` | `Patient → Person`, `Admin → Person`, `Diagnosis → Visit`, `LabResult → Visit`, `PrescriptionItem → Prescription`, `DataShare → Patient` | Alt satır, bağlı olduğu satırın parçasıdır ve tek başına anlamı yoktur (tanı ve tahlil muayenenin, kalem reçetenin parçasıdır) |
| `RESTRICT` | `Doctor → Person`, `Appointment → DoctorSchedule`, `Visit → Appointment`, `Prescription → Visit` | Tıbbi ya da yasal kayıt silinmez: muayenesi olan randevu, randevusu olan slot, reçetesi olan muayene silinemez. Reçete yasal belge olduğu için muayene silinse bile kendiliğinden silinmemelidir |
| `SET NULL` | `Patient.family_doctor_id → Doctor` | Aile hekimi ayrılırsa hasta kaydı kalır, aile hekimi boşalır |
| `NO ACTION` (varsayılan) | Katalog ve kurum referansları: `→ Institution`, `→ Department`, `→ InstitutionDepartment`, `→ IcdCode`, `→ Medicine`, `→ LabTest`; ayrıca `Appointment → Patient`, `Visit → Patient/Doctor`, `DataShare → Doctor` | Başvurulan satır kullanılırken silinemez. `RESTRICT` ile aynı sonucu verir; fark, denetimin ifadenin sonunda yapılmasıdır |

`CASCADE` zinciri bilerek tıbbi kayıtta durur: `Patient → Person` `CASCADE` olsa da randevusu
olan bir hasta silinemez, çünkü `Appointment → Patient` silmeyi engeller. Böylece "hasta
silinince geçmişi de sessizce silinir" durumu oluşmaz. Güncelleme kurallarının hepsi
`NO ACTION`'dır: anahtarlar ya yapay anahtardır ya da sabit katalog kodudur ve güncellenmez.

## 5.x.3 View'lar

Uygulamadaki listeleme ekranları, birden fazla tabloyu birleştiren 7 view üzerinden okur
(`db/03_views.sql`). View'lar sorgu metnini tek yerde toplar: aynı JOIN'i her ekranda yeniden
yazmak yerine ekran view'ı okur ve yalnızca kendi filtresini ekler (ör. `WHERE patient_id = ?`).

| View | Modül | İçerik | Kullanan ekranlar |
|---|---|---|---|
| `v_appointment_detail` | Randevu | Randevu, hasta, doktor, poliklinik, kurum tek satırda | Randevularım, Günlük Randevular |
| `v_available_slots` | Randevu | Boş ve gelecekteki slotlar, doktor, poliklinik, kurum, il | Randevu Al |
| `v_doctor_schedule` | Randevu | Doktorun tüm slotları; doluysa aktif randevu ve hasta | Günlük Randevular, Takvim Yönetimi |
| `v_visit_history` | Muayene | Muayene, tanılar (adlarıyla), reçete sayısı | Muayene Geçmişi, Muayene Kaydı |
| `v_prescription_detail` | Reçete | Reçetedeki her ilaç bir satır: doz, sıklık, süre | Reçetelerim, muayene ayrıntısı |
| `v_lab_result_detail` | Tahlil | Tahlil adı, birim, referans aralığı, **durum** (`DUSUK` / `YUKSEK` / `NORMAL`), muayene, doktor, kurum | Tahlil Sonuçlarım, Tahlil (doktor), Hasta Kayıtları |
| `v_data_share_detail` | Paylaşım | İzin, doktor, poliklinik, kurum, **şu an geçerli mi** (`is_active`) | Paylaşım İzinleri, Hasta Kayıtları |

İki view hesaplanmış sütun içerir. `v_lab_result_detail.result_flag`, sonucun referans aralığına
göre durumunu sorgu anında hesaplar; bu bilgi tabloda saklanmadığı için tahlilin referans
aralığı değişirse eski sonuçların durumu da kendiliğinden güncellenir. `v_data_share_detail.is_active`
ise `granted_at <= LOCALTIMESTAMP < expires_at` koşulunu her okumada değerlendirir; süresi dolan
izin için ayrı bir güncelleme işi gerekmez.

**`security_invoker`.** View'ların hepsi `WITH (security_invoker = true)` ile tanımlıdır.
PostgreSQL'de varsayılan olarak bir view, **sahibinin** (kurulumu yapan superuser) yetkileriyle
çalışır ve alttaki tabloların RLS politikalarını atlar. Bu durumda `patient_role` ile bağlanan
bir hasta, view üzerinden herkesin kayıtlarını görebilirdi. `security_invoker` ile view,
**sorguyu yapan rolün** yetkileriyle çalışır ve RLS view üzerinden okurken de uygulanır. Bu
fark `db/tests/roles_test.sql` içinde test edilmiştir: aynı view `security_invoker` olmadan
tanımlandığında RLS'nin atlandığı, ayar açıkken uygulandığı gösterilir.

View'lar bilerek satır filtresi içermez. "Hangi satırları görebilir?" sorusunun cevabı tek yerde
durur: veritabanı rolleriyle bağlanıldığında RLS politikaları (5.x.4), uygulamada ise sayfa
sorgusundaki parametreli `WHERE` koşulu.

## 5.x.4 Rol tabanlı erişim: GRANT/REVOKE ve RLS

Rol modeli `db/04_roles.sql` dosyasındadır ve ara rapordaki rol planını iki katmanda uygular:

1. **GRANT/REVOKE (tablo ve sütun düzeyi):** Bir rol hangi tabloda hangi işlemi yapabilir?
2. **RLS (satır düzeyi):** O tablonun hangi satırlarını görebilir ya da değiştirebilir?

**Roller.** `admin_role`, `doctor_role` ve `patient_role` kişi değil, rol gruplarıdır
(`NOLOGIN`). Sorguyu yapan kişinin kimliği oturum ayarıyla verilir:
`SET ROLE patient_role; SELECT set_config('app.person_id', '43', false);`. Politikalar bu değeri
`app_person_id()` fonksiyonuyla okur. Ayar yoksa fonksiyon `NULL` döner ve hiçbir satır
eşleşmez; yani kimliği ayarlanmamış bir oturum hiçbir şey göremez (güvenli varsayılan).

**Yetki matrisi.** Önce `REVOKE ALL ... FROM PUBLIC` ile her şey kapatılır, sonra her role
yalnızca gereken yetki verilir:

| Tablo | `admin_role` | `doctor_role` | `patient_role` |
|---|---|---|---|
| Kurum, poliklinik, doktor, takvim, katalog (`LabTest`, `Medicine`, `IcdCode`) | Tümü | SELECT | SELECT |
| `Person` | Tümü | SELECT yalnızca `person_id, first_name, last_name, gender, role` | Aynı |
| `Appointment` | Tümü | SELECT, UPDATE yalnızca `status` | SELECT, INSERT, UPDATE yalnızca `status, cancelled_at` |
| `DoctorSchedule` | Tümü | SELECT | SELECT, UPDATE yalnızca `is_available` |
| `Visit`, `Diagnosis`, `Prescription`, `PrescriptionItem`, `LabResult` | Tümü | SELECT, INSERT | SELECT |
| `DataShare` | Tümü | SELECT | SELECT, INSERT, UPDATE yalnızca `expires_at` |

İki tasarım kararı öne çıkar:

- **Sütun düzeyi yetki:** Doktor ve hasta rolleri `Person` tablosunda TC kimlik no, telefon,
  e-posta ve şifre özetini okuyamaz. Yalnızca ad, cinsiyet ve rol görünür.
- **DELETE yetkisi yok:** Hasta izni silemez, yalnızca `expires_at` sütununu güncelleyebilir.
  Böylece izin geri alma satırı silmek yerine sona erdirir ve izin geçmişi korunur (TX4).
  Doktor da tıbbi kayıt silemez, yalnızca ekleyebilir.

**RLS politikaları.** 7 tabloda RLS açıktır (`Appointment`, `Visit`, `Diagnosis`,
`Prescription`, `PrescriptionItem`, `LabResult`, `DataShare`):

| Rol | Görebildiği satırlar | Ekleyebildiği satırlar |
|---|---|---|
| `patient_role` | Yalnızca kendi randevuları, muayeneleri, tanıları, reçeteleri, tahlilleri ve izinleri | Yalnızca kendi adına randevu ve izin (`WITH CHECK (patient_id = app_person_id())`) |
| `doctor_role` | Kendi slotlarındaki randevular; kendi muayeneleri **ve** kendisine kapsamı içeren geçerli izin vermiş hastaların kayıtları (MUAYENE → `Visit`, `Diagnosis`; RECETE → `Prescription`, `PrescriptionItem`; TAHLIL → `LabResult`; TUMU hepsini açar) | Yalnızca kendi muayenesine tanı, reçete, tahlil sonucu |
| `admin_role` | Tümü | Tümü |

İzin kapsamı politikalara `doctor_visible_visits('<kapsam>')` fonksiyonuyla bağlanır. Fonksiyon,
oturumdaki doktorun görebileceği muayenelerin kimliklerini **bir küme olarak** döndürür:
kendi muayeneleri artı kapsamı içeren geçerli izin vermiş hastaların muayeneleri. Politika
`visit_id IN (SELECT doctor_visible_visits('TAHLIL'))` biçimindedir.

*Performans düzeltmesi.* İlk sürümde politika her satır için "bu doktor bu muayeneyi görebilir
mi?" diye bir fonksiyon çağırıyordu. Tam ölçekte (262.824 muayene) bu, satır başına bir
`DataShare` araması demekti ve doktor rolüyle tek bir `COUNT(*)` dakikalarca sürdü. Küme
döndüren sürüm soruyu sorgu başına bir kez cevaplar; planlayıcı sonucu `idx_visit_doctor_date`,
`idx_visit_patient_date` ve `visit_id` indeksleriyle birleştirir ve sorgu milisaniyeler içinde
biter. Fonksiyon `SECURITY DEFINER`'dır: `Visit`'i RLS'ye takılmadan okur. Okumasaydı,
yalnızca TAHLIL izni olan bir doktor `Visit` satırını göremeyeceği için tahlili de göremezdi;
ayrıca politikaların birbirini çağırması sonsuz döngü riski taşırdı.

**Test.** `db/tests/roles_test.sql` örnek iki doktor, iki hasta ve bir yönetici ekler, her rol için izin
verilen ve verilmeyen işlemleri dener ve sonunda `ROLLBACK` ile her şeyi geri alır. Test 30
kontrolden oluşur ve 30'u da geçmektedir (tam ölçekli veritabanının bir kopyasında yeniden
çalıştırıldı). Kontrollerden bazıları: hasta başkasının randevusunu göremez ve başkası adına
izin veremez; doktor izin almadığı hastanın muayenesini göremez; kimliği ayarlanmamış oturum
hiçbir satır görmez; `security_invoker` kapalı bir view RLS'yi atlar.

**Uygulama ile ilişkisi ve bilinen sınırlar.**

- Uygulama veritabanına tek bir kullanıcıyla (`postgres`) bağlanır; superuser RLS'den
  etkilenmez. Uygulamada "kendi kaydı" kısıtı her sayfa sorgusunda `PreparedStatement`
  parametresiyle konur (`WHERE patient_id = ?`, değer oturumdan alınır). Rol modeli
  veritabanı katmanında **ikinci bir güvence** olarak tasarlanmış ve psql'de `SET ROLE` ile
  gösterilmektedir. Gerçek bir dağıtımda uygulama, her istekte
  `SET LOCAL ROLE ...` ve `set_config('app.person_id', ..., true)` çalıştırarak bu modeli
  doğrudan kullanabilir.
- `app.person_id` ayarını oturumu açan herkes değiştirebilir. Model, kimliği güvenilir bir
  uygulamanın ayarladığı varsayımına dayanır. Kişilere veritabanına doğrudan giriş verilecek
  olsaydı her kişi için `LOGIN` rolü ve `current_user` eşlemesi gerekirdi.
- RLS modeli ile uygulama arasında bir fark vardır: Yalnızca TAHLIL izni olan doktor,
  `doctor_role` ile `LabResult` satırlarını görür ama `v_lab_result_detail` view'ında göremez,
  çünkü view sonucu muayene bilgileriyle (tarih, kurum) birleştirir ve muayene satırı MUAYENE
  kapsamındadır. Uygulama ise superuser ile bağlandığı için aynı doktora tahlilleri kurum
  bilgisiyle birlikte gösterir (Bölüm 6.x, `ipek-08b`). Rol modeli bu durumda daha kısıtlayıcıdır:
  TAHLIL izni sonuç değerlerini açar, muayene kaydını (şikâyet, not) açmaz.

## 5.x.5 Veri yükleme

Bölüm 5.x Veri Yükleme'de anlatılmıştır: sabit seed'li Python üreticileri, `COPY` ile tek
transaction'da toplu yükleme, büyük tablolarda 250.000 satırın üstü (Appointment 360.447,
Diagnosis 354.946, LabResult 314.879, Visit 262.824) ve `COPY` / satır satır `INSERT`
karşılaştırması.

## 5.x.6 İndeksler

**Performans indeksleri** (`db/02_indexes.sql`, 7 adet). Her indeks belirli bir ekranın ya da
sorgunun erişim yoluna göre seçilmiştir. Hepsi PostgreSQL'in varsayılan B-tree indeksidir.

| İndeks | Kullanan | Ölçüm |
|---|---|---|
| `idx_appointment_patient_status` `Appointment (patient_id, status)` | Randevularım, TX2 (iptal) | P1 |
| `idx_visit_patient_date` `Visit (patient_id, visit_date)` | Muayene Geçmişi, Tahlil Sonuçlarım, Hasta Kayıtları, Q4 (LATERAL adımı), RLS | Ayrı ölçülmedi; P3 ve Q4 planlarında kullanılıyor |
| `idx_visit_doctor_date` `Visit (doctor_id, visit_date)` | Muayene Kaydı, Tahlil (doktor), Q3, RLS | Q3 |
| `idx_diagnosis_visit` `Diagnosis (visit_id)` | Muayenenin tanıları (`v_visit_history`) | Ayrı ölçülmedi; aşağıdaki nota bakınız |
| `idx_prescription_visit` `Prescription (visit_id)` | Reçetelerim, Q3, `Visit` silinirken `RESTRICT` denetimi | Q3 |
| `idx_labresult_visit` `LabResult (visit_id)` | Tahlil Sonuçlarım, muayenenin tahlilleri, `Visit` silinirken `CASCADE` | P3 |
| `idx_labresult_test_date` `LabResult (test_id, result_date)` | Belirli bir tahlilin bir tarih aralığındaki sonuçları | P4 |

**Kısıtların oluşturduğu indeksler.** Her birincil anahtar ve UNIQUE kısıtı kendiliğinden bir
indeks oluşturur; bunlar da erişim yolu olarak kullanılır:

- `UNIQUE (doctor_id, slot_start)`: Doktorun bir günlük takvimi (Günlük Randevular, Takvim
  Yönetimi, RLS'de doktorun slotları). P2 bu indeksi ölçer.
- `uq_appointment_active_slot` (partial, `WHERE status <> 'IPTAL'`): Asıl amacı bütünlüktür
  (bir slotta en fazla bir aktif randevu). Ayrıca Günlük Randevular'da slottaki aktif randevuyu
  bulmak için de kullanılır (P2 planı).

**Bilinçli olarak eklenmeyen ya da kaldırılan indeksler.**

- **Yabancı anahtarlara otomatik indeks yok:** PostgreSQL FK sütununa kendiliğinden indeks
  açmaz. İndeks yalnızca bir ekranın ya da silme denetiminin kullandığı FK'lere eklendi (ör.
  `Prescription.visit_id`, `LabResult.visit_id`). Her FK'ye indeks eklemek, büyük tablolarda her
  `INSERT`'i ve toplu yüklemeyi yavaşlatırdı (Bölüm 5.x Veri Yükleme'de indekslerin yükleme
  süresine etkisi ölçülmüştür).
- **`idx_schedule_doctor_start` kaldırıldı:** Ara raporda planlanan bu indeks,
  `UNIQUE (doctor_id, slot_start)` kısıtının oluşturduğu indeksle aynı sütunlardaydı. Aynı işi
  gören ikinci bir indeks yalnızca yer kaplar ve her `INSERT`'i yavaşlatırdı.
- **Q1 ve Q2 için indeks yok:** Bu sorgular randevuların %92'sini ve %86'sını okur. Bu seçicilikte
  indeks yardımcı olmaz (5.x.7).

**Tespit: `idx_diagnosis_visit` gereksiz.** Bölüm hazırlanırken aynı durumun `Diagnosis`'te de
olduğu görüldü. `UNIQUE (visit_id, icd_code)` kısıtının indeksi (`uq_diagnosis_visit_code`)
`visit_id` ile başladığı için `WHERE visit_id = ?` aramalarında da kullanılabilir. Ölçüm:
`idx_diagnosis_visit` kaldırıldığında planlayıcı aynı sorgu için `uq_diagnosis_visit_code`
üzerinde Index Scan seçer ve okunan sayfa sayısı değişmez (4 buffer). Veritabanı istatistiklerinde
de bu indeks hiç kullanılmamıştır (`pg_stat_user_indexes.idx_scan = 0`) ve 7,3 MB yer kaplar.
İndeks şemada şimdilik korunmaktadır.

## 5.x.7 Sorgu tasarımları ve maliyet analizi

Beş analitik sorgu `db/queries/` altındadır. Yönetici Raporlar ekranı da bu dosyaları olduğu
gibi çalıştırır (Bölüm 6.x). Her sorgunun başında tasarım kararları ve non-trivial öğeleri
yorum olarak yazılıdır.

| Sorgu | Soru | Non-trivial öğeler | Satır | Süre | Baskın plan düğümleri |
|---|---|---|---:|---:|---|
| Q1 | Her ay, her poliklinikte en çok randevusu olan ilk 3 doktor | 5 tablo JOIN, GROUP BY, `RANK() OVER (PARTITION BY ay, poliklinik)`, CTE | 551 | 729 ms | Seq Scan (Appointment, DoctorSchedule), Hash Join, HashAggregate, WindowAgg |
| Q2 | Gelmeme oranı %20'yi geçen poliklinikler | 4 tablo JOIN, GROUP BY + HAVING, `COUNT(*) FILTER` | 4 | 177 ms | Parallel Seq Scan, Parallel Hash Join, Partial HashAggregate |
| Q3 | Muayene yaptığı hâlde hiç reçete yazmamış doktorlar | 4 tablo JOIN, `NOT EXISTS` ile bağlı alt sorgu (anti join), `SELECT` içinde bağlı alt sorgu, `MATERIALIZED` CTE + GROUP BY | 20 | 147 ms | Nested Loop Anti Join, Index Scan (`idx_visit_doctor_date`), Index Only Scan (`idx_prescription_visit`) |
| Q4 | Referans dışı tahlil sonucu tekrar tekrar çıkan hastalar | 3 tablo JOIN, GROUP BY + HAVING, `COUNT(*) FILTER`, iki CTE, `LATERAL` alt sorgu | 100 | 639 ms | Parallel Seq Scan (LabResult, Visit), Hash Join, HashAggregate; LATERAL'de Index Scan |
| Q5 | Son 30 günde en çok izin alan doktorlar, genel ve poliklinik içi sıra | 5 tablo JOIN, GROUP BY, iki `RANK()` (biri `PARTITION BY`), CTE | ~360 | 14 ms | Seq Scan (DataShare), WindowAgg, Sort |

Q5'in satır sayısı, "son 30 gün" penceresi `LOCALTIMESTAMP`'e bağlı olduğu için sorgunun
çalıştırıldığı güne göre değişir.

**Seçicilik ve indeks kullanımı.** Q1, Q2 ve Q4'ün ilk adımı büyük bir tablonun neredeyse
tamamını okur. `db/perf/q1_q2_cost.sql` ile ölçüldüğünde Q1 randevuların %92,2'sini
(`status <> 'IPTAL'`), Q2 %85,7'sini (`status IN ('GELMEDI','TAMAMLANDI')`) okur. Bu
seçicilikte indeks üzerinden tek tek satıra gitmek, tabloyu sırayla okumaktan pahalıdır
(rastgele sayfa erişimi). Planlayıcı bu yüzden indeksi **bilerek kullanmaz** ve Seq Scan seçer.
Bu sorgular için indeksli/indekssiz karşılaştırma bu nedenle yapılmamıştır; süreler aynıdır.
İndeksin etkisi, büyük tablodan az satır seçen sorgularda görülür (5.x.8).

**Q1: bellek yetersizliği ve `work_mem`.** Q1'in planında `Appointment ⋈ DoctorSchedule`
hash join'i varsayılan `work_mem` (4 MB) değerine sığmaz: hash tablosu 4 parçaya bölünür
(`Batches: 4`) ve geçici dosyaya yazılır (`temp written=2295`, yaklaşık 18 MB). Aynı sorgu
yalnızca o oturum için `SET work_mem = '32MB'` ile çalıştırıldığında hash tablosu belleğe sığar
(`Batches: 1`, 25 MB), geçici dosya kullanılmaz ve süre 729 ms'den 561 ms'ye iner. Sunucu
ayarı değiştirilmemiştir: `work_mem` her sıralama ve hash işlemi için ayrı ayrı ayrılır, bu
yüzden genel değeri büyütmek eşzamanlı çok sorgu altında bellek tüketimini katlar. Ağır bir
rapor sorgusu için oturum düzeyinde artırmak daha güvenli bir yoldur.

**Q3: sorgu yazımıyla optimizasyon** (Delfin Kütükcü'nün notlarından). Poliklinik reçete oranı
önce `SELECT` içinde bağlı alt sorgu olarak yazılmıştı ve her doktor satırı için iki büyük
tabloyu yeniden taradı (~1,4 sn). Hesap CTE'ye alınıp `MATERIALIZED` ile bir kez yapılınca süre
~150 ms'ye indi. `NOT EXISTS` alt sorgusu anti join olarak çalışır: çoğu doktor için ilk
birkaç muayenede bir reçete bulunduğu anda o doktorun araması durur.

**Q4: üç adımlı tasarım.** Q4 315.000 tahlil sonucunu hasta başına sayar. Ad ve kan grubu bu
adımda eklenmez: 315.000 satır yerine eşiği (en az 3 aralık dışı sonuç) geçen 2.101 hasta için
`Person`/`Patient`'a gidilir. Sonra en çok aralık dışı sonucu olan 100 hasta seçilir ve "en sık
aralık dışı tahlil" yalnızca bu 100 hasta için `LATERAL` alt sorguyla bulunur. Bu son adım
`idx_visit_patient_date` ve `idx_labresult_visit` indekslerini kullanır. Planda ilk adım
(tam tarama, Hash Join ve hasta başına sayım) ~567 ms'de biter; 100 hasta için LATERAL adımı
yalnızca ~64 ms ekler. Yani süreyi neredeyse tamamen tüm sonuçların bir kez okunması belirler.

## 5.x.8 İndeks performans karşılaştırması

**Yöntem.** Her ölçümde sorgu önce indeks varken, sonra indeks kaldırılmışken
`EXPLAIN (ANALYZE, BUFFERS)` ile çalıştırılır. İndeks transaction içinde kaldırılır:

```sql
BEGIN;
DROP INDEX idx_labresult_visit;
EXPLAIN (ANALYZE, BUFFERS) SELECT ...;
ROLLBACK;     -- indeks geri gelir, yeniden oluşturmak gerekmez
```

PostgreSQL'de DDL transaction'a dahil olduğu için `ROLLBACK` indeksi geri getirir; ölçüm
veritabanını değiştirmez. (Bir kısıtın indeksi `ALTER TABLE ... DROP CONSTRAINT` ile aynı
şekilde kaldırılır.) Örnek kişiler veri üreticinin demo hesaplarıdır ve sabit seed sayesinde her
kurulumda aynıdır.

| Ölçüm | Sorgu | İndeks | Plan: indeksli → indekssiz | Süre (indeksli → indekssiz) | Okunan sayfa (buffer) |
|---|---|---|---|---:|---:|
| P1 | Randevularım (demo hastası, 36 randevu) | `idx_appointment_patient_status` | Bitmap Index Scan → Parallel Seq Scan (Appointment) | 0,40 → 11,2 ms (**28×**) | 435 → 3.095 |
| P2 | Günlük Randevular (demo doktoru, bir gün, 8 slot) | `UNIQUE (doctor_id, slot_start)` | Index Scan → Parallel Seq Scan (DoctorSchedule) | 0,08 → 12,4 ms (**150×**) | 56 → 3.188 |
| P3 | Tahlil Sonuçlarım (demo hastası) | `idx_labresult_visit` | Index Scan → Parallel Seq Scan (LabResult) + Hash Join | 0,26 → 60,4 ms (**234×**) | 116 → 2.437 |
| P4 | Hemoglobini son 30 günde referans dışı çıkanlar | `idx_labresult_test_date` | Bitmap Index Scan → Parallel Seq Scan (LabResult) | 14,6 → 30,2 ms (**2,1×**) | 1.413 → 3.543 |
| Q3 | Hiç reçete yazmamış doktorlar | `idx_visit_doctor_date`, `idx_prescription_visit` | Nested Loop Anti Join + Index Scan → Parallel Hash Right Anti Join + Seq Scan | 147 → 575 ms (**3,9×**) | 48.602 → 65.571 |

Kaynak dosyalar: `db/perf/appointment_index_perf.out.txt` (P1, P2; Zeynep Sarılar),
`db/perf/lab_index_perf.out.txt` (P3, P4, Q4, Q5), `db/perf/q3_explain.txt` (Q3; Delfin
Kütükcü), `db/perf/q1_q2_cost.out.txt` (Q1, Q2).

**Yorum.**

- **En büyük kazanç, büyük tablodan çok az satır seçen sorgulardadır (P1–P3).** P3'te demo
  hastasının birkaç düzine sonucu için indeksle yalnızca 116 sayfa okunur; indeks yokken
  314.879 satırlık `LabResult` tablosunun tamamı taranır (2.437 sayfa) ve süre 234 kat artar. Bu
  sorgular uygulamanın en sık açılan sayfalarıdır; her sayfa açılışında tam tablo taraması
  yapılsaydı eşzamanlı kullanıcı sayısı arttıkça sunucu hızla tıkanırdı.
- **P4'te kazanç daha küçüktür (2,1×).** İndeks okunan sayfa sayısını 3.543'ten 1.413'e indirir.
  Ancak kalan maliyetin çoğu indeksle ilgili değildir: bulunan 318 sonucun her biri için
  `Visit`'e birincil anahtarla gidilir (1.147 sayfa) ve planlayıcının seçtiği paralel plan
  çalışanların başlatılması nedeniyle ilk satırı 11 ms'de üretir. Tarama ve birleştirme işinin
  kendisi yaklaşık 3 ms sürer. Yani bileşik indeks tahlil ve tarih aralığını doğru daraltır,
  ama bu sorguda toplam süreyi indeks dışındaki adımlar belirler.
- **Q3'te kazanç anti join'in erken durmasından gelir.** İndeksle her doktorun muayeneleri
  doğrudan bulunur ve ilk reçete görüldüğü anda o doktorun araması biter. İndeks olmadan bunu
  öğrenmek için iki büyük tablo baştan sona okunur ve hash tablosu kurulur.
- **Düşük seçicilikli sorgularda indeks kullanılmaz** (Q1, Q2 ve Q4'ün ilk adımı). Bu bir eksiklik
  değil, planlayıcının doğru kararıdır.
- **Kapsam:** 7 performans indeksinden 5'i (ve bir UNIQUE kısıtının indeksi) ayrı ayrı
  ölçülmüştür. `idx_visit_patient_date` P3 ve Q4 planlarında kullanılır ama tek başına
  kaldırılarak ölçülmemiştir; `idx_diagnosis_visit` için 5.x.6'daki tespite bakınız.

**Demoda gösterim.** Ölçüm betikleri doğrudan çalıştırılabilir:

```bash
psql -U postgres -d bil372 -f db/perf/lab_index_perf.sql          # P3, P4, Q4, Q5
psql -U postgres -d bil372 -f db/perf/appointment_index_perf.sql  # P1, P2
psql -U postgres -d bil372 -f db/perf/q3_explain.sql              # Q3
psql -U postgres -d bil372 -f db/perf/q1_q2_cost.sql              # Q1, Q2, work_mem
```

Canlı gösterim için en açık örnek P3'tür: `EXPLAIN (ANALYZE, BUFFERS)` çıktısında indeksliyken
`Index Scan using idx_labresult_visit` ve ~0,3 ms, `DROP INDEX` sonrasında
`Parallel Seq Scan on labresult` ve ~60 ms görülür; `ROLLBACK` ile indeks geri gelir.
