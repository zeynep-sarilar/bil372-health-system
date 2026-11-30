# 6.x Uygulama: Randevu Ekranları

> Yazan: Zeynep Sarılar. Bölüm numarası rapor birleştirilirken kesinleşecek.
> Ekran görüntüleri tam ölçekli veriyle ve demo hesaplarıyla alınmıştır
> (`hasta@demo.test`, `doktor@demo.test`, `admin@demo.test`, şifre `Parola123`).

![Giriş ekranı](../screenshots/ortak-00-giris.png)

*Giriş ekranı ortaktır; rapor birleştirilirken Bölüm 6'nın girişine taşınabilir.* Kullanıcı
e-posta ya da TC kimlik numarası ve şifresiyle girer; menü, `Person.role` değerine göre
(HASTA, DOKTOR, ADMIN) değişir.

Bu modülün ekranları `app/src/main/java/.../appointment/` (hasta ve doktor) ve
`.../admin/ScheduleController.java` (yönetici) dosyalarındadır. Tüm sorgular
`PreparedStatement` ile parametrelidir. Hasta yalnızca kendi randevularını, doktor yalnızca
kendi takvimini görür: `patient_id` ya da `doctor_id` her sorguda oturumdaki kullanıcıdan
alınır, URL'den gelen değere güvenilmez. Çok tablolu yazma işlemleri `Tx` yardımcısıyla açıkça
`BEGIN / COMMIT / ROLLBACK` olarak yönetilir ve konsola işlem adıyla yazılır (ayrıntı:
Bölüm 5.x Transaction Yönetimi).

| Rol | Menü | Adres | Kullanılan nesneler |
|---|---|---|---|
| Hasta | Randevu Al (**TX1**) | `/patient/appointments/new` | `v_available_slots`, `DoctorSchedule`, `Appointment`, `uq_appointment_active_slot` |
| Hasta | Randevularım, iptal (**TX2**) | `/patient/appointments` | `v_appointment_detail`, `idx_appointment_patient_status` |
| Doktor | Günlük Randevular, gelmedi işaretleme | `/doctor/appointments` | `v_doctor_schedule`, `Appointment` |
| Yönetici | Takvim Yönetimi (slot açma/kapatma) | `/admin/schedules` | `v_doctor_schedule`, `DoctorSchedule`, `UNIQUE (doctor_id, slot_start)` |

## 6.x.1 Hasta: Randevu Al (TX1)

![Randevu Al](../screenshots/zeynep-01-hasta-randevu-al.png)

Hasta önce ili, sonra poliklinik seçer; doktor seçimi isteğe bağlıdır. Poliklinik listesi yalnızca
o ilde hizmet veren poliklinikleri (`InstitutionDepartment`) gösterir. Boş saatler
`v_available_slots` view'ından gelir: bu view boş (`is_available`) ve gelecekteki slotları doktor,
poliklinik ve kurum bilgisiyle birleştirir. Liste en yakın saatten başlar ve 50 satırla
sınırlıdır.

**Randevu al**'a basıldığında tek bir transaction çalışır:

```
BEGIN
  SELECT slot_id, slot_start, is_available
    FROM DoctorSchedule WHERE slot_id = ? FOR UPDATE   -- slot kilitlenir
  (slot boş ve gelecekte mi? değilse ROLLBACK)
  UPDATE DoctorSchedule SET is_available = false
  INSERT INTO Appointment (patient_id, slot_id, status, created_at) VALUES (?, ?, 'ALINDI', ...)
COMMIT
```

![Randevu alındı](../screenshots/zeynep-02-hasta-randevu-commit.png)

Başarılı kayıtta hasta Randevularım sayfasına yönlendirilir ve işlemin COMMIT edildiği
gösterilir.

![Aynı slot iki sekmede: ROLLBACK](../screenshots/zeynep-03-hasta-randevu-rollback.png)

**ROLLBACK örneği.** Aynı slot iki tarayıcı sekmesinde açıkken birinci sekmede randevu alınır,
ikinci sekmede sayfa yenilenmeden aynı slota basılır. İkinci istek kilidi aldığında slotu dolu
görür; transaction geri alınır ve "Bu saat az önce başka bir hasta tarafından alındı" mesajı
gösterilir. Kilit view üzerinden değil doğrudan `DoctorSchedule` satırında alınır; view
üzerinden alınsaydı JOIN'deki doktor ve kurum satırları da gereksiz yere kilitlenirdi.

Kod bir hata yapsa bile şemadaki partial unique index (`uq_appointment_active_slot`: slot başına
en fazla bir aktif, yani IPTAL olmayan randevu) ikinci randevuyu engeller.

### Eşzamanlılık demosu

![TX1 eşzamanlılık demosu](../screenshots/zeynep-06-tx1-eszamanlilik.png)

`app/demo/tx1_concurrency.py`, beş farklı hastanın aynı boş slota **aynı anda** randevu almasını
dener. Üstteki çıktıda yalnızca bir hasta COMMIT eder, diğer dördü ROLLBACK olur; betik
sonucu veritabanından doğrular ("slottaki aktif randevu = 1") ve ardından oluşan randevuyu
TX2 ile iptal ederek veritabanını eski hâline getirir. Alttaki uygulama günlüğünde beş
transaction'ın aynı milisaniyede BEGIN yaptığı, `FOR UPDATE` kilidini ilk alan iş parçacığının
COMMIT ettiği, diğerlerinin kilidi bekleyip slotu dolu gördüğü için ROLLBACK yaptığı görülür.
Demoda bu çıktı, READ COMMITTED yalıtım düzeyinde "oku–kontrol et–yaz" yarışının
`SELECT ... FOR UPDATE` ile nasıl önlendiğini gösterir.

## 6.x.2 Hasta: Randevularım ve iptal (TX2)

![Randevularım: gelecek randevular](../screenshots/zeynep-04b-hasta-randevularim-gelecek.png)

![Randevularım: geçmiş ve iptal edilen randevular](../screenshots/zeynep-04-hasta-randevularim.png)

Sayfa iki tablodan oluşur: **gelecek randevular** (durumu ALINDI ve saati gelmemiş) ve **geçmiş
ve iptal edilen randevular** (TAMAMLANDI, GELMEDI, IPTAL). İkisi de `v_appointment_detail`
view'ından `WHERE patient_id = ?` ile okunur; `idx_appointment_patient_status
(patient_id, status)` indeksi hastanın randevularına doğrudan erişim sağlar. İptal edilen
randevuda iptal tarihi de gösterilir.

> Not: Sentetik veride hastalara ikamet ili atanmadığından randevular ilden bağımsız dağılır;
> demo hastasının randevuları bu yüzden birçok ile yayılır (bkz. Bölüm 5.x Veri Yükleme).

Yalnızca gelecekteki ALINDI randevularda **İptal et** butonu bulunur. İptal tek transaction'dır:

```
BEGIN
  SELECT a.status, a.slot_id, s.slot_start
    FROM Appointment a JOIN DoctorSchedule s ON s.slot_id = a.slot_id
   WHERE a.appointment_id = ? AND a.patient_id = ?
     FOR UPDATE OF a, s                        -- randevu ve slot kilitlenir
  (bu hastanın mı, ALINDI mı, saati gelmemiş mi? değilse ROLLBACK)
  UPDATE Appointment SET status = 'IPTAL', cancelled_at = now
  UPDATE DoctorSchedule SET is_available = true   -- slot yeniden alınabilir
COMMIT
```

![İptal edildi](../screenshots/zeynep-05-hasta-iptal-commit.png)

`WHERE ... AND a.patient_id = ?` koşulu, hastanın URL'deki randevu numarasını değiştirerek
başkasının randevusunu iptal etmesini engeller. İptal edilen randevu silinmez; durum IPTAL
olur ve geçmişte kalır. Partial unique index IPTAL'i hariç tuttuğu için aynı slot başka bir
hasta tarafından yeniden alınabilir.

## 6.x.3 Doktor: Günlük Randevular

![Geçmiş bir gün](../screenshots/zeynep-07-doktor-gunluk-gecmis.png)

Doktor bir gün seçer ve o günün **tüm** slotlarını görür; boş slotlar da listelenir. Veri
`v_doctor_schedule` view'ından gelir: her slot, varsa aktif randevusu ve hastasıyla birlikte.
Üstte günün özeti (slot, boş, bekleyen, tamamlanan, gelmeyen sayıları) bulunur. Tamamlanan
randevularda muayene kaydına bağlantı vardır. İptal edilen randevu slotu boşalttığı için o
saat "Boş (geçti)" olarak görünür.

![Gelecek bir gün](../screenshots/zeynep-08-doktor-gunluk-gelecek.png)

Gelecek günlerde randevular "Bekleniyor" olarak listelenir. Bugün ve geçmiş günlerde bekleyen
randevu için **Muayene aç** bağlantısı çıkar; muayene açma (randevuyu TAMAMLANDI yapan işlem)
Muayene modülündedir (Bölüm 6.x Muayene, Tanı ve Reçete).

![Gelmedi işaretleme](../screenshots/zeynep-09-doktor-gelmedi-commit.png)

Saati geçmiş ve hâlâ ALINDI durumundaki randevu için **Gelmedi** butonu çıkar:

```
BEGIN
  SELECT a.status, s.slot_start, ...
    FROM Appointment a JOIN DoctorSchedule s ON s.slot_id = a.slot_id JOIN Person p ...
   WHERE a.appointment_id = ? AND s.doctor_id = ?
     FOR UPDATE OF a                           -- randevu kilitlenir
  (bu doktorun mu, ALINDI mı, saati geçmiş mi? değilse ROLLBACK)
  UPDATE Appointment SET status = 'GELMEDI'
COMMIT
```

Kilit, aynı randevunun aynı anda hem muayeneye açılmasını hem GELMEDI işaretlenmesini önler
(Muayene modülü de randevuyu `FOR UPDATE` ile kilitler). Slot dolu kalır: GELMEDI aktif bir
durumdur. Bu işaretlemeler, "gelmeme oranı %20'yi geçen poliklinikler" analitik sorgusunun
(`db/queries/q2_high_no_show_departments.sql`) veri kaynağıdır.

## 6.x.4 Yönetici: Takvim Yönetimi

![Takvim Yönetimi: bir doktorun günü](../screenshots/zeynep-10-admin-takvim-gun.png)

Yönetici bir doktor ve gün seçer; o günün slotları hasta adları ve durumlarıyla listelenir
(`v_doctor_schedule`). Doktor listesi kuruma göre gruplanmıştır.

### Slot açma

Yönetici tarih aralığı ve saat aralığı girer; aralıktaki her iş günü 15 dakikalık slotlara
bölünür. Slotlar **tek bir `INSERT ... SELECT` ifadesiyle**, kümesel olarak eklenir; satır satır
INSERT yapılmaz:

```
BEGIN
  SELECT ... FROM Doctor WHERE person_id = ?         -- doktor var mı?
  WITH cand AS (                                     -- aday slotlar
         SELECT t AS slot_start
           FROM generate_series(başlangıç, bitiş, '1 day') AS g(d)
          CROSS JOIN LATERAL generate_series(gün + saat1, gün + saat2 - 15 dk, '15 min') AS t
          WHERE EXTRACT(ISODOW FROM g.d) < 6          -- hafta sonu hariç
            AND t > LOCALTIMESTAMP),                  -- geçmiş saatler hariç
       ins AS (
         INSERT INTO DoctorSchedule (doctor_id, slot_start, slot_end)
         SELECT ?, slot_start, slot_start + 15 dk FROM cand
         ON CONFLICT (doctor_id, slot_start) DO NOTHING
         RETURNING 1)
  SELECT count(cand), count(ins)                     -- "N açıldı, M zaten vardı"
COMMIT
```

![Slot açıldı](../screenshots/zeynep-11-admin-slot-ac-commit.png)

![Aynı aralık tekrar: var olan slotlar atlandı](../screenshots/zeynep-12-admin-slot-ac-tekrar.png)

Var olan slotlarla çakışma `UNIQUE (doctor_id, slot_start)` kısıtına dayanır:
`ON CONFLICT DO NOTHING` çakışan slotu atlar, gerisini ekler. Aynı aralık ikinci kez açıldığında
"0 slot açıldı, 12 slot zaten vardı (atlandı)" mesajı çıkar. Alternatif olarak çakışmada
işlemin tamamı geri alınabilirdi; bu, yöneticiyi her seferinde aralığı elle daraltmaya
zorlayacağı için seçilmedi. Aynı anda iki yönetici aynı aralığı açsa bile UNIQUE kısıtı sayesinde
çift slot oluşmaz.

![Hafta sonu: ROLLBACK](../screenshots/zeynep-13-admin-slot-ac-rollback.png)

Seçilen aralıkta hiç aday slot yoksa (yalnızca hafta sonu ya da geçmiş saatler) işlem geri
alınır. Geçmiş tarih, 15 dakikanın katı olmayan saat, 07:00–20:00 dışı saat ve 62 günden uzun
aralık da aynı şekilde reddedilir.

### Slot kapatma

![Slot kapatıldı](../screenshots/zeynep-14-admin-slot-kapat-commit.png)

Yalnızca **gelecekteki ve hiç randevu kaydı olmayan** slot kapatılabilir (silinir):

```
BEGIN
  SELECT doctor_id, slot_start FROM DoctorSchedule WHERE slot_id = ? FOR UPDATE   -- slot kilitlenir
  (gelecekte mi? aktif ya da iptal edilmiş randevusu var mı? varsa ROLLBACK)
  DELETE FROM DoctorSchedule WHERE slot_id = ?
COMMIT
```

Kilit, randevu alma (TX1) ile yarışı önler; TX1 de aynı satırı `FOR UPDATE` ile kilitler. Önce
hasta kilidi alırsa silme bekler, sonra randevuyu görür ve reddeder; önce silme kilidi alırsa
hastanın işlemi slotu bulamaz.

![İptal geçmişi olan slot silinemez](../screenshots/zeynep-15-admin-iptal-gecmisi.png)

İptal edilmiş bir randevusu olan slotta **Kapat** butonu yerine "İptal geçmişi var" yazar.
`Appointment.slot_id` yabancı anahtarı `ON DELETE RESTRICT` ile tanımlıdır: randevu geçmişi
korunduğu için bu slot silinemez. Dolu slotlarda da Kapat butonu gösterilmez; önce hastanın
randevusunun iptal edilmesi gerekir. Arayüz butonu gizlese de aynı denetimler sunucu tarafında
transaction içinde tekrar yapılır; doğrudan gönderilen bir istek de ROLLBACK ile reddedilir.
