# 6.x Uygulama: Muayene, Tanı ve Reçete Ekranları

> Yazan: Delfin Kütükcü. Bölüm numarası rapor birleştirilirken kesinleşecek.
> Ekran görüntüleri tam ölçekli veriyle (`--scale full`) ve demo hesaplarıyla alınmıştır
> (`doktor@demo.test`, `hasta@demo.test`, şifre `Parola123`).

Bu modülün ekranları `app/src/main/java/.../visit/` paketindedir. Tüm sorgular
`PreparedStatement` ile parametrelidir. Doktor yalnızca kendi muayenelerini, hasta yalnızca
kendi kayıtlarını görür: her sorguda `doctor_id` ya da `patient_id` oturumdaki kullanıcıdan
alınır, URL'den gelen değere güvenilmez. Çok tablolu yazma işlemleri `Tx` yardımcısıyla açıkça
`BEGIN / COMMIT / ROLLBACK` olarak yönetilir ve konsola işlem adıyla birlikte yazılır.

| Rol | Menü | Adres | Kullanılan nesneler |
|---|---|---|---|
| Doktor | Muayene Kaydı | `/doctor/visits` | `DoctorSchedule`, `Appointment`, `v_visit_history`, `idx_visit_doctor_date` |
| Doktor | Muayene ayrıntısı / tanı ekleme | `/doctor/visits/{id}` | `Visit`, `Diagnosis`, `IcdCode` |
| Doktor | Reçete Yaz (**TX3**) | `/doctor/prescriptions/new` | `Prescription`, `PrescriptionItem`, `Medicine` |
| Hasta | Muayene Geçmişi | `/patient/visits` | `v_visit_history` |
| Hasta | Reçetelerim | `/patient/prescriptions` | `v_prescription_detail`, `idx_prescription_visit` |

## 6.x.1 Doktor: Muayene Kaydı

![Muayene Kaydı](../screenshots/delfin-01-doktor-muayene-kaydi.png)

Doktor bir gün seçer ve o günün randevularını görür. `ALINDI` durumundaki randevu için
**Muayeneyi başlat**, tamamlanmış randevu için **Muayene kaydı** bağlantısı çıkar. Altta
doktorun son muayeneleri, tanı adları ve reçete sayısıyla listelenir. Bu liste
`idx_visit_doctor_date (doctor_id, visit_date DESC)` indeksinden okunur.

![Muayene açma](../screenshots/delfin-02-doktor-muayene-ac.png)

Muayene formunda şikâyet, not ve en fazla üç tanı girilir. ICD kodu alanı `IcdCode`
kataloğundan öneri listesiyle doldurulur; doktorun en sık kullandığı kodlar başta gelir.
Kaydet'e basıldığında tek bir transaction çalışır:

```
BEGIN
  SELECT ... FROM Appointment ... WHERE appointment_id = ? FOR UPDATE OF a   -- randevu kilitlenir
  INSERT INTO Visit ...
  INSERT INTO Diagnosis ... (her tanı)
  UPDATE Appointment SET status = 'TAMAMLANDI'
COMMIT   -- herhangi bir adım hata verirse ROLLBACK
```

`FOR UPDATE` sayesinde aynı randevu için iki sekmeden aynı anda muayene açılamaz; ikinci
istek ilkinin bitmesini bekler, sonra randevuyu artık `ALINDI` olmadığı için reddeder.
Katalogda olmayan bir ICD kodu (`23503`, yabancı anahtar) ya da aynı kodun iki kez girilmesi
(`23505`, `UNIQUE (visit_id, icd_code)`) kullanıcıya Türkçe bir mesajla gösterilir ve
muayenenin tamamı geri alınır: randevu `ALINDI` olarak kalır.

![Muayene ayrıntısı](../screenshots/delfin-03-doktor-muayene-ayrinti.png)

Muayene ayrıntısında tanılar ICD kodu, katalogdaki adı ve doktorun notuyla gösterilir.
Buradan sonradan tanı eklenebilir ve **Reçete yaz** ekranına geçilir.

## 6.x.2 Doktor: Reçete Yaz (TX3)

![Reçete yaz](../screenshots/delfin-05-doktor-recete-yaz.png)

Reçete bir muayeneye bağlı yazılır. Formda en fazla beş ilaç satırı vardır; her satırda ilaç,
doz, kullanım sıklığı ve süre seçilir. Kaydet'e basıldığında reçete ve tüm kalemleri tek
transaction'da yazılır:

```
BEGIN
  SELECT doctor_id FROM Visit WHERE visit_id = ? FOR SHARE   -- muayene var mı, bu doktorun mu
  SELECT nextval(...)                                        -- reçete numarası için id
  INSERT INTO Prescription ...
  INSERT INTO PrescriptionItem ... (executeBatch, tek gidiş-dönüş)
COMMIT   -- ertelenmiş "boş reçete olmaz" denetimi burada çalışır
```

![Reçete kaydedildi](../screenshots/delfin-06-doktor-recete-commit.png)

Başarılı kayıtta reçete numarası (`ER<yıl>-<7 hane>`) gösterilir ve muayene ayrıntısına
dönülür.

![Reçete ROLLBACK](../screenshots/delfin-04-doktor-recete-rollback.png)

Demoda ROLLBACK iki yolla gösterilir. Bu iki durum bilerek Java'da önceden denetlenmez,
kuralı veritabanı uygular:

1. **Aynı ilacı iki satırda seçmek:** `PrescriptionItem` birincil anahtarı
   (`prescription_id, medicine_id`) ihlal edilir. `Prescription` satırı daha önce eklenmiş
   olsa da geri alınır; veritabanında yarım reçete kalmaz.
2. **Hiç ilaç seçmeden kaydetmek:** `trg_prescription_not_empty` ertelenmiş (deferred)
   constraint trigger'dır; COMMIT anında reçetenin kalemsiz olduğunu görür ve hata verir.

Her iki durumda konsolda `ROLLBACK [Reçete yazma (TX3)]` satırı görünür ve
`SELECT count(*) FROM Prescription` değişmez.

## 6.x.3 Hasta: Muayene Geçmişi ve Reçetelerim

![Muayene geçmişi](../screenshots/delfin-07-hasta-muayene-gecmisi.png)

Hasta tüm muayenelerini tarih, doktor, poliklinik, kurum, tanılar ve reçete sayısıyla görür.
Liste sayfalıdır. Sorgu `v_visit_history` view'ından okunur; view `security_invoker` olduğu
için hasta rolüyle bağlanıldığında satır düzeyi güvenlik (RLS) kuralları da uygulanır.

![Reçetelerim](../screenshots/delfin-08-hasta-recetelerim.png)

Reçetelerim ekranı her reçeteyi ilaçları, dozu, sıklığı ve kullanım süresiyle listeler.
**Yalnızca kullanımdakiler** filtresi, en az bir ilacının kullanım süresi henüz bitmemiş
(yazılma tarihi + süre ≥ bugün) reçeteleri gösterir; bu ilaçlar "kullanımda" etiketiyle işaretlenir. Veri `v_prescription_detail` view'ından gelir; reçeteler
`idx_prescription_visit` indeksiyle muayeneye bağlanır.
