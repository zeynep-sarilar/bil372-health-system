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
| `docs/BIL372_Ara_Rapor1.docx` | Ara rapor: domain, şema, silme kuralları, transaction senaryoları, indeksler, roller, menüler, analitik sorgular |
| `docs/Proje_Tanimi.pdf` | Ders proje rehberi — **şartların asıl kaynağı** |
| `db/schema.sql` | PostgreSQL şeması v2: 17 tablo + 6 indeks |
| `docs/relational_schema_v2.drawio` | İlişkisel şema diyagramı (draw.io) |

Şema, rapor ve diyagram **birbiriyle tutarlı kalmalı.** Birinde değişiklik yapılırsa diğer ikisi de
güncellenir (ya da güncellenmesi gerektiği açıkça not edilir).

## 4. Son rapor şartları (Proje_Tanımı'ndan) — kontrol listesi

Son rapor bölümleri:

1. Gerçek dünya probleminin tanımı — *ara rapordan genişletilecek*
2. Gereksinim analizi (mevcut sistemler, ihtiyaç) — *eksik*
3. Kavramsal tasarım: **EER diyagramı** (varlıklar, öznitelikler, ilişkiler, yapısal kısıtlar, özelleştirme) — *eksik*
4. Mantıksal tasarım ve şema diyagramları + **normalizasyon (1NF, 2NF, 3NF, BCNF)** — *şema var, normalizasyon eksik*
5. Tasarımın uyarlanması:
   - Yazılım/donanım ortamı ve seçilen VTYS bilgisi
   - Tablolar, kısıtlar, silme/güncelleme kuralları — *var*
   - **View'lar** — *eksik*
   - **Rol tabanlı erişim (GRANT/REVOKE)** — *raporda planlandı, SQL yok*
   - **Veri yükleme:** ana tablolarda ≥250.000 satır, bulk/batch insert — *eksik*
   - **İndeksler** — *var (6 adet)*
   - **Sorgu tasarımları:** sorgu maliyeti analizi + indeksli/indekssiz performans karşılaştırması (EXPLAIN ANALYZE) — *eksik*
6. Uygulama programı tanıtımı ve örnek kullanım (ekran görüntüleri) — *eksik*
7. Sonuç
8. Referanslar

Ek zorunluluklar:

- **≥5 non-trivial analitik sorgu:** ≥3 tablo JOIN, subquery, GROUP BY/HAVING veya window function
  içermeli. Raporda 5 sorgu planlandı (Bölüm 9) — SQL'leri yazılacak.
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
- **Muayene/reçete:** `Visit` (`appointment_id` NULL olabilir → randevusuz/acil), `Diagnosis`,
  `Prescription`, `PrescriptionItem` (PK: prescription_id + medicine_id), `Medicine`
- **Tahlil:** `LabTest` (referans aralığı), `LabResult`
- **Paylaşım:** `DataShare` (`expires_at > granted_at`)
- **Büyük tablolar (≥250k):** `Appointment`, `Visit`, `Diagnosis`, `LabResult`

## 6. Bilinen tasarım sorunları ve açık noktalar

Bunlar ara rapor şemasında fark edilen noktalar. Düzeltmeden önce kullanıcıyla konuş; her kararın
gerekçesi son rapora yazılabilecek şekilde not edilmeli.

1. **İptal edilen slot yeniden alınamıyor (hata).** `Appointment.slot_id UNIQUE` olduğu için iptal
   edilmiş randevu satırı slotu kilitli tutar; "slot tekrar açılır" senaryosu yeni bir randevu
   eklenince UNIQUE ihlali verir. Olası çözüm: sütun UNIQUE'i kaldırılıp
   `CREATE UNIQUE INDEX ... ON Appointment(slot_id) WHERE status <> 'IPTAL'` (partial unique index).
2. **Özelleştirme denetlenmiyor.** `Person.role` ile alt tablo (Patient/Doctor/Admin) uyumu
   veritabanında zorlanmıyor; role='HASTA' olan kişiye Doctor satırı eklenebilir. Trigger ile
   denetlenebilir ya da raporda uygulama katmanında denetlendiği belirtilir.
3. **Visit'te türetilebilir veri.** `Visit.institution_id` doktorun kurumundan, `patient_id`/`doctor_id`
   ise randevudan türetilebilir → normalizasyon bölümünde tartışılmalı (3NF/BCNF). Gerekçe:
   doktorun kurum değiştirmesi ve randevusuz ziyaretler için tarihsel kayıt. Randevulu ziyarette
   tutarlılık trigger veya uygulama ile sağlanmalı.
4. **`DoctorSchedule.is_available` ile aktif randevu çift bilgi.** Transaction içinde birlikte
   güncellenmeli; raporda bilinçli denormalizasyon olarak açıklanabilir.
5. **Eksik CHECK'ler:** `LabTest.ref_min <= ref_max`, `DataShare.scope` için izinli değer listesi,
   `Patient.blood_type` değer listesi, `Appointment.cancelled_at` yalnızca status='IPTAL' iken dolu.
6. **Tutarsız silme kuralları:** `Doctor.person_id → Person` için kural yok (Patient/Admin CASCADE);
   `Prescription.visit_id` RESTRICT iken Diagnosis/LabResult CASCADE. Bilinçli ise raporda gerekçelendir.
7. **Rol yetkileri satır düzeyinde.** "Doktor yalnızca kendi hastaları", "hasta yalnızca kendi kaydı"
   GRANT ile tek başına sağlanamaz → view'lar ve/veya Row-Level Security (RLS) gerekir.
8. **ODBC/JDBC şartı.** Teknoloji seçimi bu şartla uyumlu olmalı (ör. Java + JDBC, ya da Python +
   psycopg/pyodbc — psycopg kullanılırsa raporda sürücü katmanı olarak açıklanmalı). Seçim henüz yapılmadı.

## 7. Hedef repo yapısı (öneri)

```
db/
  schema.sql          -- tablolar, kısıtlar
  constraints.sql     -- trigger'lar, ek kısıtlar (varsa)
  indexes.sql
  views.sql
  roles.sql           -- CREATE ROLE, GRANT/REVOKE, RLS
  queries/            -- 5 analitik sorgu, her biri ayrı dosya
  perf/               -- EXPLAIN ANALYZE çıktıları (indeksli / indekssiz)
data/
  generate.py         -- sentetik veri üretimi
  load.sql / load.sh  -- COPY ile toplu yükleme
app/                  -- web uygulaması
docs/                 -- raporlar, diyagramlar, ekran görüntüleri
README.md             -- kurulum ve çalıştırma adımları
```

## 8. Teknik kurallar

- PostgreSQL'e özgü özellikler serbest (partial index, RLS, `COPY`), ama raporda açıklanmalı.
- **Toplu yükleme:** satır satır INSERT yok. `COPY ... FROM` (CSV) veya `execute_values`/batch insert.
  Yükleme sırasında indeksleri sonradan oluşturmak hızlandırır; bu da raporda not edilebilir.
- Sentetik veri gerçekçi dağılımlı olmalı (ör. GELMEDI oranı poliklinikten polikliniğe değişsin ki
  "%20'yi geçen poliklinikler" sorgusu anlamlı sonuç versin; bazı tahlil sonuçları referans dışında olsun;
  bazı doktorlar hiç reçete yazmamış olsun). Rastgelelik için sabit seed kullan.
- Gerçek kişisel veri yok. TC no, telefon, e-posta tamamen sahte; şifreler hash'li.
- Uygulamada SQL injection'a karşı **her zaman parametreli sorgu.**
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
  onay al, sonra `schema.sql` + diyagram + rapor notu birlikte güncellensin.
- Küçük, test edilebilir adımlarla ilerle; her SQL dosyası boş bir veritabanında baştan sona
  hatasız çalışmalı.
- Çalıştırılabilir her şey için README'ye komut ekle (kurulum, veri yükleme, uygulamayı başlatma).
- **Git işlemleri onaylı.** Commit mesajı, PR başlığı ve PR açıklaması önerilebilir; ancak commit,
  push, branch açma, PR açma/düzenleme kullanıcıya metin gösterilip açık onay alınmadan yapılmaz.
  Her işlem için ayrı onay gerekir.
- **CLAUDE.md ve CLAUDE.local.md'yi sormadan değiştirme.** Değişiklik gerekiyorsa önce öner, onay al.
- Bir görev bitince bu dosyadaki "Durum" bölümünü güncelle.

## 10. Durum

- [x] Ara rapor teslim edildi
- [x] İlişkisel şema (SQL + draw.io) v2
- [x] GitHub reposu oluşturuldu
- [ ] İlk commit (dokümanlar + şema + CLAUDE.md) atıldı
- [ ] `.gitignore`, `.gitattributes`, `.env.example`, `README.md` eklendi
- [ ] `schema.sql` boş bir PostgreSQL veritabanında hatasız çalıştı
- [ ] Bölüm 6'daki şema sorunlarına karar verildi ve şema v3'e geçildi
- [ ] Teknoloji yığını seçildi (backend, sürücü, frontend)
- [ ] EER diyagramı
- [ ] Normalizasyon analizi
- [ ] View'lar
- [ ] Roller (GRANT/REVOKE, RLS)
- [ ] Sentetik veri üretimi + bulk load (≥250k satır)
- [ ] 5 analitik sorgu
- [ ] İndeks performans karşılaştırması (EXPLAIN ANALYZE)
- [ ] Web uygulaması (3 rol, menüler, 4 transaction senaryosu)
- [ ] Son rapor
- [ ] Demo hazırlığı