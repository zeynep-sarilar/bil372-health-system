# 7. Sonuç

> Ortak bölüm. Sayılar, ilgili bölümlerdeki ölçümlerden alınmıştır (Bölüm 5.x Veri Yükleme,
> 5.x Transaction Yönetimi, `db/perf/`). Bölüm numaraları rapor birleştirilirken kesinleşecek.

## 7.1 Yapılanların özeti

Bu projede MHRS ve e-Nabız'dan esinlenen, randevu ile kişisel sağlık kaydını tek bir ilişkisel
veritabanında birleştiren bir sistem tasarlandı, PostgreSQL üzerinde uygulandı ve bir web
uygulamasıyla kullanıldı. Bölüm 1'de tanımlanan problem, yani randevudan muayene sonuçlarına uzanan
sürecin tek ve tutarlı bir veri modeliyle yönetilmesi, aşağıdaki çıktılarla karşılandı:

- **Kavramsal ve mantıksal tasarım.** Miniworld kuralları (K1–K14) EER diyagramına aktarıldı.
  `Person` süper sınıfı ile `Patient`, `Doctor`, `Admin` alt sınıfları arasında disjoint ve total
  bir özelleştirme kuruldu. EER şeması Elmasri & Navathe'nin eşleme algoritmasıyla **18 tabloluk**
  ilişkisel şemaya dönüştürüldü (Bölüm 3–4).
- **Normalizasyon.** Fonksiyonel bağımlılıklar çıkarılıp tablolar 1NF'ten BCNF'ye kadar
  incelendi. Analiz sırasında `Diagnosis` tablosunda `icd_code → icd_description` geçişli
  bağımlılığı bulundu (3NF ihlali) ve tanı adları ayrı bir `IcdCode` katalog tablosuna taşındı.
  `Visit` üzerindeki `patient_id`, `doctor_id`, `institution_id` sütunları ise tarihsel kurum
  bilgisi ve sorgu performansı için **bilinçli denormalizasyon** olarak bırakıldı; tutarlılıkları
  trigger ile güvenceye alındı (Bölüm 4).
- **Bütünlük kısıtları veritabanı düzeyinde.** İş kuralları uygulamaya bırakılmadı: CHECK
  kısıtları, bileşik yabancı anahtar (`Doctor → InstitutionDepartment`), seçilmiş silme kuralları
  (reçete ve muayene için RESTRICT, tanı ve tahlil için CASCADE, aile hekimi için SET NULL),
  12 trigger (özelleştirme, Visit tutarlılığı, boş reçete yasağı vb.) ve iptal edilen slotun
  yeniden alınabilmesini sağlayan **partial unique index**
  (`uq_appointment_active_slot ... WHERE status <> 'IPTAL'`) kullanıldı.
- **View'lar ve rol tabanlı erişim.** Randevu, muayene, reçete, tahlil ve paylaşım için 7 view
  yazıldı (hepsi `security_invoker`). `admin_role`, `doctor_role` ve `patient_role` için
  GRANT/REVOKE ile tablo ve sütun yetkileri, **satır düzeyi güvenlik (RLS)** politikalarıyla da
  "hasta yalnızca kendi kaydını, doktor yalnızca kendi muayenelerini ve izin verilen kayıtları
  görür" kuralı veritabanında uygulandı; `db/tests/roles_test.sql` ile test edildi.
- **Büyük veri ve toplu yükleme.** Python ile sabit seed'li, gerçekçi dağılımlı sentetik veri
  üretildi (poliklinikten polikliniğe değişen gelmeme oranı, referans dışı tahlil sonuçları, hiç
  reçete yazmamış doktorlar). Toplam **yaklaşık 2,25 milyon satır** (Appointment 360 bin,
  Diagnosis 355 bin, LabResult 315 bin, Visit 263 bin) `COPY` ile **yaklaşık 28 saniyede**
  yüklendi. Aynı veri satır satır ve her satır ayrı transaction olarak yüklenseydi `COPY`'den
  yaklaşık 710 kat yavaş olacağı ölçüldü; indeksleri yüklemeden sonra kurmak toplam süreyi
  ~%12 kısalttı. Yükleme sonrası tutarlılık kontrollerinin hepsi 0 hatalı satır verdi.
- **Transaction yönetimi.** Ara raporda planlanan dört senaryonun hepsi (randevu alma, randevu
  iptali, reçete yazma, veri paylaşım izni verme) ve iki ek işlem (muayene açma, gelmedi
  işaretleme) düz JDBC ile açık `BEGIN / COMMIT / ROLLBACK` olarak yazıldı. Eşzamanlılık
  `SELECT ... FOR UPDATE` kilidi ve partial unique index ile iki katmanda korundu: aynı boş slota
  aynı anda istek gönderen 10 hastanın yalnızca biri COMMIT edildi, diğer 9'u ROLLBACK oldu.
- **Analitik sorgular ve indeks performansı.** JOIN, alt sorgu, GROUP BY/HAVING ve `RANK()`
  window function içeren beş analitik sorgu (Q1–Q5) yazıldı. Yedi performans indeksinin etkisi
  `EXPLAIN (ANALYZE, BUFFERS)` ile indeksli ve indekssiz ölçüldü. Örneğin hastanın randevu listesi
  11,2 ms'den 0,4 ms'ye, doktorun günlük randevuları 12,4 ms'den 0,08 ms'ye, tahlil sonuçları
  60 ms'den 0,26 ms'ye, hiç reçete yazmamış doktorları bulan Q3 sorgusu ise 575 ms'den 147 ms'ye
  indi. Q3'te ayrıca bağlı alt sorgunun `MATERIALIZED` CTE'ye alınmasıyla süre ~1,4 sn'den
  ~150 ms'ye düşürüldü.
- **Uygulama.** Java 17, Spring Boot 3, düz JDBC ve Thymeleaf ile üç katmanlı bir web uygulaması
  geliştirildi. Hasta, doktor ve yönetici rollerinin her biri kendi menüsünü görür; randevu alma
  ve iptal, günlük randevular, muayene kaydı, reçete yazma, tahlil, paylaşım izinleri, doktor ve
  takvim yönetimi ile beş sorguyu gösteren rapor ekranları çalışmaktadır. Bütün sorgular
  `PreparedStatement` ile parametrelidir, şifreler PBKDF2-SHA256 ile özetlenerek saklanır ve her
  işlemin sonucu (COMMIT ya da ROLLBACK) kullanıcıya gösterilir (Bölüm 6).

## 7.2 Öğrenilenler

- **Kuralı veritabanına koymak, uygulamaya güvenmekten daha sağlamdır.** Eşzamanlılık deneyinde
  uygulamadaki kilit kaldırıldığında bile partial unique index ikinci aktif randevuyu engelledi.
- **Normalizasyon ile performans arasında bilinçli bir denge kurulabilir.** `IcdCode`
  ayrıştırması güncelleme anomalisini kaldırdı. `Visit` üzerindeki denormalizasyonun yazma
  tarafındaki maliyeti ise ölçüldü: tutarlılık trigger'ı Visit yüklemesinin ~%23'ünü oluşturuyor.
  Karşılığında okuma sorguları uzun JOIN zincirinden kurtuldu.
- **İndeksin faydası sorgunun seçiciliğine bağlıdır.** Az satır döndüren erişim yollarında
  (bir hastanın randevuları, bir doktorun günü) indeks süreyi on kattan yüz kata kadar
  kısalttı. Daha çok satır okuyan sorgularda kazanç daha sınırlı kaldı: son 30 günün referans
  dışı sonuçları sorgusu yalnızca ~2 kat (30 ms'den 14,6 ms'ye), Q3 ise ~3,9 kat hızlandı.
- **Ölçüm tekrarlanmalıdır.** Aynı yükleme turdan tura %50'ye varan fark gösterdi; bu yüzden
  süreler 5 tekrarın ortancası olarak raporlandı.
- **Toplu yüklemede asıl maliyet COMMIT'tir.** Satır satır INSERT ile `COPY` arasındaki farkın
  çoğu, her COMMIT'te işlem günlüğünün (WAL) diske yazılmasından geliyor.

## 7.3 Sınırlılıklar

- Uygulama veritabanına tek bir yetkili kullanıcıyla bağlanır; "kendi kaydı" kısıtı uygulamada
  sorgu düzeyinde (`WHERE patient_id = ?`) uygulanır. RLS modeli veritabanında kurulmuş ve psql'de
  `SET ROLE` ile test edilmiştir, ancak uygulama her istekte rol değiştirmez.
- `DoctorSchedule.is_available` ile slottaki aktif randevu aynı bilgiyi iki yerde tutar. İkisi
  aynı transaction içinde güncellenir ve tutarsızlık sorgusu 0 döner, fakat bu bir
  denormalizasyondur.
- Veri sentetiktir ve tek bir yılı (2026) kapsar. Dağılımlar gerçekçi olacak şekilde seçilmiştir,
  ancak gerçek MHRS/e-Nabız istatistikleriyle birebir aynı değildir.
- Randevusuz (acil) ziyaret, sevk, radyoloji, ödeme ve eczane süreçleri kapsam dışında
  bırakılmıştır (Bölüm 1.3).

## 7.4 Geliştirme önerileri

- Uygulamanın her istekte `SET LOCAL ROLE` ve `set_config('app.person_id', ..., true)` çalıştırarak
  RLS modelini doğrudan kullanması.
- Randevuya gelmeme oranını azaltmak için hatırlatma bildirimleri ve gelmeme geçmişine göre
  randevu kısıtı.
- Çok yıllık veride `Appointment` ve `Visit` tablolarının tarihe göre bölümlenmesi (partitioning)
  ve yönetici raporları için materialized view kullanılması.
- Acil servis, sevk ve radyoloji modüllerinin aynı veri modeline eklenmesi.

Sonuç olarak proje, ders kapsamında istenen bütün aşamaları (EER, normalizasyon, kısıtlar,
view, rol tabanlı erişim, 250.000'i aşan toplu veri, indeks performansı, analitik sorgular,
transaction yönetimi ve JDBC ile çalışan bir uygulama) tek bir tutarlı sistem üzerinde
göstermektedir.
