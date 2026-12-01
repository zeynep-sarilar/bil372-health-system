# 6.x Uygulama: Tahlil, Veri Paylaşımı ve Yönetici Ekranları

> Yazan: İpek Atak. Bölüm numarası rapor birleştirilirken kesinleşecek.
> Ekran görüntüleri tam ölçekli veriyle (`--scale full`) ve demo hesaplarıyla alınmıştır
> (`hasta@demo.test`, `doktor@demo.test`, `admin@demo.test`; yalnızca TAHLIL izni örneği için
> `serkan.kara7@ornek.test`; şifre `Parola123`). Yazma işlemleri `bil372` veritabanının bir
> kopyasında (`CREATE DATABASE bil372_shots TEMPLATE bil372`) yapılmıştır; asıl veri değişmemiştir.

Bu modülün ekranları `app/src/main/java/.../lab/` (tahlil), `.../share/` (veri paylaşımı) ve
`.../admin/InstitutionController.java`, `.../admin/ReportController.java` (yönetici)
dosyalarındadır. Tüm sorgular `PreparedStatement` ile parametrelidir. Hasta yalnızca kendi
kayıtlarını, doktor yalnızca kendi muayenelerini ve kendisine **geçerli izin vermiş** hastaların
kayıtlarını görür: `patient_id` ya da `doctor_id` her sorguda oturumdaki kullanıcıdan alınır,
URL'den gelen değere güvenilmez. Çok tablolu yazma işlemleri `Tx` yardımcısıyla açıkça
`BEGIN / COMMIT / ROLLBACK` olarak yönetilir ve konsola işlem adıyla yazılır.

| Rol | Menü | Adres | Kullanılan nesneler |
|---|---|---|---|
| Hasta | Tahlil Sonuçlarım | `/patient/labs` | `v_lab_result_detail` |
| Hasta | Paylaşım İzinleri, izin verme (**TX4**), geri alma | `/patient/shares` | `v_data_share_detail`, `DataShare`, `Patient`, `Doctor` |
| Doktor | Hasta Kayıtları | `/doctor/patients`, `/doctor/patients/{id}` | `v_data_share_detail`, `DataShare`, `Visit`, `Prescription`, `v_lab_result_detail` |
| Doktor | Tahlil (sonuç girme) | `/doctor/labs` | `Visit`, `LabTest`, `LabResult`, `v_lab_result_detail`, `idx_labresult_visit` |
| Yönetici | Kurum ve Poliklinik Yönetimi | `/admin/institutions` | `Institution`, `Department`, `InstitutionDepartment` |
| Yönetici | Raporlar (5 analitik sorgu) | `/admin/reports` | `db/queries/q1..q5_*.sql` |

## 6.x.1 Hasta: Tahlil Sonuçlarım

![Tahlil Sonuçlarım](../screenshots/ipek-01-hasta-tahlil-sonuclarim.png)

Hasta tüm tahlil sonuçlarını tarih, tahlil adı, değer ve birim, referans aralığı, isteyen doktor
ve kurumla birlikte görür. Veri `v_lab_result_detail` view'ından okunur. View her sonucun
durumunu referans aralığına göre hesaplar (`result_flag`: `DUSUK`, `YUKSEK`, `NORMAL`). Aralık
dışındaki satırlar kırmızı zeminle ve ↓ Düşük / ↑ Yüksek etiketiyle gösterilir. `LabResult`
tablosunda hasta sütunu yoktur. Hasta, sonucun bağlı olduğu muayene (`LabResult → Visit`)
üzerinden bulunur; bu yüzden view `Visit` ile JOIN yapar.

![Yalnızca referans dışı sonuçlar](../screenshots/ipek-02-hasta-tahlil-referans-disi.png)

Sayfadaki iki filtre (tahlil türü ve **Yalnızca referans aralığı dışındakiler**) isteğe
bağlıdır. Filtre seçilip seçilmediğine göre SQL metni birleştirilmez; tek ve sabit bir sorgu
`? IS NULL OR test_id = ?` ve `NOT ? OR result_flag <> 'NORMAL'` kalıbıyla iki durumu da karşılar.
Böylece kullanıcı girdisi hiçbir zaman SQL metnine eklenmez. Ekranda demo hastanın tek aralık
dışı sonucu (B12 vitamini, 149 pg/mL, referans 200–900) görünmektedir.

## 6.x.2 Hasta: Paylaşım İzinleri ve İzin Verme (TX4)

![Paylaşım İzinleri](../screenshots/ipek-03-hasta-paylasim-izinleri.png)

Hasta, verisini belirli bir doktorla belirli bir süre ve kapsamda paylaşır. Kapsamlar
`TUMU` (tüm kayıtlar), `MUAYENE` (muayene ve tanılar), `RECETE` ve `TAHLIL`; süreler 7, 30, 90,
180 ve 365 gündür. Doktor listesi poliklinik başlıkları altında gruplanır. **İzinlerim** tablosu
`v_data_share_detail` view'ından okunur. View her izin için `is_active` (`granted_at ≤ şimdi <
expires_at`) değerini sorgu anında hesaplar; böylece süresi dolan izin, ayrı bir güncelleme
gerekmeden "Sona erdi" görünür.

**İzin verme** tek bir transaction'dır:

```
BEGIN
  SELECT person_id FROM Patient WHERE person_id = ? FOR UPDATE      -- 1. hasta satırı kilitlenir
  SELECT ... FROM Doctor d JOIN Person p ... WHERE d.person_id = ?
     FOR SHARE OF d                                                  -- 2. doktor var mı, silinemesin
  (kapsam ve süre geçerli mi?)                                       -- 3.
  SELECT scope, expires_at FROM DataShare
   WHERE patient_id = ? AND doctor_id = ? AND <geçerli>
     AND (scope = ? OR scope = 'TUMU')                               -- 4. kapsayan izin var mı?
  INSERT INTO DataShare (patient_id, doctor_id, scope, granted_at, expires_at)
  VALUES (?, ?, ?, LOCALTIMESTAMP, LOCALTIMESTAMP + make_interval(days => ?))   -- 5.
COMMIT          -- herhangi bir adımda hata → ROLLBACK
```

- **Kilit neden hasta satırında?** "Aktif izin var mı?" sorusu, henüz var olmayan bir
  `DataShare` satırını sorar ve var olmayan satır kilitlenemez. Aynı hastanın eşzamanlı iki izin
  isteği `Patient` satırındaki `FOR UPDATE` kilidinde sıraya girer. İkincisi, birincinin eklediği
  izni görür; aynı izin iki kez eklenmez.
- **Doktor `FOR SHARE`:** İşlem bitene kadar doktor kaydı silinemez ya da değiştirilemez, ama
  başka hastaların aynı doktora izin vermesini engellemez.
- **Veritabanındaki ikinci güvence:** Kapsam `CHECK (scope IN ('TUMU','MUAYENE','RECETE','TAHLIL'))`
  ile, süre `CHECK (expires_at > granted_at)` ile şemada da denetlenir. Uygulamadaki denetim
  yalnızca kullanıcıya anlaşılır bir mesaj vermek içindir.

![İzin verildi (COMMIT)](../screenshots/ipek-04-hasta-izin-commit.png)

**COMMIT:** Hasta, Op. Dr. Damla Arslan'a 30 günlük "Muayene ve tanılar" izni verir. Yeni izin
listenin başında "Geçerli" olarak görünür.

![İzin reddedildi (ROLLBACK)](../screenshots/ipek-05-hasta-izin-rollback.png)

**ROLLBACK:** Hasta, kendisine zaten **Tüm kayıtlar** izni verdiği Uzm. Dr. Selin Ateş'e bir de
**Tahlil sonuçları** izni vermeye çalışır. 4. adım, yeni kapsamı içeren geçerli bir izin bulur ve
işlem geri alınır; tabloya yeni satır eklenmez. Konsol çıktısı:

```
BEGIN    [İzin verme (TX4)]
COMMIT   [İzin verme (TX4)]
BEGIN    [İzin verme (TX4)]
ROLLBACK [İzin verme (TX4)] sebep: Bu doktora bu kayıtları kapsayan geçerli bir izniniz zaten var (Tüm kayıtlar, bitiş: 2027-02-21).
BEGIN    [İzin geri alma]
COMMIT   [İzin geri alma]
```

![İzin geri alındı](../screenshots/ipek-06-hasta-izin-geri-al.png)

**Geri alma:** İzin satırı silinmez; `expires_at` geri alma anına çekilir
(`UPDATE DataShare SET expires_at = LOCALTIMESTAMP WHERE share_id = ? AND patient_id = ? AND <geçerli>`).
Böylece "hangi doktor, hangi kayıtlarımı, ne zaman ve ne kadar süre gördü?" geçmişi korunur.
Ekranda geri alınan izin "Sona erdi" olarak listenin altına iner. `patient_id = ?` koşulu, bir
hastanın başka bir hastanın iznini geri almasını önler. Hiç satır güncellenmezse işlem ROLLBACK
ile biter.

## 6.x.3 Doktor: Hasta Kayıtları (izin kapsamına göre görünüm)

![Hasta Kayıtları](../screenshots/ipek-07-doktor-hasta-kayitlari.png)

Doktor yalnızca kendisine **şu an geçerli** bir izin vermiş hastaları görür. Liste
`v_data_share_detail` üzerinden `WHERE doctor_id = ? AND is_active` ile okunur. Bir hastanın
birden fazla kapsamda izni olabileceği için kapsamlar `string_agg` ile tek satırda birleştirilir.

![Hasta ayrıntısı: Tüm kayıtlar izni](../screenshots/ipek-08-doktor-hasta-ayrinti.png)

Hasta ayrıntısı açılırken önce doktorun bu hastadan aldığı geçerli izinlerin kapsamları okunur.
Geçerli izin yoksa sayfa açılmaz ve doktor listeye geri yönlendirilir. Doktor URL'ye başka bir
hastanın numarasını yazsa da kayıtları göremez. Kapsama göre üç bölümün her biri ayrı ayrı
açılır: `TUMU` hepsini, `MUAYENE` muayene ve tanıları, `RECETE` reçeteleri, `TAHLIL` tahlil
sonuçlarını açar. Yukarıdaki doktorun (Uzm. Dr. Selin Ateş) **Tüm kayıtlar** izni olduğu için üç
bölüm de doludur. Görünen kayıtlar yalnızca bu doktorun yazdıkları değildir; hastanın farklı
kurum ve doktorlardaki geçmişinin tamamıdır. Veri paylaşımının amacı da budur.

![Hasta ayrıntısı: yalnızca Tahlil izni](../screenshots/ipek-08b-doktor-hasta-ayrinti-tahlil-izni.png)

Aynı hasta, kendisine yalnızca **Tahlil sonuçları** izni verilmiş Uzm. Dr. Serkan Kara ile
açıldığında muayene ve reçete bölümlerinde "Bu hasta … sizinle paylaşmadı" mesajı çıkar, yalnızca
tahlil tablosu dolar. Kapsam denetimi bu ekranda yalnızca bölümleri gizlemekle kalmaz; izin
verilmeyen bölümün sorgusu hiç çalıştırılmaz.

Aynı kural veritabanı katmanında da tanımlıdır (Bölüm 5.x Roller): `doctor_role` ile
bağlanıldığında RLS politikaları, doktorun görebileceği muayeneleri kapsamla birlikte
`doctor_visible_visits('TAHLIL')` gibi bir fonksiyonla hesaplar. View'lar `security_invoker`
olduğu için bu politikalar view üzerinden okurken de uygulanır.

## 6.x.4 Doktor: Tahlil Sonucu Girme

![Tahlil ekranı](../screenshots/ipek-09-doktor-tahlil.png)

Sol tarafta doktorun son 30 muayenesi ve her muayeneye girilmiş sonuç sayısı listelenir. Bir
muayene seçildiğinde sağ tarafta o muayenenin sonuçları (`v_lab_result_detail WHERE visit_id = ?`,
`idx_labresult_visit` indeksiyle) ve sonuç girme formu açılır. Tahlil listesinde her tahlilin
birimi ve referans aralığı da yazar.

![Sonuç girildi](../screenshots/ipek-10-doktor-tahlil-sonuc-girme.png)

Sonuç girme bir transaction içinde iki adımdır: önce muayenenin bu doktora ait olduğu denetlenir
(`SELECT 1 FROM Visit WHERE visit_id = ? AND doctor_id = ?`; başka doktorun muayenesine sonuç
girilemez), sonra `INSERT INTO LabResult ... RETURNING (...)` çalışır. `RETURNING` ifadesi
sonucun referans aralığına göre durumunu aynı sorguda hesaplar ve doktora hemen gösterir:
ekranda 9,8 g/dL hemoglobin için "Sonuç kaydedildi. Dikkat: referans aralığının ALTINDA."
mesajı ve kırmızı "↓ Düşük" satırı görünür. Değer virgüllü ya da noktalı girilebilir; sayı
olmayan, negatif ya da çok büyük değerler kayıttan önce reddedilir ve transaction ROLLBACK
ile biter.

## 6.x.5 Yönetici: Kurum ve Poliklinik Yönetimi

![Kurum ve Poliklinik Yönetimi](../screenshots/ipek-11-admin-kurum-poliklinik.png)

Yönetici kurum (hastane, ASM) ve poliklinik ekler, düzenler, siler ve kurumlara poliklinik
bağlar (`InstitutionDepartment`, M:N). Listede her kurumun poliklinik ve doktor sayısı görünür.
Silme kuralları veritabanındadır: doktoru ya da muayene kaydı olan kurum veya poliklinik
silinemez (`Doctor (institution_id, department_id) → InstitutionDepartment` ve
`Visit.institution_id` yabancı anahtarları). Uygulama silmeden önce sayarak anlaşılır bir mesaj
verir; asıl güvence yine yabancı anahtardır. **Kurum silme**, önce kurumun poliklinik
eşleşmelerini, sonra kurumu silen iki `DELETE` komutunu tek transaction'da çalıştırır. Sayım ile
silme arasında kuruma bağlı yeni bir kayıt eklenirse ikinci `DELETE` yabancı anahtar hatası verir
ve ROLLBACK ile ilk `DELETE` de geri alınır: kurum yarım silinmiş kalmaz.

## 6.x.6 Yönetici: Raporlar

![Rapor Q1](../screenshots/ipek-12-admin-rapor-q1.png)
![Rapor Q2](../screenshots/ipek-13-admin-rapor-q2.png)
![Rapor Q3](../screenshots/ipek-14-admin-rapor-q3.png)
![Rapor Q4](../screenshots/ipek-15-admin-rapor-q4.png)
![Rapor Q5](../screenshots/ipek-16-admin-rapor-q5.png)

Raporlar ekranı beş analitik sorguyu (Bölüm 5.x Analitik Sorgular) sekmeler hâlinde çalıştırır.
Sorgular Java koduna kopyalanmaz: `db/queries/q*.sql` dosyaları okunup olduğu gibi çalıştırılır.
Böylece raporda, psql'de ve ekranda aynı sorgu metni kullanılır. Her sekmede sorgunun başlığı,
açıklaması, satır sayısı, çalışma süresi (ör. Q4: 100 satır, 451 ms) ve **SQL'i göster** ile
sorgu metni bulunur. Ekranda en fazla 500 satır gösterilir.

Güvenlik: Çalıştırılacak dosya kullanıcıdan gelen bir yol değildir. URL'deki `q` değeri yalnızca
klasördeki dosyaların listesinde **adıyla** aranır; listede yoksa "Böyle bir sorgu yok" hatası
verilir. Bu yüzden `../` gibi bir yolla başka bir dosya okutulamaz (path traversal yok). Sorgular
repodaki sabit `SELECT` dosyalarıdır, kullanıcı girdisi içermez. Uzun süren bir sorgu ekranı
kilitlemesin diye 120 saniyelik zaman aşımı konmuştur.
