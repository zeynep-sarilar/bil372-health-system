# CLAUDE.md — BIL372 MHRS + e-Nabız Veritabanı Projesi

Bu dosya, bu repoda çalışan Claude için proje bağlamını ve çalışma kurallarını tanımlar.
Her oturumun başında okunmalı; proje ilerledikçe "Durum" bölümü güncellenmelidir.

---

## 1. Proje özeti

- **Ders:** BIL372 Veritabanı Sistemleri — TOBB ETÜ Bilgisayar Mühendisliği
- **Konu:** MHRS (randevu) ve e-Nabız (sağlık kaydı) esinli, kişisel sağlık ve randevu sistemi.
  Gerçek sistemlerin kopyası değil; sentetik veriyle çalışan bir eğitim projesi.
- **Ana akış:** Randevu → Muayene (Visit) → Tanı / Reçete / Tahlil. Hasta, verisini bir doktorla
  süreli olarak paylaşabilir (DataShare).
- **Modüller (5):** Randevu · Muayene ve tanı · Reçete ve ilaç · Tahlil · Veri paylaşım izni
- **Roller:** Hasta (HASTA), Doktor (DOKTOR), Yönetici (ADMIN)
- **VTYS:** PostgreSQL
- **Uygulama:** Web uygulaması, 2 ya da 3 katmanlı, veritabanına sürücü (ODBC/JDBC) üzerinden erişim
- **Grup:** Delfin Kütükcü (231101016), Zeynep Sarılar (231101006), İpek Atak (241101060)
- **Repo:** https://github.com/zeynep-sarilar/bil372-health-system

## 1a. Geliştirme ortamı

- **Kişisel ortam:** Grup üyeleri farklı ortamlar kullanıyor (Windows/WSL, macOS...). Kişiye özgü
  bilgiler (işletim sistemi, repo yolu, editör, PostgreSQL'in nasıl başlatıldığı) her üyenin kendi
  `CLAUDE.local.md` dosyasında tutulur; bu dosya git'e eklenmez. Claude, komut önerirken önce o dosyaya bakar.
- **Ortak:** VTYS PostgreSQL, veritabanı adı `bil372` (`psql -U postgres -d bil372`).
- README'deki kurulum adımları platformdan bağımsız yazılmalı; bir platforma özgü komut varsa
  diğer platformlar için alternatifi verilmeli.
- Satır sonları: repoda `.gitattributes` ile `* text=auto eol=lf` kullanılmalı.
- Gizli bilgiler (DB şifresi vb.) `.env` dosyasında tutulur, `.env` git'e eklenmez; `.env.example` eklenir.
- Kişisel dosyalar (`CLAUDE.local.md`, `.claude/settings.local.json`, `.env`) `.gitignore`'da olmalı.

## 2. Tarihler

| Aşama | Tarih | Durum |
|---|---|---|
| Ara rapor | 20 Ekim 2026, 23:59 | Teslim edildi |
| **Son rapor + tüm kod/tasarım dosyaları** | **3 Aralık 2026, 23:59** | Devam ediyor |
| Demo sunumu | Dönem sonu | — |

Süre kısa: öncelik her zaman **teslim şartlarını eksiksiz karşılamak**, sonra cilalamak.

## 3. Kaynak dosyalar

| Dosya | İçerik |
|---|---|
| `docs/BIL372_Ara_Rapor1.pdf` | Ara rapor: domain, şema, silme kuralları, transaction senaryoları, indeksler, roller, menüler, analitik sorgular |
| `docs/Proje_Tanimi.pdf` | Ders proje rehberi — **şartların asıl kaynağı** |
| `docs/ROADMAP.md` | **Yol haritası:** alınan kararlar, klasör yapısı, görev dağılımı, takvim |
| `db/00_schema.sql` | PostgreSQL şeması v3: 18 tablo (IcdCode dahil) + kısıtlar. Trigger'lar `db/01_triggers.sql`, 7 performans indeksi `db/02_indexes.sql`; hepsi `db/setup.sql` ile kurulur, `db/tests/schema_test.sql` ile test edilir |
| `docs/diagrams/relational_schema_v3.*` | İlişkisel şema diyagramı v3 (`.png/.svg/.drawio`); `relational_build.py` ile veritabanı kataloğundan üretilir. Eski v2: `docs/relational_schema_v2.drawio` |
| `docs/diagrams/eer.*` | EER diyagramı (`eer_build.py` ile üretilir) |

Şema, rapor ve diyagram **birbiriyle tutarlı kalmalı.** Birinde değişiklik yapılırsa diğer ikisi de
güncellenir (ya da güncellenmesi gerektiği açıkça not edilir).

## 4. Son rapor şartları (Proje_Tanımı'ndan) — kontrol listesi

Son rapor bölümleri:

1. Gerçek dünya probleminin tanımı — *var* (`docs/report/01_...`)
2. Gereksinim analizi (mevcut sistemler, ihtiyaç) — *var* (`02_...`)
3. Kavramsal tasarım: **EER diyagramı** (varlıklar, öznitelikler, ilişkiler, yapısal kısıtlar, özelleştirme) — *var* (`03_...`)
4. Mantıksal tasarım ve şema diyagramları + **normalizasyon (1NF, 2NF, 3NF, BCNF)** — *var* (`04_...`)
5. Tasarımın uyarlanması:
   - Yazılım/donanım ortamı ve seçilen VTYS bilgisi — *var* (`05_uyarlama.md`)
   - Tablolar, kısıtlar, silme/güncelleme kuralları — *var* (`05_uyarlama.md`)
   - **View'lar** — *var (7)* (`db/03_views.sql`, `05_uyarlama.md`)
   - **Rol tabanlı erişim (GRANT/REVOKE)** — *var* (`db/04_roles.sql` + RLS, `05_uyarlama.md`)
   - **Veri yükleme:** ana tablolarda ≥250.000 satır, bulk/batch insert — *var* (`05_veri_yukleme.md`)
   - **İndeksler** — *var (7 performans indeksi)* (`05_uyarlama.md`)
   - **Sorgu tasarımları:** sorgu maliyeti analizi + indeksli/indekssiz performans karşılaştırması (EXPLAIN ANALYZE) — *var* (`db/perf/`, `05_uyarlama.md`)
   - Transaction senaryoları — *var* (`05_transaction_senaryolari.md`)
6. Uygulama programı tanıtımı ve örnek kullanım (ekran görüntüleri) — *var* (`06_...`, 3 dosya)
7. Sonuç — *var* (`07_sonuc.md`)
8. Referanslar — *var* (`08_referanslar.md`)

Ek zorunluluklar:

- **≥5 non-trivial analitik sorgu:** ≥3 tablo JOIN, subquery, GROUP BY/HAVING veya window function
  içermeli. 5 sorgu `db/queries/q1..q5` altında; yönetici Raporlar ekranı da bunları çalıştırır.
- **Transaction yönetimi** (BEGIN/COMMIT/ROLLBACK) uygulama içinde, çok tablolu işlemlerde.
  Raporda 4 senaryo var: randevu alma (`SELECT ... FOR UPDATE`), randevu iptali, reçete yazma, izin verme.
- **Demo:** indekslerin etkisi execution plan üzerinden gösterilecek.
- Teslim: son rapor + tüm tasarım/uyarlama/kod dosyalarının elektronik kopyası.

## 5. Şema özeti

Tablo adları İngilizce PascalCase, sütunlar snake_case. Durum/rol değerleri Türkçe BÜYÜK harf.

- **Kimlik/kurum:** `Person` (süper sınıf, `role IN ('HASTA','DOKTOR','ADMIN')`) → `Patient`, `Doctor`, `Admin`
  (disjoint + total özelleştirme). `Institution`, `Department`, `InstitutionDepartment` (M:N).
  `Doctor (institution_id, department_id)` → `InstitutionDepartment` bileşik FK.
- **Randevu:** `DoctorSchedule` (slot), `Appointment` (`status IN ('ALINDI','IPTAL','GELMEDI','TAMAMLANDI')`)
- **Muayene/reçete:** `Visit` (`appointment_id` NOT NULL, randevusuz ziyaret yok), `Diagnosis`
  (`icd_code` → `IcdCode` katalog tablosu, UNIQUE (visit_id, icd_code)),
  `Prescription`, `PrescriptionItem` (PK: prescription_id + medicine_id), `Medicine`
- **Tahlil:** `LabTest` (referans aralığı), `LabResult`
- **Paylaşım:** `DataShare` (`expires_at > granted_at`)
- **Büyük tablolar (≥250k):** `Appointment`, `Visit`, `Diagnosis`, `LabResult`

## 6. Tasarım kararları ve açık noktalar

Kararların gerekçeleri `docs/ROADMAP.md` Bölüm 1'de; son rapora oradan aktarılır.
Yeni bir şema değişikliği önce önerilir ve onay alınır (Bölüm 9).

**Karara bağlananlar (şema v3):**
1. İptal edilen slot: `Appointment.slot_id` UNIQUE kaldırılır, yerine
   `UNIQUE INDEX ... WHERE status <> 'IPTAL'` (partial unique index).
2. Özelleştirme: `Person.role` ile Patient/Doctor/Admin uyumu trigger ile denetlenir.
3. Visit: randevusuz ziyaret yok → `appointment_id` NOT NULL. `patient_id`, `doctor_id`,
   `institution_id` bilinçli denormalizasyon olarak kalır (tarihsel kurum bilgisi + sorgu performansı);
   randevu/slot/doktor ile tutarlılığı trigger denetler.
4. Eksik CHECK'ler eklenir: `ref_min <= ref_max`, `DataShare.scope` ve `blood_type` değer listeleri,
   `(status = 'IPTAL') = (cancelled_at IS NOT NULL)`.
5. Silme kuralları: `Doctor.person_id` ve `Visit.appointment_id` → RESTRICT; `Prescription.visit_id`
   RESTRICT kalır (reçete yasal belge), Diagnosis/LabResult CASCADE kalır.
6. Uygulama: Java 17+ / Spring Boot 3 / düz JDBC / Thymeleaf (PDF'teki ODBC/JDBC şartı).
7. Tanı adları `IcdCode (icd_code PK, name)` tablosuna taşındı: `Diagnosis.icd_description`
   `icd_code`'a bağlıydı (geçişli bağımlılık, 3NF ihlali). Diagnosis artık kod + serbest `note` tutar (PR #11).

**Açık kalanlar:**
- `DoctorSchedule.is_available` ile aktif randevu çift bilgi: transaction içinde birlikte güncellenir;
  raporda bilinçli denormalizasyon olarak açıklanacak.
- ~~Rol yetkileri satır düzeyinde ("doktor yalnızca kendi hastaları") → view'lar + RLS ile çözülecek.~~
  Çözüldü: `db/04_roles.sql` (GRANT/REVOKE + RLS), test `db/tests/roles_test.sql`.
- Ara rapordaki "randevusuz (acil) ziyaret" ifadesi son raporda düzeltilecek.
- `idx_diagnosis_visit`, `UNIQUE (visit_id, icd_code)` kısıtının indeksiyle örtüşüyor (hiç kullanılmamış);
  kaldırılması Delfin'e soruldu. `07_sonuc.md:47`'deki "yedi performans indeksi" ifadesi düzeltilecek (ölçülen 5).

## 7. Repo yapısı ve görev dağılımı

Klasör yapısı, modül sahipliği (Zeynep: Randevu · Delfin: Muayene/Reçete · İpek: Tahlil/Paylaşım)
ve takvim `docs/ROADMAP.md`'de. Herkes kendi modül klasöründe çalışır; `db/00_schema.sql` ortak
sözleşmedir, değişikliği grupça konuşulur.

## 8. Teknik kurallar

- PostgreSQL'e özgü özellikler serbest (partial index, RLS, `COPY`), ama raporda açıklanmalı.
- **Toplu yükleme:** satır satır INSERT yok. `COPY ... FROM` (CSV) veya `execute_values`/batch insert.
  Yükleme sırasında indeksleri sonradan oluşturmak hızlandırır; bu da raporda not edilebilir.
- Sentetik veri gerçekçi dağılımlı olmalı (ör. GELMEDI oranı poliklinikten polikliniğe değişsin ki
  "%20'yi geçen poliklinikler" sorgusu anlamlı sonuç versin; bazı tahlil sonuçları referans dışında olsun;
  bazı doktorlar hiç reçete yazmamış olsun). Rastgelelik için sabit seed kullan.
- Gerçek kişisel veri yok. TC no, telefon, e-posta tamamen sahte; şifreler hash'li.
- Uygulamada SQL injection'a karşı **her zaman `PreparedStatement`** (parametreli sorgu).
- Transaction'lar JDBC ile açıkça yönetilir: `setAutoCommit(false)` → `commit()`, hata durumunda
  `rollback()`. Spring'in `@Transactional`'ı kullanılmaz; böylece BEGIN/COMMIT/ROLLBACK kodda görünür.
- Transaction senaryolarında hata durumunda ROLLBACK'in gerçekten çalıştığı test edilip demoda
  gösterilebilir olmalı (ör. eşzamanlı aynı slota randevu denemesi).
- Performans karşılaştırması: aynı sorgu için indeks varken ve `DROP INDEX` / `SET enable_indexscan=off`
  ile yokken `EXPLAIN (ANALYZE, BUFFERS)` çıktısı alınıp `db/perf/` altına kaydedilir.

## 9. Çalışma kuralları (Claude için)

- **Dil:** Kullanıcıyla Türkçe konuş. Kod, tablo/sütun adları ve commit mesajları İngilizce kalabilir;
  rapor metinleri Türkçe.
- **Anlaşılır ilerle.** Grup bu projeyi demoda sözlü olarak savunacak. Her önemli değişiklikte
  *ne yaptığını ve neden* kısaca açıkla; tasarım kararlarında alternatifleri ve seçilen yolun gerekçesini
  belirt. Kullanıcı bir şeyi "kendim yapmak istiyorum" derse çözümü yazma, yol göster.
- **Şemayı sessizce değiştirme.** Bölüm 6'daki sorunlar dahil, şema değişikliklerini önce öner,
  onay al, sonra `db/00_schema.sql` (gerekirse trigger/indeks dosyaları) + diyagram + rapor notu birlikte güncellensin.
- Küçük, test edilebilir adımlarla ilerle; her SQL dosyası boş bir veritabanında baştan sona
  hatasız çalışmalı.
- Çalıştırılabilir her şey için README'ye komut ekle (kurulum, veri yükleme, uygulamayı başlatma).
- **Git işlemleri onaylı.** Commit mesajı, PR başlığı ve PR açıklaması önerilebilir; ancak commit,
  push, branch açma, PR açma/düzenleme kullanıcıya metin gösterilip açık onay alınmadan yapılmaz.
  Her işlem için ayrı onay gerekir.
- **Commit yazarı ve imza:** Commit'ler kullanıcının kendi git kimliğiyle atılır; `git config` ile
  kimlik değiştirilmez. Commit mesajına, PR açıklamasına ya da herhangi bir dosyaya
  `Co-Authored-By: Claude`, `Claude-Session:`, "Generated with Claude Code" gibi satırlar
  **eklenmez**. Git kimliği kullanıcınınki değilse (ör. claude.ai/code bulut oturumu) commit
  atılmaz; değişiklik kullanıcıya bırakılır.
- **Geçmişi değiştiren işlem yok:** Paylaşılan dallarda `push --force`, `rebase`, `reset --hard`,
  `filter-branch` vb. grup kararı olmadan yapılmaz.
- **29.11.2026'da `main`'in geçmişi yeniden yazıldı** (Claude yazarlı 3 commit düzeltildi).
  O tarihten önce açılmış yerel dallar ve eski `main` (`7a2d78e`) kullanılmaz. Yerel `main`
  eskiyse düz `git pull` yerine `git fetch origin` + `git reset --hard origin/main`.
  Yeni iş her zaman güncel `main`'den açılır.
- **CLAUDE.md ve CLAUDE.local.md'yi sormadan değiştirme.** Değişiklik gerekiyorsa önce öner, onay al.
- **Git akışı:** iskelet `main`'e; sonrasında her iş kendi dalında (`feature/...`, `docs/...`), kısa ömürlü,
  PR ile `main`'e birleşir.
- Bir görev bitince bu dosyadaki "Durum" bölümünü güncelle.

## 10. Durum

- [x] Ara rapor teslim edildi
- [x] İlişkisel şema (SQL + draw.io) v2
- [x] GitHub reposu oluşturuldu
- [x] CLAUDE.md + .gitignore commit edildi
- [x] Dokümanlar + şema + ROADMAP repoya eklendi
- [x] `.gitignore`, `.gitattributes`, `.env.example`, `README.md` eklendi
- [x] Bölüm 6'daki şema sorunlarına karar verildi
- [x] Şema v3 yazıldı ve boş veritabanında test edildi (`db/setup.sql` + `db/tests/schema_test.sql`, PostgreSQL 19)
- [x] İlişkisel şema diyagramı v3'e güncellendi (`docs/diagrams/`, IcdCode dahil)
- [x] Faz 0: iskelet uygulama + `common/` (PR 2), veri üretici çatısı (PR 3)
- [x] Teknoloji yığını seçildi (Java + Spring Boot + JDBC + Thymeleaf)
- [x] Yol haritası ve görev dağılımı (`docs/ROADMAP.md`)
- [x] EER diyagramı (`docs/diagrams/eer.*`, rapor `docs/report/03_...`)
- [x] Normalizasyon analizi (`docs/report/04_...`, IcdCode ayrıştırması)
- [x] View'lar (Randevu 3, Muayene 2, Tahlil/Paylaşım 2; hepsi security_invoker)
- [x] Roller (GRANT/REVOKE, RLS): `db/04_roles.sql`, test `db/tests/roles_test.sql`
- [x] Sentetik veri üretimi + bulk load (tam ölçek: Appointment 360k, Visit 263k, Diagnosis 355k, LabResult 315k)
- [x] 5 analitik sorgu (`db/queries/q1..q5`)
- [x] İndeks performans çıktıları (`db/perf/`: randevu, Q3, tahlil, Q1/Q2 maliyeti)
- [x] İndeks performans bölümünün rapora birleştirilmesi (İpek, `docs/report/05_uyarlama.md`)
- [x] Web uygulaması: Randevu (TX1, TX2, Günlük Randevular, Takvim Yönetimi), Muayene/Reçete (TX3), Tahlil/Paylaşım (TX4), Doktor Yönetimi
- [x] Rapor bölüm taslakları (1–8) `docs/report/` altında
- [ ] Son rapor: .docx birleştirme, "5.x / 6.x" numaralandırma, şema ↔ diyagram ↔ rapor tutarlılık kontrolü
- [ ] Demo hazırlığı