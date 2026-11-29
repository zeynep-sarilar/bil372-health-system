# 5.x Veri Yükleme

> Yazan: Zeynep Sarılar. Bölüm numarası rapor birleştirilirken kesinleşecek.
> **[Delfin]** ve **[İpek]** ile işaretli yerler, Visit/Diagnosis/Prescription ve
> LabResult/DataShare üreticileri tamamlanınca doldurulacak.

## 5.x.1 Gereksinim

Proje tanımı, ana tablolarda en az **250.000 satır** bulunmasını ve verinin satır satır
`INSERT` yerine **toplu (bulk/batch)** yöntemle yüklenmesini istemektedir. Gerçek sağlık
verisi kullanılamayacağı için tüm veri **sentetik** olarak üretilmiştir. TC kimlik numarası,
telefon ve e-posta adresleri tamamen sahtedir, şifreler hash'lenmiş olarak saklanır.

Bu şartın uygulandığı büyük tablolar: `Appointment`, `Visit`, `Diagnosis`, `LabResult`.

İşlem iki adımdan oluşur:

```
1. Üretim                              2. Yükleme
python3 data/generate.py --scale full  psql -d bil372 -f data/load.sql
        │                                      │
        ▼                                      ▼
data/out/<tablo>.csv (17 dosya)  ──►  PostgreSQL tabloları (\copy)
```

## 5.x.2 Yöntem seçimi

| Yöntem | Değerlendirme |
|---|---|
| Satır satır `INSERT` (her satır ayrı transaction) | En yavaş yöntem: her satır için ayrı ayrıştırma, ayrı COMMIT ve diske yazma (fsync). Şartın dışında. |
| Satır satır `INSERT`, tek transaction | COMMIT maliyeti bir kez ödenir ama her satır yine ayrı ayrıştırılıp planlanır. |
| Çok satırlı `INSERT ... VALUES (...), (...)` (batch) | Hızlıdır; uygulama koduyla toplu ekleme için uygundur (Python'da `execute_values`). |
| Sunucu tarafı `COPY ... FROM 'dosya'` | En hızlı yöntemlerden biridir, ama dosyanın **sunucunun** diskinde olmasını ve süper kullanıcı yetkisini gerektirir. |
| SQL içinde `generate_series` ile üretim | Ek araç gerektirmez, ancak gerçekçi dağılımları (poliklinik bazında değişen oranlar, tatiller, aile hekimi–hasta ilişkisi) SQL'de ifade etmek zordur. |
| **Python → CSV → psql `\copy` (seçilen)** | `COPY` ile aynı toplu akışı kullanır, ama dosyayı **istemci** (psql) gönderir: süper kullanıcı ya da sunucu diskine erişim gerekmez, Windows/macOS/Linux'ta aynı şekilde çalışır. Kurallar Python'da okunaklı yazılır. |

Python tarafında yalnızca **standart kütüphane** kullanılmıştır (`csv`, `random`, `hashlib`);
grup üyelerinin ek paket kurması gerekmez.

## 5.x.3 Üretici mimarisi

Üretici `data/generate.py` ve modül başına birer dosyadan oluşur (`data/gen/`):

| Modül | Tablolar | Sahibi |
|---|---|---|
| `core.py` | Person, Patient, Doctor, Admin, Institution, Department, InstitutionDepartment | Zeynep |
| `appointments.py` | DoctorSchedule, Appointment | Zeynep |
| `visits.py` | Visit, Diagnosis, Medicine, Prescription, PrescriptionItem | Delfin |
| `labs.py` | LabTest, LabResult, DataShare | İpek |

Modüller bu sırayla çalışır; her modül, öncekilerin ürettiği bilgileri (ör. doktor listesi,
tamamlanan randevular) ortak bir bağlam nesnesinden (`ctx.shared`) okur. Ortak kurallar
`data/gen/common.py` dosyasındadır:

- **Sabit seed (372):** Aynı komut her çalıştırıldığında bayt bayt aynı CSV dosyalarını üretir
  (17 dosyanın tamamı karşılaştırılarak doğrulandı). Her modülün kendi rastgele sayı üreteci
  vardır (`ctx.rng_for("appointments")`); böylece bir modülde yapılan değişiklik diğer modüllerin
  verisini değiştirmez. Raporda ve demoda gösterilen sonuçlar herkesin bilgisayarında aynıdır.
- **ID'leri üretici verir:** Satırlar veritabanına girmeden önce birbirine yabancı anahtarla
  bağlanabilsin diye ID'ler `SERIAL` sayaçlarına bırakılmaz. Yüklemeden sonra `setval` ile
  sayaçlar en büyük ID'nin ötesine alınır; uygulamanın ekleyeceği yeni satırlar çakışmaz.
- **Satırlar belleğe toplanmaz:** Her satır üretildiği anda dosyaya yazılır. Tam ölçekte
  üretim yaklaşık 74 MB bellekle tamamlanır.
- **Şifre hash havuzu:** Tüm sentetik kullanıcıların şifresi aynıdır (demo için). Şifreler
  PBKDF2-SHA256 (120.000 iterasyon) ile, uygulamadaki doğrulamayla aynı biçimde hash'lenir.
  60.000 kişi için ayrı ayrı hesaplamak dakikalar süreceğinden farklı salt'larla 64 hash'lik
  bir havuz hazırlanıp kişilere dağıtılır.
- **Ölçek seçeneği:** `--scale small` (geliştirme, birkaç saniye) ve `--scale full` (teslim).

## 5.x.4 Gerçekçi dağılım

Analitik sorguların anlamlı sonuç vermesi için veri düzgün (uniform) rastgele değil, gerçek
bir randevu sistemini taklit eden kurallarla üretilmiştir.

### Kişiler ve kurumlar (`core.py`)

- 25 kurum; yaklaşık 1/5'i Aile Sağlığı Merkezi (yalnızca Aile Hekimliği), diğerleri
  hastane (Dahiliye her hastanede var, ayrıca 8–14 uzmanlık polikliniği).
- 15 poliklinik, 400 doktor, 60.000 hasta, 5 yönetici. Doktorlar kurumların polikliniklerine
  ağırlıklı dağıtılır; en kalabalık poliklinik Dahiliye'dir (49 doktor). Aile hekimleri
  yalnızca ASM'lerde çalışır (15 doktor).
- Hastaların %70'inin kayıtlı bir aile hekimi vardır (hekim başına ortalama ~2.800 kayıtlı
  hasta); kan grubu dağılımı Türkiye'deki yaklaşık oranlara göredir.
- TC kimlik numaraları `99` ile başlar ve bilerek geçersiz kontrol haneleriyle üretilir;
  e-postalar `@ornek.test`, telefonlar `0555` ile başlar. Gerçek bir kişiyle çakışma olmaz.
- Demo hesapları: `hasta@demo.test`, `doktor@demo.test`, `admin@demo.test`.

### Randevular (`appointments.py`)

- **Takvim:** 2026 yılı. 2026-11-28 "bugün" kabul edilir; öncesi geçmiş, sonrası gelecek
  randevulardır. Hafta sonları ve resmî tatillerde slot açılmaz.
- **Slotlar:** 15 dakikalık; sabah (09:00) ya da öğleden sonra (13:30) başlayan 8–16 slotluk
  oturumlar. Aile hekimleri her iş günü, uzman doktorlar haftada 1–3 gün poliklinik yapar.
- **Doktor popülerliği:** Geçmiş slotların dolu olma olasılığı doktordan doktora %70–97
  arasında değişir; gelecekte yakın günler daha doludur.
- **GELMEDI oranı polikliniğe göre değişir** (%5,7 Kardiyoloji – %27,5 Psikiyatri), üstüne
  doktor bazında ±3 puanlık sapma eklenir. Bu sayede Q2 ("gelmeme oranı %20'yi geçen
  poliklinikler") 15 poliklinikten 4'ünü döndürür.
- **İptal ve yeniden verme:** Dolu slottaki randevuların %8'i iptal edilir; iptal edilen
  slotların yaklaşık yarısı başka bir hastaya yeniden verilir (13.852 slot). Bu, şemadaki
  partial unique index'in (`uq_appointment_active_slot`: bir slotta en fazla bir *aktif*
  randevu) veride de kullanıldığını gösterir.
- **Zaman tutarlılığı:** Randevu, slottan en fazla 30 gün önce alınmıştır; iptal, randevu
  alındıktan sonra ve slot saatinden önce yapılmıştır.
- Aile hekimi randevularının %80'i hekimin kendi kayıtlı hastalarındandır.
- `is_available`, slotta aktif randevu olup olmamasıyla tutarlı üretilir (bilinçli
  denormalizasyon; uygulamada randevu alma/iptal transaction'larında birlikte güncellenir).

Ortaya çıkan durum dağılımı: TAMAMLANDI %72,9 · GELMEDI %12,8 · IPTAL %7,8 · ALINDI %6,5.
Muayene (Visit) yalnızca TAMAMLANDI randevulardan üretileceği için randevu hedefi 360.000
olarak seçilmiştir; böylece Visit tablosu da 250.000 satırı geçer (~262.800).

### Muayene, tanı ve reçete (`visits.py`)

> **[Delfin]** Visit'in TAMAMLANDI randevulardan üretilmesi, tanı (ICD) dağılımı, ilaçlar,
> "hiç reçete yazmamış doktorlar" (Q3) için kural, satır sayıları.

### Tahlil ve paylaşım (`labs.py`)

> **[İpek]** Tahlil türleri ve referans aralıkları, referans dışı sonuç oranı (Q4), DataShare
> izinlerinin dağılımı (Q5), satır sayıları.

## 5.x.5 Yükleme betiği (`data/load.sql`)

- **Tek transaction:** Tüm `\copy` komutları tek bir `BEGIN ... COMMIT` içindedir. Bir tabloda
  hata olursa hiçbir şey yüklenmez (ROLLBACK); veritabanı yarım veriyle kalmaz.
- **Yabancı anahtar sırası:** Tablolar bağımlılık sırasıyla yüklenir (önce Person, Institution,
  Department; en son LabResult, DataShare).
- **Ertelenmiş (DEFERRED) özelleştirme denetimi:** `Person.role` ile Patient/Doctor/Admin alt
  tabloları arasındaki "disjoint + total" kuralını denetleyen trigger, COMMIT anında çalışır.
  Person ve alt tablosu ayrı `\copy` komutlarıyla yüklendiği için ara durumda kural geçici olarak
  bozuktur; denetim COMMIT'e ertelendiği için yükleme mümkün olur. Bu nedenle yüklemenin tek
  transaction olması zorunludur. (Ölçümde COMMIT ~0,6 sn sürmektedir; bu süre büyük ölçüde
  60.405 kişi için yapılan bu denetimdir.)
- **Sayaçların güncellenmesi:** `setval` ile tüm `SERIAL` sayaçları en büyük ID'ye çekilir.
- **`ANALYZE`:** Yüklemeden sonra planlayıcı istatistikleri güncellenir; aksi hâlde
  `EXPLAIN` çıktıları ve planlayıcının indeks seçimi gerçeği yansıtmaz.

## 5.x.6 Ölçümler

**Ortam:** Windows + WSL 2 (Ubuntu 24.04), PostgreSQL 16.15, Python 3.12.3.

**Yöntem:** Ölçümler `db/perf/load_benchmark.py` betiğiyle, her seferinde silinip yeniden
oluşturulan ayrı bir test veritabanında alındı. Yükleme senaryoları 5 kez (dönüşümlü olarak)
çalıştırıldı ve **ortanca** değer raporlandı; parantez içindeki aralık en düşük ve en yüksek
ölçümdür. Tek bir ölçüm yanıltıcı olabilir: aynı yükleme, disk durumuna bağlı olarak turdan
tura %50'ye varan fark gösterdi. Süreler donanıma göre değişir; ham çıktı
`db/perf/load_benchmark.out.txt` dosyasındadır.

### Satır sayıları (`--scale full`)

| Tablo | Satır |
|---|---:|
| Person | 60.405 |
| Patient | 60.000 |
| Doctor | 400 |
| Admin | 5 |
| Institution | 25 |
| Department | 15 |
| InstitutionDepartment | 223 |
| DoctorSchedule | 426.001 |
| **Appointment** | **360.447** |
| **Visit** | **[Delfin]** |
| **Diagnosis** | **[Delfin]** |
| Medicine / Prescription / PrescriptionItem | **[Delfin]** |
| LabTest | **[İpek]** |
| **LabResult** | **[İpek]** |
| DataShare | **[İpek]** |

CSV dosyalarının toplam boyutu 52 MB, yüklenmiş veritabanının boyutu 123 MB'tır
(randevu modülü verisiyle; diğer modüller eklenince güncellenecek).

### Üretim ve yükleme süreleri

| Adım | Süre (ortanca) | Aralık |
|---|---:|---:|
| Üretim (`generate.py --scale full`) | 6,7 sn | — |
| `\copy` Person (60.405) | 0,43 sn | 0,41 – 0,50 sn |
| `\copy` Patient (60.000) | 0,53 sn | 0,52 – 0,57 sn |
| `\copy` DoctorSchedule (426.001) | 1,85 sn | 1,82 – 1,92 sn |
| `\copy` Appointment (360.447) | 3,65 sn | 3,59 – 4,07 sn |
| COMMIT (ertelenmiş özelleştirme denetimi) | 0,62 sn | 0,61 – 0,65 sn |
| `ANALYZE` | 0,82 sn | 0,50 – 0,84 sn |
| **Yükleme toplamı** | **7,92 sn** | 7,48 – 8,22 sn |

### COPY ile INSERT karşılaştırması

Aynı 20.000 Appointment satırı, aynı yapıdaki boş bir tabloya (aynı PK ve indekslerle)
dört yöntemle yüklendi:

| Yöntem | Süre | `\copy`'ye göre |
|---|---:|---:|
| `\copy` | 0,09 sn | 1× |
| Çok satırlı INSERT (1.000 satırlık gruplar, tek transaction) | 0,14 sn | ~2× |
| Satır satır INSERT, tek transaction | 1,48 sn | ~17× |
| Satır satır INSERT, her satır ayrı transaction | 64,4 sn | ~750× |

Bu karşılaştırma tekrarlandığında da aynı sonucu verdi (son yöntem için 64–81 sn, ~750–800×).
Son yöntemle 360.447 randevunun yüklenmesi yaklaşık **20 dakika** sürerdi; `\copy` ile 4
saniyenin altındadır. Farkın en büyük kaynağı her satırdaki COMMIT'tir: her COMMIT'te
PostgreSQL, verinin kalıcı olması için işlem günlüğünü (WAL) diske yazar ve yazmanın
bitmesini bekler. Satırları tek transaction'da toplamak bu maliyeti bir kez öder; `COPY` ise
ayrıca her satır için SQL ayrıştırma ve planlama maliyetini de ortadan kaldırır.

### İndeksleri yüklemeden önce ya da sonra oluşturmak

Toplu yüklemede indeksleri veriden **sonra** oluşturmak bilinen bir hızlandırmadır: indeks her
satırda tek tek güncellenmek yerine bir kez, sıralı olarak kurulur. İki senaryo 5'er kez
ölçüldü:

| Senaryo | Yükleme | `02_indexes.sql` | Toplam (ortanca) | Aralık |
|---|---:|---:|---:|---:|
| A: indeksler önce (`setup.sql` sırası) | 7,92 sn | — | 7,92 sn | 7,48 – 8,22 sn |
| B: `02_indexes.sql` yüklemeden sonra | 7,52 sn | 0,17 sn | 7,70 sn | 7,12 – 10,80 sn |

**Bu veri boyutunda anlamlı bir fark yoktur:** ortancalar arasındaki ~%3'lük fark, ölçümlerin
kendi dalgalanmasından küçüktür ve iki senaryonun aralıkları üst üste biner. (Ön denemelerde
tek tek çalıştırmalara bakıldığında B bir seferinde A'dan %5 hızlı, bir başka seferinde %26
yavaş çıktı; tek ölçümle iki zıt sonuca da varılabilirdi.)

Bunun nedeni, `02_indexes.sql`'deki indekslerden yalnızca birinin
(`idx_appointment_patient_status`) yüklenen büyük bir tabloya ait olmasıdır; sonradan
kurulması yalnızca 0,17 sn sürer. Diğerleri henüz boş modül tablolarındadır. Yükleme
süresinin asıl kısmını oluşturan primary key, UNIQUE kısıtları ve partial unique index ise
şemanın parçasıdır ve **yükleme sırasında da gerekir**: veri bütünlüğünü (ör. bir slotta tek
aktif randevu) yükleme anında denetlerler. Bu nedenle kurulum sırası değiştirilmemiştir. Visit,
Diagnosis ve LabResult da yüklendiğinde (her biri ≥250.000 satır ve kendi indeksleriyle)
ölçüm tekrarlanacaktır.

## 5.x.7 Doğrulama

Yüklenen veri üzerinde aşağıdaki kontroller çalıştırıldı; hepsi **0** hatalı satır verdi.

| Kontrol | Hatalı satır |
|---|---:|
| `is_available` ile slottaki aktif randevu tutarsız | 0 |
| Randevu, slot saatinden sonra alınmış | 0 |
| Gelecekteki randevu TAMAMLANDI/GELMEDI | 0 |
| Geçmişteki randevu hâlâ ALINDI | 0 |
| İptal, randevu alınmadan önce ya da slot saatinden sonra | 0 |
| Hafta sonu ya da resmî tatilde slot | 0 |
| `99` ile başlamayan TC no, `@ornek.test`/`@demo.test` dışı e-posta | 0 |

Ayrıca şemadaki kısıtlar (CHECK, FK, partial unique index, özelleştirme trigger'ı) yükleme
sırasında zaten denetlenir; yükleme hatasız tamamlandığı için veri bu kısıtların hepsini
sağlamaktadır.

## Çalıştırma

```bash
python3 data/generate.py --scale full      # Windows: python data/generate.py --scale full
psql -U postgres -d bil372 -f data/load.sql

# Bu bölümdeki ölçümler (asıl veritabanına dokunmaz, geçici bir veritabanı kullanır)
PGUSER=postgres python3 db/perf/load_benchmark.py --repeat 5
```
