# 2. Gereksinim Analizi

> Yazan: Zeynep Sarılar. Köşeli parantez içindeki numaralar Bölüm 8 Referanslar'daki
> kaynaklardır.

Proje rehberi gereksinim analizinde üç başlık ister: seçilen miniworld, varsa mevcut sistemin
özellikleri ve ihtiyacın belirlenmesi. Bu bölüm bu sırayı izler. İhtiyaçlar, tasarımdaki
karşılıklarıyla (tablo, kısıt, trigger, transaction) birlikte verilmiştir; böylece her gereksinimin
nerede karşılandığı izlenebilir.

## 2.1 Miniworld

Miniworld, kamu sağlık kurumlarında poliklinik randevusu alıp muayene olan hastalar, onları muayene
eden doktorlar ve sistemi yöneten yöneticilerden oluşur. Gerçek dünyadaki kurallar aşağıda
numaralanmıştır. 2.3'teki gereksinimler bu kurallara atıf yapar.

**Kişiler ve kurumlar**

- **K1.** Sistemdeki her kişinin TC kimlik numarası, adı, iletişim bilgileri ve şifresi vardır. Her
  kişi tam olarak bir rolde bulunur: hasta, doktor ya da yönetici. Rolüne göre ek bilgileri vardır:
  hastanın kan grubu ve aile hekimi, doktorun diploma numarası ve unvanı, yöneticinin yetki düzeyi.
- **K2.** Kurumlar (hastane, aile sağlığı merkezi) bir il ve ilçede bulunur. Her kurumda birden çok
  poliklinik (branş) vardır, bir poliklinik de birçok kurumda bulunur.
- **K3.** Bir doktor tek bir kurumda ve **o kurumda bulunan** tek bir poliklinikte çalışır.
- **K4.** Hastanın bir aile hekimi olabilir. Aile hekimi ayrılırsa hasta kaydı silinmez, yalnızca aile
  hekimi bilgisi boşalır.

**Randevu**

- **K5.** Doktorun çalışma takvimi 15 dakikalık slotlardan oluşur. Aynı doktorun aynı saatte iki
  slotu olamaz. Slotları yönetici açar ve kapatır.
- **K6.** Hasta il, poliklinik ve isteğe bağlı olarak doktor seçerek boş ve gelecekteki bir slottan
  randevu alır. **Bir slotta aynı anda en fazla bir aktif randevu** bulunabilir.
- **K7.** Randevunun yaşam döngüsü:

  ```
                ┌──► IPTAL       (hasta, randevu saatinden önce iptal eder; slot yeniden açılır)
  ALINDI ───────┼──► GELMEDI     (saat geçti, hasta gelmedi; doktor işaretler)
                └──► TAMAMLANDI  (doktor muayeneyi açar)
  ```

  İptal edilen randevu silinmez, iptal tarihiyle saklanır. İptal edilen slot başka bir hastaya
  verilebilir.
- **K8.** Randevusu, iptal edilmiş olsa bile, bulunan bir slot silinemez. Randevu geçmişi korunur.

**Muayene, tanı, reçete, tahlil**

- **K9.** Her muayene bir randevudan doğar; randevusuz muayene yoktur. Bir randevudan en fazla bir
  muayene açılır. İptal edilmiş ya da hastanın gelmediği randevuya muayene açılamaz.
- **K10.** Muayenede şikâyet ve not yazılır, bir ya da daha fazla tanı (ICD-10 kodu) konur. Aynı
  muayenede aynı tanı iki kez girilmez. Tanı kodları bir katalogdan seçilir.
- **K11.** Doktor muayeneye bağlı reçete yazar. Reçetenin benzersiz bir numarası vardır ve en az bir
  ilaç içerir. Her ilaç kaleminde doz, kullanım sıklığı ve gün sayısı bulunur. Reçete muayeneden
  önceki bir tarihte düzenlenemez. Reçete yasal belge olduğu için muayene silinirken reçete
  kendiliğinden silinmez.
- **K12.** Muayenede istenen tahlillerin sonuçları kaydedilir. Her tahlil türünün birimi ve referans
  aralığı vardır. Sonuç bu aralığın dışında kalabilir ve bu durumun fark edilmesi gerekir.

**Veri paylaşımı**

- **K13.** Doktor kendi muayene ettiği hastaların kayıtlarını görür. Başka bir hastanın kayıtlarını
  ancak hasta izin verirse görebilir.
- **K14.** Hasta izni belirli bir doktora, belirli bir kapsamda (tümü, muayene, reçete ya da tahlil)
  ve bitiş tarihiyle verir. İzni istediği zaman geri alabilir. Süresi dolan izin geçersizdir.

## 2.2 Mevcut sistemler

### MHRS

MHRS, Sağlık Bakanlığı'nın kamu hastaneleri ve aile hekimlikleri için merkezi poliklinik randevu
sistemidir. 2010'da pilot olarak başlamış, 2012'den bu yana tüm illerde kullanılmaktadır [1].
Bakanlığın Mart 2025 açıklamasına göre sistem üzerinden 2,17 milyarı aşkın randevu verilmiştir.
Kanallara göre dağılım şöyledir [1]:

| Kanal | Randevu sayısı (2010 – Mart 2025) |
|---|---|
| ALO 182 çağrı merkezi | ≈ 901 milyon |
| Mobil uygulama | ≈ 570 milyon |
| Web sitesi | ≈ 250 milyon |
| Diğer (hastane, aile hekimliği, e-Nabız vb.) | ≈ 448 milyon |

Hasta randevusunu, randevu tarihinden önce iptal edebilir [2]. Randevuya gelmeme önemli bir sorundur:
Ekim 2022'de alınan yaklaşık 13,6 milyon randevunun yaklaşık 2,87 milyonunda hasta muayeneye
gelmemiştir. Gelmeme oranı hastaneden hastaneye ve branştan branşa değişmektedir [3].

### e-Nabız

e-Nabız, Sağlık Bakanlığı'nın kişisel sağlık kaydı sistemidir. Kullanım kılavuzunda [2] şu
özellikler anlatılır:

- **Hastane ziyaretleri:** Hasta geçmiş ziyaretlerini görür. Bir ziyaretin ayrıntısında o ziyarete
  ait tanılara, tetkiklere, raporlara, reçetelere ve işlemlere ulaşır.
- **Hastalıklarım, Reçetelerim:** Tanılar tarih, klinik ve hekim bazında listelenir. Reçeteler tarih
  sırasıyla, ilaç ve kullanım bilgileriyle görüntülenir.
- **Tahlillerim:** Sonuçlar tarih ve referans değerleriyle listelenir. Referans aralığı dışındaki
  sonuçlar renklendirilir ve ayrı bir "Referans Dışı" görünümünde toplanır.
- **Paylaşım ve gizlilik:** Kayıt sırasında "Güvenlik Ayarları" ekranında sağlık verilerinin
  kimlerle paylaşılacağı seçilir. Her hastane ziyareti için ayrı paylaşım seçenekleri vardır.
  Kılavuz, kayıtların hekimlerce "bizzat sizin verdiğiniz, süresi ve sınırı belirlenmiş yetki
  çerçevesinde" değerlendirilebildiğini belirtir.
- **Randevularım:** MHRS entegrasyonu sayesinde e-Nabız üzerinden randevu alınabilir, randevu
  ayrıntıları görülebilir ve randevu tarihinden önce iptal edilebilir.

### Bu projenin mevcut sistemlerle ilişkisi

Proje, iki sistemin vatandaşa dönük temel işlevlerini **tek bir veri modelinde** birleştirir.
Kapsam, ders projesinin hedeflerine (veritabanı tasarımı, bütünlük, transaction, güvenlik,
performans) göre daraltılmıştır.

| İşlev | MHRS | e-Nabız | Bu proje |
|---|---|---|---|
| Poliklinik/doktor seçerek randevu alma | ✓ | ✓ (MHRS üzerinden) | ✓ Randevu Al (TX1) |
| Randevu iptali | ✓ | ✓ | ✓ Randevularım (TX2) |
| Gelmeme takibi | Bakanlık istatistiği [3] | — | ✓ GELMEDI durumu, Q2 sorgusu |
| Doktor takvimi (slot) yönetimi | Kurum tarafında | — | ✓ Takvim Yönetimi |
| Muayene, tanı, reçete görüntüleme | — | ✓ | ✓ Muayene Geçmişi, Reçetelerim |
| Muayene kaydı ve reçete yazma | — | Kurum sistemlerinden gelir | ✓ Doktor ekranları (TX3) |
| Tahlil sonuçları, referans dışı işaretleme | — | ✓ | ✓ Tahlil Sonuçlarım, Q4 sorgusu |
| Hekimle süreli ve kapsamlı veri paylaşımı | — | ✓ | ✓ Paylaşım İzinleri (TX4) |
| Randevu → muayene bağının veride tutulması | Ayrı sistem | Ayrı sistem | ✓ `Visit.appointment_id` |
| Radyoloji, raporlar, aşı, acil durum notları | — | ✓ | Kapsam dışı |
| ALO 182, e-Devlet ile giriş | ✓ | ✓ | Kapsam dışı |

Mevcut sistemlerde randevu ve sağlık kaydı iki ayrı sistemde tutulur. Bu projede ise aynı
veritabanında, yabancı anahtarlarla birbirine bağlıdır. Böylece "randevuların yüzde kaçı muayeneye
dönüştü", "hangi poliklinikte gelmeme %20'yi geçiyor" ya da "hiç reçete yazmamış doktorlar" gibi
sorular tek bir SQL sorgusuyla cevaplanabilir.

## 2.3 İhtiyaçların belirlenmesi

### 2.3.1 Fonksiyonel gereksinimler (rol bazlı)

Her rol giriş yaptıktan sonra yalnızca kendi menüsünü görür.

| Rol | Gereksinim | Uygulamadaki karşılığı |
|---|---|---|
| Tüm roller | E-posta ya da TC kimlik no ve şifreyle giriş; kişisel bilgileri güncelleme | Giriş, Profil |
| Hasta | İl ve poliklinik seçerek boş slot arama, randevu alma (K6) | Randevu Al (**TX1**) |
| Hasta | Randevularını görme, gelecekteki randevuyu iptal etme (K7) | Randevularım (**TX2**) |
| Hasta | Geçmiş muayeneleri, tanıları ve reçeteleri görme (K10, K11) | Muayene Geçmişi, Reçetelerim |
| Hasta | Tahlil sonuçlarını referans aralığıyla görme (K12) | Tahlil Sonuçlarım |
| Hasta | Doktora süreli ve kapsamlı izin verme, izni geri alma (K14) | Paylaşım İzinleri (**TX4**) |
| Doktor | Günün randevularını görme, gelmeyen hastayı işaretleme (K7) | Günlük Randevular |
| Doktor | Muayene açma, şikâyet, not ve tanı girme (K9, K10) | Muayene Kaydı |
| Doktor | Muayeneye bağlı reçete yazma (K11) | Reçete Yaz (**TX3**) |
| Doktor | Tahlil sonucu girme (K12) | Tahlil |
| Doktor | İzin verilen hastaların kayıtlarını görme (K13) | Hasta Kayıtları |
| Yönetici | Kurum ve poliklinik yönetimi (K2) | Kurum ve Poliklinik Yönetimi |
| Yönetici | Doktor ekleme, kurum ve poliklinikle ilişkilendirme (K3) | Doktor Yönetimi |
| Yönetici | Doktorlar için slot açma ve kapatma (K5, K8) | Takvim Yönetimi |
| Yönetici | Analitik raporlar | Raporlar (Q1–Q5) |

Yönetici raporlarının cevapladığı sorular:

- **Q1:** Her ay, her poliklinikte en çok randevusu olan ilk 3 doktor kim?
- **Q2:** Hangi polikliniklerde gelmeme oranı %20'yi geçiyor?
- **Q3:** Hangi doktorlar hasta muayene ettiği hâlde hiç reçete yazmamış?
- **Q4:** Hangi hastaların tahlil sonuçları tekrar tekrar referans aralığının dışına çıkıyor?
- **Q5:** Son 30 günde hastalardan en çok veri paylaşım izni alan doktorlar kimler?

### 2.3.2 Veri bütünlüğü ve iş kuralı gereksinimleri

Kuralların uygulamada denetlenmesi yetmez. Uygulamadaki bir hata, ya da veritabanına başka yoldan
erişen bir istemci, bu denetimleri atlayabilir. Bu yüzden her kural mümkün olduğunca **veritabanı
düzeyinde** güvenceye alınmıştır:

| Kural | Veritabanındaki karşılığı |
|---|---|
| K1: Her kişi tek bir rolde ve rolüne uygun alt tabloda | `Person.role` CHECK; özelleştirme trigger'ları (disjoint anında, total COMMIT'te ertelenmiş denetim) |
| K3: Doktorun polikliniği kendi kurumunda olmalı | `Doctor (institution_id, department_id)` → `InstitutionDepartment` bileşik yabancı anahtarı |
| K4: Aile hekimi ayrılırsa hasta kaydı kalır | `Patient.family_doctor_id` `ON DELETE SET NULL` |
| K5: Aynı doktorun aynı saatte tek slotu | `DoctorSchedule UNIQUE (doctor_id, slot_start)`, `CHECK (slot_end > slot_start)` |
| K6: Slotta en fazla bir aktif randevu | Partial unique index `uq_appointment_active_slot ... WHERE status <> 'IPTAL'` ve TX1'de `SELECT ... FOR UPDATE` |
| K7: Geçerli durumlar; iptal tarihi yalnızca iptalde | `status` CHECK; `CHECK ((status = 'IPTAL') = (cancelled_at IS NOT NULL))` |
| K8: Randevusu olan slot silinemez | `Appointment.slot_id` `ON DELETE RESTRICT` |
| K9: Her muayene tek bir randevudan; iptal/gelmedi randevuya muayene yok | `Visit.appointment_id NOT NULL UNIQUE`, `ON DELETE RESTRICT`; Visit tutarlılık ve randevu durumu trigger'ları |
| K10: Aynı muayenede aynı tanı tekrar edilmez; kod katalogdan | `UNIQUE (visit_id, icd_code)`; `Diagnosis.icd_code` → `IcdCode` |
| K11: Reçete en az bir ilaç içerir, numarası benzersiz, muayeneden önce olamaz, silinmez | Ertelenmiş "boş reçete olmaz" trigger'ı; `prescription_no UNIQUE`; tarih trigger'ı; `Prescription.visit_id` `ON DELETE RESTRICT`; `duration_days > 0` |
| K12: Referans aralığı tutarlı | `CHECK (ref_min <= ref_max)` |
| K14: İzin kapsamı ve süresi geçerli | `DataShare.scope` CHECK (TUMU, MUAYENE, RECETE, TAHLIL); `CHECK (expires_at > granted_at)` |

### 2.3.3 Fonksiyonel olmayan gereksinimler

- **Tutarlılık ve eşzamanlılık:** Birden fazla tabloyu değiştiren işlemler (randevu alma, iptal,
  reçete yazma, izin verme) tek transaction olarak çalışmalı, bir adım başarısız olursa tamamı geri
  alınmalıdır (BEGIN / COMMIT / ROLLBACK). Aynı slota aynı anda gelen taleplerden yalnızca biri
  başarılı olmalıdır. Karşılığı: açık JDBC transaction yönetimi ve satır kilitleri
  (Bölüm 5.x Transaction Yönetimi).
- **Güvenlik ve gizlilik:**
  - Hasta yalnızca kendi kayıtlarını görür.
  - Doktor yalnızca kendi muayenelerini ve izin verilen kayıtları görür (K13).
  - Veritabanında rol bazlı yetkilendirme yapılır: `admin_role`, `doctor_role`, `patient_role`
    için GRANT/REVOKE ve satır düzeyi güvenlik (RLS).
  - Uygulamada her sorgu parametrelidir (SQL injection'a karşı `PreparedStatement`), şifreler
    hash'li saklanır.
- **Performans ve ölçeklenebilirlik:** Sistem gerçekçi veri hacminde çalışmalıdır. Ana işlem
  tablolarında 250.000'den fazla satır bulunur, veri toplu yükleme ile yüklenir. Sık kullanılan
  erişim yolları (hastanın randevuları, doktorun günlük takvimi, muayenenin tanıları ve tahlilleri)
  indekslerle desteklenir ve etkisi `EXPLAIN ANALYZE` ile ölçülür.
- **İzlenebilirlik ve kayıt saklama:** İptal edilen randevular, reçeteler ve muayeneler
  silinmez. Silme kuralları (RESTRICT / CASCADE / SET NULL), tarihsel ve yasal değeri olan
  kayıtları koruyacak şekilde seçilir.
- **Kullanılabilirlik:** Web arayüzü Türkçedir. İşlem sonucu, başarılı (COMMIT) ya da geri alınmış
  (ROLLBACK) olarak ve anlaşılır bir mesajla gösterilir.
- **Gerçek veri kullanılmaması:** Tüm veriler sentetiktir, gerçek kişisel veri yoktur.

## Bölüm 8 Referanslar'a eklenecek kaynaklar

- [1] NTV / Anadolu Ajansı, "MHRS ile 15 yılda 2 milyar randevu", 23.03.2025.
  https://www.ntv.com.tr/turkiye/mhrs-ile-15-yilda-2-milyar-randevu,AtQaS2FZvU-TwHc8Xnmyqw
  (erişim: 30.11.2026)
- [2] T.C. Sağlık Bakanlığı, *e-Nabız Mobil Uygulama (iOS) Kullanım Kılavuzu*.
  https://www.enabiz.gov.tr/document/IOSKILAVUZ.pdf (erişim: 30.11.2026)
- [3] Sözcü, "Uzmanlar uyardı: Muayeneye gitmeyecekseniz, iptal ettirin", 30.11.2022.
  https://www.sozcu.com.tr/son-dakika-uzmanlar-uyardi-muayeneye-gitmeyecekseniz-iptal-ettirin-wp7508915
  (erişim: 30.11.2026)
