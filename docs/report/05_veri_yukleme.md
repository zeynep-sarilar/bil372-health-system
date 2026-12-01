# 5.x Veri Yükleme

> Yazan: Zeynep Sarılar. Bölüm numarası rapor birleştirilirken kesinleşecek.
> Satır sayıları ve ölçümler tüm modüllerin verisiyle alınmıştır. Muayene/tanı/reçete kuralları
> Delfin Kütükcü, tahlil ve paylaşım kuralları İpek Atak tarafından yazılmıştır.

## 5.x.1 Gereksinim

Proje tanımı, ana tablolarda en az **250.000 satır** bulunmasını ve verinin satır satır
`INSERT` yerine **toplu (bulk/batch)** yöntemle yüklenmesini istemektedir. Gerçek sağlık
verisi kullanılamayacağı için tüm veri **sentetik** olarak üretilmiştir. TC kimlik numarası,
telefon ve e-posta adresleri tamamen sahtedir, şifreler hash'lenmiş olarak saklanır.

Bu şartın uygulandığı büyük tablolar ve tam ölçekteki (`--scale full`) satır sayıları:

| Tablo | Satır | ≥ 250.000 |
|---|---:|:---:|
| Appointment | 360.447 | ✓ |
| Visit | 262.824 | ✓ |
| Diagnosis | 354.946 | ✓ |
| LabResult | 314.879 | ✓ |

Toplamda 18 tabloya yaklaşık 2,25 milyon satır yüklenir (tüm tablolar 5.x.6'da).

İşlem iki adımdan oluşur:

```
1. Üretim                              2. Yükleme
python3 data/generate.py --scale full  psql -d bil372 -f data/load.sql
        │                                      │
        ▼                                      ▼
data/out/<tablo>.csv (18 dosya)  ──►  PostgreSQL tabloları (\copy)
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
| `visits.py` | Visit, IcdCode, Diagnosis, Medicine, Prescription, PrescriptionItem | Delfin |
| `labs.py` | LabTest, LabResult, DataShare | İpek |

Modüller bu sırayla çalışır; her modül, öncekilerin ürettiği bilgileri (ör. doktor listesi,
tamamlanan randevular) ortak bir bağlam nesnesinden (`ctx.shared`) okur. Ortak kurallar
`data/gen/common.py` dosyasındadır:

- **Sabit seed (372):** Aynı komut her çalıştırıldığında bayt bayt aynı CSV dosyalarını üretir
  (18 dosyanın tamamı karşılaştırılarak doğrulandı). Her modülün kendi rastgele sayı üreteci
  vardır (`ctx.rng_for("appointments")`); böylece bir modülde yapılan değişiklik diğer modüllerin
  verisini değiştirmez. Bu da doğrulandı: muayene ve tahlil üreticileri eklendikten sonra kişi,
  kurum, slot ve randevu dosyaları öncekiyle bayt bayt aynı kaldı. Raporda ve demoda gösterilen
  sonuçlar herkesin bilgisayarında aynıdır.
- **ID'leri üretici verir:** Satırlar veritabanına girmeden önce birbirine yabancı anahtarla
  bağlanabilsin diye ID'ler `SERIAL` sayaçlarına bırakılmaz. Yüklemeden sonra `setval` ile
  sayaçlar en büyük ID'nin ötesine alınır; uygulamanın ekleyeceği yeni satırlar çakışmaz.
- **Satırlar belleğe toplanmaz:** Her satır üretildiği anda dosyaya yazılır. Tam ölçekte
  üretim (2,25 milyon satır) yaklaşık 120 MB bellekle tamamlanır.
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
- **Hasta seçimi:** Aile hekiminin kendi kayıtlı hastaları dışındaki bütün randevularda hasta,
  tüm hasta havuzundan ağırlıklı seçilir (Pareto dağılımı: birkaç hasta sık, çoğu seyrek randevu
  alır). Demo hastasının ağırlığı ortalamanın yaklaşık 5 katıdır ki ekranları dolu görünsün.
- **İl bilgisi yok:** Şemada hastanın ikamet ettiği il tutulmaz; bu yüzden randevular ilden
  bağımsız dağıtılmıştır ve bir hasta farklı illerdeki doktorlardan randevu alabilir (demo
  hastasının randevuları birçok ile yayılır). Gerçekte hastalar çoğunlukla kendi illerinde randevu
  alır. Analitik sorguların hiçbiri hastanın iline bakmadığı için bu basitleştirme sorgu
  sonuçlarını ve indeks ölçümlerini etkilemez.
- `is_available`, slotta aktif randevu olup olmamasıyla tutarlı üretilir (bilinçli
  denormalizasyon; uygulamada randevu alma/iptal transaction'larında birlikte güncellenir).

Ortaya çıkan durum dağılımı: TAMAMLANDI %72,9 · GELMEDI %12,8 · IPTAL %7,8 · ALINDI %6,5.
Muayene (Visit) yalnızca TAMAMLANDI randevulardan üretileceği için randevu hedefi 360.000
olarak seçilmiştir; böylece Visit tablosu da 250.000 satırı geçer (262.824 muayene; her biri bir
TAMAMLANDI randevuya karşılık gelir).

### Muayene, tanı ve reçete (`visits.py`)

> Yazan: Delfin Kütükcü.

- **Muayene (Visit):** Her TAMAMLANDI randevu için tam bir muayene üretilir (262.824 satır).
  Hasta, doktor ve kurum randevudakiyle aynıdır, muayene tarihi slotun başlangıcıdır. Bu
  tutarlılığı `trg_visit_consistency` trigger'ı yükleme sırasında da denetler. Randevular zamana
  göre sıralı işlendiği için `visit_id` ve reçete numaraları kronolojik artar. Muayenelerin
  %35'inde kısa bir doktor notu vardır.
- **Tanı (Diagnosis, IcdCode):** Şikâyet ve tanılar polikliniğe göre seçilir (Kardiyoloji'de
  hipertansiyon, Dermatoloji'de akne gibi); her poliklinik için ağırlıklı bir ICD-10 listesi
  vardır. Muayene başına 1 (%70), 2 (%25) ya da 3 (%5) tanı konur, ortalama 1,35. Aynı
  muayenede aynı kod iki kez seçilmez (`UNIQUE (visit_id, icd_code)`). Profillerde geçen 69
  kod `IcdCode` kataloğunu oluşturur; en sık tanılar I10 (hipertansiyon) ve E11.9 (tip 2
  diyabet). Tanıların %15'inde tanıya özel bir not bulunur.
- **İlaç (Medicine):** Ağrı kesici, antibiyotik, solunum, kalp, diyabet, mide, nöro-psikiyatri
  gibi gruplardan 69 ilaçlık bir katalog (etken madde × doz × form). Ticari adlar uydurmadır.
- **Reçete (Prescription):** Yalnızca ilaç grubu olan bir tanı konduysa reçete yazılabilir.
  Reçeteyle bitme olasılığı polikliniğe göre değişir (Psikiyatri %77,5 ile en yüksek, Göz
  Hastalıkları %20,7 ile en düşük); üstüne her doktorun kendi "reçete yazma eğilimi"
  (0,6–1,3 katsayı) eklenir. Toplamda muayenelerin %51,6'sı reçeteyle biter (135.557 reçete).
  Reçete, muayeneden 5–14 dakika sonra yazılır; numarası `ER<yıl>-<7 hane>` biçimindedir.
- **Hiç reçete yazmamış doktorlar (Q3):** Doktorların %5'inin (400 doktordan 20'si) katsayısı
  sıfırdır, yani muayene yapsalar da hiç reçete yazmazlar. Böylece Q3 anlamlı bir sonuç
  döndürür. Demo doktoru her zaman reçete yazar ki ekranlar dolu görünsün.
- **Reçete kalemi (PrescriptionItem):** Reçete başına 1–4 ilaç, ortalama 1,82 (246.577 satır).
  İlk ilaç tanının grubundan, sonrakiler çoğunlukla aynı gruptan, bazen destekleyici bir ağrı
  kesicidir. Aynı etken madde bir reçetede iki kez yer almaz. Kronik gruplarda (kalp, diyabet,
  nöro-psikiyatri) kullanım süresi 30/60/90 gün, diğerlerinde 5–30 gündür.
- **Boş reçete olmaz:** Ertelenmiş `trg_prescription_not_empty` trigger'ı COMMIT anında her
  reçetenin en az bir kalemi olduğunu denetler. Yükleme tek transaction olduğu için bu kural
  bütün veri için bir kez, sonda çalışır.

### Tahlil ve paylaşım (`labs.py`)

> Yazan: İpek Atak.

- **Tahlil kataloğu (LabTest):** Hemogram, biyokimya, lipid, tiroid, vitamin ve inflamasyon
  gruplarından 25 tahlil. Birimler ve referans aralıkları erişkin değerlerine yakın seçilmiştir
  (ör. Hemoglobin 12,0–17,5 g/dL, Açlık Kan Şekeri 70–100 mg/dL, TSH 0,4–4,0 mIU/L). Her aralık
  `CHECK (ref_min <= ref_max)` kısıtını sağlar.
- **Muayene başına tahlil (LabResult):** Tahlil sayısı ortalaması 1,2 olan Poisson dağılımıyla
  seçilir (en fazla 6). Muayenelerin %30,3'ünde hiç tahlil yoktur. Sonuç, muayeneden 30 dakika
  ile 6 saat sonra çıkar. Toplam 314.879 sonuç (≥ 250.000).
- **Polikliniğe göre tahlil seçimi:** Her poliklinikte 3–5 "odak" tahlil 4 kat ağırlıklıdır
  (Endokrinoloji'de TSH ve HbA1c, Kardiyoloji'de lipid paneli, Üroloji'de kreatinin ve üre
  gibi). En sık istenen tahliller Açlık Kan Şekeri (30.974) ve Hemoglobin (30.174).
- **Sonuç değerleri:** Her sonuç, referans aralığının ortasını merkez alan normal dağılımla
  üretilir (standart sapma = aralığın yarı genişliği / 1,6). Böylece sonuçların yaklaşık %10'u
  kendiliğinden aralık dışına düşer: gerçekleşen dağılım %89,8 normal, %4,8 düşük, %5,4 yüksek.
  Değer sıfırın altına düşmez. Alt sınırı 0 olan tahlillerde (CRP, Sedimantasyon) yalnızca
  "yüksek" sonuç mümkün olduğu için aralık dışı oranı daha düşüktür (%5,6 ve %4,8; en yüksek
  oran %11,7 ile Demir).
- **Kronik sapma (Q4 için):** Hastaların %12'sinde 1–2 tahlilin ortalaması, aralığın yarı
  genişliğinin 1,8 katı kadar yukarı ya da aşağı kaydırılır. Bu hastalar o tahlilde tekrar tekrar
  aralık dışı sonuç verir (ör. hep yüksek şeker). Sonuçta 21.307 hastanın en az bir sonucu aralık
  dışıdır; Q4'ün eşiğini (en az 3 aralık dışı sonuç) 2.101 hasta geçer ve sorgu bunlardan en çok
  aralık dışı sonucu olan 100 hastayı listeler.
- **Veri paylaşım izni (DataShare):** Hastaların %25'i (15.098 hasta) 1 (%60), 2 (%30) ya da 3
  (%10) farklı doktora izin verir; toplam 22.627 izin. Kapsam dağılımı: TUMU %39,3, TAHLIL %25,3,
  MUAYENE %20,1, RECETE %15,2. Süre 7, 30, 90, 180 ya da 365 gündür (en sık 30 gün). Aynı hasta
  aynı doktora tek izin verir; veride tekrar eden hasta–doktor çifti yoktur.
- **Zaman ve Q5:** İzin tarihleri "bugün"den (28.11.2026) önceki 12 aya yayılır; izinlerin %20'si
  (4.524) son 30 gündedir. Q5 bu pencereyi `LOCALTIMESTAMP - INTERVAL '30 days'` ile hesapladığı
  için sorgu sonucu çalıştırılan güne göre değişir; demo öncesi veri güncel tarihle yeniden
  üretilmelidir.
- **Doktor popülerliği:** Doktorların izin alma ağırlığı Pareto dağılımından gelir ve yaklaşık
  %10'u hiç izin almaz (gerçekleşen: 400 doktordan 36'sı). En çok izin alan doktor 516 izin
  almıştır. Böylece Q5'teki `RANK()` sıralamasında hem belirgin farklar hem eşitlikler oluşur.
- **Demo hesapları:** Demo hastası, demo doktoruna TUMU kapsamlı (90 gün) ve bir başka doktora
  TAHLIL kapsamlı (30 gün) aktif izin, bir doktora da süresi dolmuş bir RECETE izni vermiştir. Demo
  doktoru ayrıca 8 hastadan aktif izin almıştır. Böylece "Paylaşım İzinleri" ve "Hasta Kayıtları"
  ekranları demoda boş görünmez. TX4'ün ROLLBACK durumu da hazır bir örnekle gösterilebilir: demo
  doktoruna verilecek her yeni izin, zaten var olan TUMU izni kapsamında kalır.

## 5.x.5 Yükleme betiği (`data/load.sql`)

- **Tek transaction:** Tüm `\copy` komutları tek bir `BEGIN ... COMMIT` içindedir. Bir tabloda
  hata olursa hiçbir şey yüklenmez (ROLLBACK); veritabanı yarım veriyle kalmaz.
- **Yabancı anahtar sırası:** Tablolar bağımlılık sırasıyla yüklenir (önce Person, Institution,
  Department; en son LabResult, DataShare).
- **Ertelenmiş (DEFERRED) özelleştirme denetimi:** `Person.role` ile Patient/Doctor/Admin alt
  tabloları arasındaki "disjoint + total" kuralını denetleyen trigger, COMMIT anında çalışır.
  Person ve alt tablosu ayrı `\copy` komutlarıyla yüklendiği için ara durumda kural geçici olarak
  bozuktur; denetim COMMIT'e ertelendiği için yükleme mümkün olur. Bu nedenle yüklemenin tek
  transaction olması zorunludur. (Ölçümde COMMIT ~1,5 sn sürmektedir; bu süre ertelenmiş
  denetimleri ve yüklenen verinin kalıcı hâle getirilmesini içerir.)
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

| Tablo | Satır | Modül |
|---|---:|---|
| DoctorSchedule | 426.001 | Randevu |
| **Appointment** | **360.447** | Randevu |
| **Diagnosis** | **354.946** | Muayene |
| **LabResult** | **314.879** | Tahlil |
| **Visit** | **262.824** | Muayene |
| PrescriptionItem | 246.577 | Reçete |
| Prescription | 135.557 | Reçete |
| Person | 60.405 | Kimlik |
| Patient | 60.000 | Kimlik |
| DataShare | 22.627 | Paylaşım |
| Doctor | 400 | Kimlik |
| InstitutionDepartment | 223 | Kurum |
| IcdCode | 69 | Muayene |
| Medicine | 69 | Reçete |
| Institution | 25 | Kurum |
| LabTest | 25 | Tahlil |
| Department | 15 | Kurum |
| Admin | 5 | Kimlik |
| **Toplam** | **2.245.094** | |

CSV dosyalarının toplam boyutu 106 MB, yüklenmiş veritabanının boyutu (indeksler dahil)
yaklaşık 300 MB'tır.

### Üretim ve yükleme süreleri

Üretim 14,9 sn sürer (core 1,0 · appointments 5,1 · visits 4,5 · labs 2,5 sn). Yükleme
(`data/load.sql`, 5 turun ortancası):

| Adım | Süre (ortanca) | Aralık |
|---|---:|---:|
| `\copy` Person (60.405) | 0,48 sn | 0,43 – 0,71 sn |
| `\copy` Patient (60.000) | 0,58 sn | 0,55 – 0,91 sn |
| `\copy` DoctorSchedule (426.001) | 1,95 sn | 1,86 – 3,02 sn |
| `\copy` Appointment (360.447) | 4,36 sn | 3,94 – 6,10 sn |
| `\copy` Visit (262.824) | 8,19 sn | 8,08 – 8,50 sn |
| `\copy` Diagnosis (354.946) | 3,06 sn | 3,04 – 3,26 sn |
| `\copy` Prescription (135.557) | 1,40 sn | 1,35 – 1,46 sn |
| `\copy` PrescriptionItem (246.577) | 1,78 sn | 1,77 – 1,80 sn |
| `\copy` LabResult (314.879) | 3,06 sn | 2,76 – 6,86 sn |
| `\copy` DataShare (22.627) | 0,17 sn | 0,17 – 0,19 sn |
| COMMIT (ertelenmiş denetimler) | 1,53 sn | 1,49 – 1,64 sn |
| `ANALYZE` | 0,81 sn | 0,79 – 2,00 sn |
| **Yükleme toplamı** | **28,33 sn** | 26,87 – 32,08 sn |

Satır başına en pahalı tablo **Visit**'tir: 262.824 satır 8,2 sn sürerken daha büyük
Appointment (360.447 satır) 4,4 sn sürer. Visit'e yazılan her satırda:

- **Tutarlılık trigger'ı** (`01_triggers.sql`, `trg_visit_consistency`) iki sorgu çalıştırır:
  randevudaki hasta ve slotun doktoru (Appointment ⨝ DoctorSchedule) ile doktorun kurumu
  (Doctor). Visit, trigger kapatılarak ayrıca yüklendiğinde süre 8,7 sn'den 6,7 sn'ye indi
  (3 turdan 2'si; biri gürültülüydü): **trigger'ın payı ~2 sn, yani ~%23'tür.** Bu,
  `patient_id`/`doctor_id`/`institution_id` sütunlarının bilinçli denormalizasyonunun yazma
  tarafındaki maliyetidir; karşılığında okuma sorguları JOIN zincirinden kurtulur.
- Kalan süre büyük olasılıkla tablonun **4 yabancı anahtarının** (Appointment'ta 2) satır
  başına denetiminden ve **4 indeksin** (PK, `UNIQUE (appointment_id)`, iki ikincil indeks)
  bakımından gelir; bu ikisi ayrıca ölçülmemiştir.

### COPY ile INSERT karşılaştırması

Aynı 20.000 Appointment satırı, aynı yapıdaki boş bir tabloya (aynı PK ve indekslerle)
dört yöntemle yüklendi:

| Yöntem | Süre | `\copy`'ye göre |
|---|---:|---:|
| `\copy` | 0,10 sn | 1× |
| Çok satırlı INSERT (1.000 satırlık gruplar, tek transaction) | 0,15 sn | ~1,5× |
| Satır satır INSERT, tek transaction | 1,90 sn | ~19× |
| Satır satır INSERT, her satır ayrı transaction | 73,8 sn | ~710× |

Bu karşılaştırma dört kez tekrarlandı ve her seferinde aynı tabloyu verdi (son yöntem için
64–81 sn, `\copy`'nin ~710–800 katı). Son yöntemle 360.447 randevunun yüklenmesi
**20–25 dakika** sürerdi; `\copy` ile 5 saniyenin altındadır. Farkın en büyük kaynağı her satırdaki COMMIT'tir: her COMMIT'te
PostgreSQL, verinin kalıcı olması için işlem günlüğünü (WAL) diske yazar ve yazmanın
bitmesini bekler. Satırları tek transaction'da toplamak bu maliyeti bir kez öder; `COPY` ise
ayrıca her satır için SQL ayrıştırma ve planlama maliyetini de ortadan kaldırır.

### İndeksleri yüklemeden önce ya da sonra oluşturmak

Toplu yüklemede indeksleri veriden **sonra** oluşturmak bilinen bir hızlandırmadır: indeks her
satırda tek tek güncellenmek yerine bir kez, sıralı olarak kurulur. İki senaryo 5'er kez
ölçüldü:

| Senaryo | Yükleme | `02_indexes.sql` | Toplam (ortanca) | Aralık |
|---|---:|---:|---:|---:|
| A: indeksler önce (`setup.sql` sırası) | 28,33 sn | — | 28,33 sn | 26,87 – 32,08 sn |
| B: `02_indexes.sql` yüklemeden sonra | 24,32 sn | 0,72 sn | **25,05 sn** | 24,12 – 28,29 sn |

**İndeksleri sonradan kurmak toplam süreyi ~%12 kısaltır.** Yüklemede kazanılan 4 saniyenin
yanında, 7 indeksin veriden sonra kurulması yalnızca 0,72 sn sürer. Kazanç, indeksi olan
tablolarda görülür (ortanca, A → B):

| Tablo | `02_indexes.sql`'deki indeksi | A | B |
|---|---|---:|---:|
| Appointment | `(patient_id, status)` | 4,36 sn | 3,23 sn |
| Visit | `(patient_id, visit_date)`, `(doctor_id, visit_date)` | 8,19 sn | 7,14 sn |
| LabResult | `(visit_id)`, `(test_id, result_date)` | 3,06 sn | 2,57 sn |
| Prescription | `(visit_id)` | 1,40 sn | 1,25 sn |
| Diagnosis | `(visit_id)` | 3,06 sn | 3,19 sn |
| DoctorSchedule, PrescriptionItem, Person, Patient | yok | ≈ | ≈ |

İndeksi olmayan tablolarda süreler değişmemiştir; bu, farkın gerçekten indeks bakımından
geldiğini gösteren bir kontrol grubudur. Diagnosis'te ise beklenen kazanç görülmemiştir;
nedeni bu ölçümle ayrıştırılamamıştır.

*Not:* Bu ölçüm, `02_indexes.sql`'de 7 indeks varken yapılmıştır. Tablodaki `Diagnosis (visit_id)`
indeksi (`idx_diagnosis_visit`) daha sonra gereksiz olduğu için kaldırılmıştır (Bölüm 5.x.6);
güncel dosyada 6 indeks vardır.

**Veri boyutunun etkisi:** Aynı deney yalnızca randevu modülünün verisiyle (2 büyük tablo)
yapıldığında anlamlı bir fark çıkmamıştı (7,92 sn'ye karşı 7,70 sn, aralıklar tamamen
örtüşüyordu): o anda `02_indexes.sql`'deki indekslerden yalnızca biri dolu bir tabloya aitti.
Ayrıca tek tek çalıştırmalara bakıldığında B bir seferinde %5 hızlı, bir başka seferinde %26
yavaş çıkmıştı. Tekrarlı ölçüm yapılmasının nedeni budur.

**Neden kurulum sırası değiştirilmedi?** `setup.sql`, boş bir veritabanını tek komutla
kullanıma hazır hâle getirir; geliştirme sırasında küçük veriyle ya da hiç veri yüklemeden de
kullanılır. Kazanç (tam veride ~3 sn) bu sadeliği bozmaya değmez. Deney yalnızca
`02_indexes.sql`'deki performans indekslerini kapsar. Primary key, UNIQUE kısıtları ve partial
unique index de teknik olarak yüklemeden sonra (`ALTER TABLE ... ADD CONSTRAINT`,
`CREATE UNIQUE INDEX`) kurulabilirdi; ancak bu durumda hatalı bir satır (ör. bir slotta iki
aktif randevu) yükleme anında değil, en sonda fark edilir ve hangi satırın sorunlu olduğunu
bulmak zorlaşır. Bu nedenle şemanın parçası olarak yükleme sırasında da yerinde tutulmuştur.
Çok daha büyük bir veri için önerilen sıra B senaryosudur (`00_schema` → `01_triggers` →
yükleme → `02_indexes` → `03_views` → `04_roles`).

## 5.x.7 Doğrulama

Yüklenen veri üzerinde aşağıdaki kontroller çalıştırıldı; hepsi **0** hatalı satır verdi.

| Kontrol | Hatalı satır |
|---|---:|
| Visit sayısı ≠ TAMAMLANDI randevu sayısı (262.824 = 262.824) | 0 |
| TAMAMLANDI olmayan randevuya bağlı Visit | 0 |
| `is_available` ile slottaki aktif randevu tutarsız | 0 |
| Randevu, slot saatinden sonra alınmış | 0 |
| Gelecekteki randevu TAMAMLANDI/GELMEDI | 0 |
| Geçmişteki randevu hâlâ ALINDI | 0 |
| İptal, randevu alınmadan önce ya da slot saatinden sonra | 0 |
| Hafta sonu ya da resmî tatilde slot | 0 |
| `99` ile başlamayan TC no, `@ornek.test`/`@demo.test` dışı e-posta | 0 |

Ayrıca şemadaki kısıtlar (CHECK, FK, partial unique index, özelleştirme ve Visit tutarlılık
trigger'ları) yükleme sırasında zaten denetlenir; yükleme hatasız tamamlandığı için veri bu
kısıtların hepsini sağlamaktadır. Boş bir veritabanında `db/tests/schema_test.sql`'in 25
kontrolünün tamamı geçmektedir (test sabit kimlikli örnek satırlar eklediği için veri
yüklemeden önce çalıştırılır).

## Çalıştırma

```bash
python3 data/generate.py --scale full      # Windows: python data/generate.py --scale full
psql -U postgres -d bil372 -f data/load.sql

# Bu bölümdeki ölçümler (asıl veritabanına dokunmaz, geçici bir veritabanı kullanır)
PGUSER=postgres python3 db/perf/load_benchmark.py --repeat 5
```
