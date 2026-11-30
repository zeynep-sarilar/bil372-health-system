# 1. Gerçek Dünya Probleminin Tanımı

> Yazan: Zeynep Sarılar. Ara raporun 1. bölümünden genişletilmiştir. Köşeli parantez içindeki
> numaralar Bölüm 8 Referanslar'daki kaynaklardır.

## 1.1 Bağlam

Türkiye'de kamu sağlık hizmetine erişim büyük ölçüde iki dijital sistem üzerinden yürür:

- **MHRS (Merkezi Hekim Randevu Sistemi):** Sağlık Bakanlığı'nın poliklinik randevu sistemidir.
  2010'da Erzurum ve Kayseri'de pilot olarak başlamış, 2012'de tüm illerdeki kamu hastanelerini
  kapsamıştır. Mart 2025'e kadar yaklaşık 90 milyon tekil vatandaş sistemi kullanmış ve
  2,17 milyardan fazla randevu verilmiştir. Randevular ALO 182 çağrı merkezi, mobil uygulama,
  web sitesi ve hastane, aile hekimliği ya da e-Nabız gibi diğer kanallardan alınır [1].
- **e-Nabız:** Sağlık kuruluşlarından toplanan verilere vatandaşın ve sağlık profesyonellerinin
  erişebildiği kişisel sağlık kaydı sistemidir. Hasta; hastane ziyaretlerini, tanılarını,
  reçetelerini, tahlil sonuçlarını ve radyoloji görüntülerini tek yerden görür. Kayıtlarını
  hekimlerle "süresi ve sınırı belirlenmiş yetki çerçevesinde" paylaşabilir [2].

İki sistem, vatandaş açısından aynı sürecin iki ucudur: hasta önce randevu alır, muayeneden sonra
o muayenenin sonuçlarına bakar.

## 1.2 Problem

Bu projede ele alınan problem, **randevudan muayene sonuçlarına uzanan sürecin tek ve tutarlı bir
veri modeliyle nasıl yönetileceğidir.** Gerçek dünyada bu süreçte şu sorunlar görülür:

1. **Randevu ile muayene arasındaki bağ görünmezdir.** Randevu bir sistemde, muayene, tanı, reçete ve
   tahlil başka bir sistemde tutulur. "Bu reçete hangi randevudaki muayeneden çıktı?" ya da "bu
   doktordan aldığım randevuların kaçı muayeneye dönüştü?" gibi sorular veri modelinin kendisinde
   cevaplanamaz.
2. **Randevuya gelmeme (no-show) ciddi bir kayıptır.** Sağlık Bakanlığı verisine göre Ekim 2022'de
   MHRS'den alınan yaklaşık 13,6 milyon randevunun yaklaşık 2,87 milyonu muayeneye dönüşmemiştir (yaklaşık %21).
   Bir hastane yöneticisi gelmeme oranının bazı hastanelerde %20–25'e yaklaştığını ve oranın
   branşa göre değiştiğini belirtmiştir [3]. Gelmeyen hastanın slotu başka bir hastaya verilemez.
   Bu yüzden hangi poliklinikte gelmemenin yüksek olduğunu ölçebilmek önemlidir.
3. **Aynı slot için eşzamanlı talep vardır.** Yoğun polikliniklerde boş bir saat açıldığında birden
   fazla hasta aynı anda randevu almaya çalışır. Sistem bir slota yalnızca bir aktif randevu
   verilmesini garanti etmek zorundadır; aksi hâlde aynı saate iki hasta çağrılır.
4. **Sağlık verisi hassastır ve paylaşım kontrollü olmalıdır.** Hasta, verisini hangi doktorun,
   hangi kapsamda ve ne kadar süreyle görebileceğine karar verebilmelidir. Doktor ise yalnızca
   kendi muayene ettiği ya da kendisine izin verilmiş hastaların kayıtlarını görmelidir.
5. **Kayıtlar yasal ve tarihsel değer taşır.** Reçete yasal bir belgedir. İptal edilmiş bir randevu
   bile istatistik açısından anlamlıdır. Bir kaydın silinmesi, ona bağlı geçmişi bozmamalıdır.

## 1.3 Amaç ve kapsam

Projenin amacı, MHRS ve e-Nabız'dan **esinlenen**, randevu ile sağlık kaydını tek bir ilişkisel
veritabanında birleştiren bir **kişisel sağlık ve randevu sistemi** tasarlamak ve bir web
uygulamasıyla kullanmaktır. Gerçek sistemlerin kopyası değildir; ders kapsamında veritabanı
tasarımı, bütünlük kısıtları, transaction yönetimi, rol tabanlı güvenlik ve büyük veri üzerinde
indeks performansı göstermek için kurgulanmıştır.

Sistemin ana akışı:

```
Randevu (Appointment) ──► Muayene (Visit) ──┬──► Tanı (Diagnosis)
                                            ├──► Reçete (Prescription → PrescriptionItem)
                                            └──► Tahlil sonucu (LabResult)

Hasta ──► Veri paylaşım izni (DataShare: doktor, kapsam, bitiş tarihi)
```

**Modüller (5):** Randevu · Muayene ve tanı · Reçete ve ilaç · Tahlil · Veri paylaşım izni.

**Roller (3):** Hasta, Doktor, Yönetici.

**Kapsam dışı bırakılanlar:**

- **Randevusuz (acil) ziyaret yoktur.** Ara raporda bir muayenenin randevusuz da olabileceği
  (`Visit.appointment_id` NULL, "acil gibi randevusuz ziyaret") yazılmıştı. Son tasarımda her
  muayene bir randevudan doğar (`Visit.appointment_id NOT NULL UNIQUE`). Böylece "randevu →
  muayene" bağı her kayıtta kesin olur ve gelmeme/tamamlanma analizleri tutarlı kalır. Acil
  servis akışı ayrı bir modül olarak ele alınması gereken farklı bir süreçtir.
- Ödeme, SGK provizyonu, eczane ve ilaç teslimi süreçleri.
- Gerçek MHRS ve e-Nabız sistemleriyle entegrasyon.
- Radyoloji görüntüleri, sevk ve rapor (istirahat vb.) belgeleri.

**Veri:** Tüm veriler sentetiktir. TC kimlik numarası, telefon ve e-posta gibi kişisel bilgiler
sahtedir, şifreler hash'lenmiş olarak saklanır. İndeks performansının ölçülebilmesi için ana
işlem tablolarında (Appointment, Visit, Diagnosis, LabResult) 250.000'den fazla satır toplu
yükleme ile oluşturulmuştur (ayrıntı: Bölüm 5.x Veri Yükleme).
