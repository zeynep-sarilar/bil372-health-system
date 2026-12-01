# 5.x Transaction Yönetimi ve Senaryolar

> Yazan: Zeynep Sarılar (TX1, TX2, gelmedi işaretleme, eşzamanlılık). TX3 ve muayene açma
> Delfin Kütükcü'nün kodundan ve notlarından aktarılmıştır; TX4 ve testleri İpek Atak tarafından yazılmıştır. Bölüm numarası
> rapor birleştirilirken kesinleşecek.

## 5.x.1 Yaklaşım

Proje tanımı, çok tablolu işlemlerin uygulama içinde transaction olarak (BEGIN / COMMIT /
ROLLBACK) yönetilmesini istemektedir. Uygulama veritabanına **düz JDBC** ile bağlanır ve
transaction sınırları kodda açıkça görünür. Bu iş için ortak bir yardımcı sınıf kullanılır
(`app/src/main/java/.../common/Tx.java`):

```java
conn.setAutoCommit(false);      // BEGIN
try {
    T sonuç = iş.apply(conn);   // SELECT ... FOR UPDATE, UPDATE, INSERT ...
    conn.commit();              // COMMIT
    return sonuç;
} catch (SQLException | RuntimeException e) {
    conn.rollback();            // ROLLBACK: işin tamamı geri alınır
    throw e;
}
```

- **Spring'in `@Transactional` açıklaması bilerek kullanılmamıştır.** O yöntemde BEGIN/COMMIT
  arka planda gizli kalır; burada her adım kodda görünür ve uygulama konsoluna
  `BEGIN / COMMIT / ROLLBACK [işlem adı]` satırları yazılır.
- **İş kuralı hataları da ROLLBACK yapar.** Örneğin "bu saat başka bir hasta tarafından alındı"
  durumunda kod `UserException` fırlatır; `Tx` transaction'ı geri alır ve mesaj kullanıcıya
  gösterilir.
- **Bütün sorgular `PreparedStatement`'tır.** Kullanıcıdan gelen değerler SQL metnine eklenmez,
  `?` parametresi olarak bağlanır (SQL injection'a karşı).

**Yalıtım düzeyi: READ COMMITTED** (PostgreSQL varsayılanı). Bu düzey, başka bir
transaction'ın henüz COMMIT etmediği değişikliği okumayı engeller, ama **"oku, kontrol et, sonra
yaz"** kalıbını tek başına korumaz. İki transaction aynı anda "slot boş mu?" diye okursa ikisi de
"evet" görebilir. Bu yüzden değiştirilecek satırlar **`SELECT ... FOR UPDATE`** ile açıkça
kilitlenir: kilidi alan transaction COMMIT ya da ROLLBACK yapana kadar diğerleri aynı satırda
bekler, sonra satırın **güncel** hâlini okur. Kilitler yalnızca gereken satırlara alındığı için
SERIALIZABLE düzeyine (ve onun gerektirdiği "çakışmada yeniden dene" mantığına) gerek
kalmamıştır.

## 5.x.2 Senaryolar

Ara raporda planlanan dört senaryonun hepsi uygulanmıştır. Ayrıca uygulama geliştirilirken
çok tablolu ya da kilit gerektiren iki işlem daha transaction olarak yazılmıştır.

| | İşlem | Değişen tablolar | Kilit | Kod |
|---|---|---|---|---|
| **TX1** | Randevu alma | DoctorSchedule, Appointment | Slot: `FOR UPDATE` | `appointment/PatientAppointmentController.book` |
| **TX2** | Randevu iptali | Appointment, DoctorSchedule | Randevu ve slot: `FOR UPDATE OF a, s` | `appointment/PatientAppointmentController.cancel` |
| **TX3** | Reçete yazma | Prescription, PrescriptionItem | Muayene: `FOR SHARE` | `visit/DoctorPrescriptionController.create` |
| **TX4** | Veri paylaşım izni verme | DataShare | Hasta: `FOR UPDATE`, doktor: `FOR SHARE` | `share/ShareController.grant` |
| Ek | Muayene açma | Visit, Diagnosis, Appointment | Randevu: `FOR UPDATE OF a` | `visit/DoctorVisitController.create` |
| Ek | Gelmedi işaretleme | Appointment | Randevu: `FOR UPDATE OF a` | `appointment/DoctorAppointmentController.noShow` |

### TX1 — Randevu alma

```
BEGIN
1. SELECT slot_id, slot_start, is_available FROM DoctorSchedule
    WHERE slot_id = ? FOR UPDATE                          -- slotu kilitle
2. Slot yoksa, boş değilse ya da saati geçmişse → ROLLBACK + mesaj
3. UPDATE DoctorSchedule SET is_available = false WHERE slot_id = ?
4. INSERT INTO Appointment (patient_id, slot_id, status, created_at)
   VALUES (?, ?, 'ALINDI', LOCALTIMESTAMP(0))
COMMIT
```

- İki tablo birlikte değişir. Transaction olmasaydı 3. adım yapılıp 4. adım başarısız
  olduğunda slot "dolu" kalır ama kimsenin randevusu olmazdı.
- 2. adımdaki kontrol kilit **alındıktan sonra** yapılır: kilidi beklerken slotu başka biri
  almış olabilir.
- Kilit view üzerinden (`v_available_slots`) değil, doğrudan `DoctorSchedule` tablosunda alınır.
  View üzerinden alınsaydı JOIN'deki doktor, kişi ve kurum satırları da kilitlenir, başka
  hastaların işlemlerini gereksiz yere bekletirdi. View yalnızca boş slotları listelemek için
  kullanılır.

### TX2 — Randevu iptali

```
BEGIN
1. SELECT a.status, a.slot_id, s.slot_start
     FROM Appointment a JOIN DoctorSchedule s ON s.slot_id = a.slot_id
    WHERE a.appointment_id = ? AND a.patient_id = ?
      FOR UPDATE OF a, s                                  -- randevuyu ve slotu kilitle
2. Randevu yoksa (ya da başka hastanınsa), ALINDI değilse ya da saati geçmişse → ROLLBACK
3. UPDATE Appointment SET status = 'IPTAL', cancelled_at = LOCALTIMESTAMP(0) WHERE appointment_id = ?
4. UPDATE DoctorSchedule SET is_available = true WHERE slot_id = ?    -- slot yeniden açılır
COMMIT
```

- `a.patient_id = ?` koşulu, hastanın yalnızca **kendi** randevusunu iptal edebilmesini sağlar.
  Başka bir hastanın randevu numarası gönderilirse satır bulunamaz ve işlem geri alınır.
- `cancelled_at` doldurulmazsa şemadaki `CHECK ((status = 'IPTAL') = (cancelled_at IS NOT NULL))`
  kısıtı hata verir; bu durumda da transaction geri alınır.
- İptal edilen randevu silinmez, geçmiş olarak kalır. Slot yeniden alınabilir, çünkü
  `uq_appointment_active_slot` partial unique index'i yalnızca IPTAL olmayan randevuları kapsar.

### TX3 — Reçete yazma

```
BEGIN
1. SELECT doctor_id FROM Visit WHERE visit_id = ? FOR SHARE   -- muayene var mı, bu doktorun mu
2. SELECT nextval(...)                                         -- reçete numarası için kimlik
3. INSERT INTO Prescription ...
4. INSERT INTO PrescriptionItem ...  (her ilaç; addBatch / executeBatch, tek gidiş-dönüş)
COMMIT   -- ertelenmiş trg_prescription_not_empty: reçetede en az bir ilaç olmalı
```

- `FOR SHARE` kilidi, transaction bitene kadar muayenenin silinmesini ya da değişmesini engeller;
  başka okumaları engellemez.
- **ROLLBACK iki yoldan gösterilebilir:**
  - Aynı ilacı iki satıra seçmek: `PrescriptionItem` birincil anahtar ihlali (23505).
    Prescription satırı 3. adımda eklenmiş olsa bile geri alınır.
  - Hiç ilaç seçmemek: INSERT'ler başarılı olur, ama **COMMIT anında** ertelenmiş
    (`DEFERRABLE INITIALLY DEFERRED`) trigger hata verir ve transaction geri alınır.
  Bu iki kural Java'da bilerek önceden denetlenmez; kuralı veritabanı uygular.

### TX4 — Veri paylaşım izni verme

```
BEGIN
1. SELECT person_id FROM Patient WHERE person_id = ? FOR UPDATE   -- hastayı kilitle
2. SELECT ... FROM Doctor d ... WHERE d.person_id = ? FOR SHARE OF d   -- doktor var mı
3. Kapsam ve süre geçerli mi?
4. Bu doktora aynı kapsamı (ya da TUMU'yu) kapsayan geçerli bir izin var mı?
5. INSERT INTO DataShare (..., granted_at, expires_at)
COMMIT
```

- Kilit **hasta satırına** konur, çünkü henüz var olmayan bir DataShare satırı kilitlenemez.
  Böylece aynı hastanın eşzamanlı iki izin işlemi sıraya girer; ikisi birden "geçerli izin yok"
  görüp aynı izni iki kez ekleyemez.
- Kapsam veritabanında da `CHECK (scope IN ('TUMU','MUAYENE','RECETE','TAHLIL'))` ile, sürenin
  pozitif olması `CHECK (expires_at > granted_at)` ile korunur; Java'daki kontrol kullanıcıya
  anlaşılır bir mesaj vermek içindir. Sürenin üst sınırı yalnızca uygulamada denetlenir.
- **TX1'den farkı: tekrarı önleyen asıl mekanizma kilittir.** TX1'de kilit unutulsa bile partial
  unique index ikinci aktif randevuyu engeller. TX4'teki kural ("aynı doktora aynı kapsamda
  *geçerli* bir izin") zamana bağlıdır ve unique index ile ifade edilemez: index koşulunda
  yalnızca değişmeyen (immutable) ifadeler kullanılabilir, `LOCALTIMESTAMP` ise değişir
  (`functions in index predicate must be marked IMMUTABLE`). Veritabanı düzeyinde bir alternatif
  olarak exclusion constraint denenmiştir:
  `EXCLUDE USING gist (patient_id WITH =, doctor_id WITH =, scope WITH =, tsrange(granted_at, expires_at) WITH &&)`.
  Bu kısıt aynı kapsamda geçerlilik süresi çakışan iki izni engeller ve mevcut veride sorunsuz
  kurulur. Yine de şemaya eklenmemiştir: (1) "TUMU diğer kapsamları da kapsar" kuralını ifade
  edemez, kilit yine gerekir; (2) `btree_gist` eklentisini gerektirir; (3) `DataShare`'e yazan tek
  yol TX4'tür ve kilidin doğru çalıştığı aşağıda eşzamanlı istekle test edilmiştir. Ek güvence
  olarak eklenmesi gelecek çalışma olarak not edilmiştir.
- **İzin geri alma** ayrı ve tek adımlı bir transaction'dır: satır silinmez,
  `UPDATE DataShare SET expires_at = LOCALTIMESTAMP WHERE share_id = ? AND patient_id = ? AND <geçerli>`
  çalışır. Güncellenen satır yoksa (başka hastanın izni, süresi dolmuş ya da zaten geri alınmış
  izin) ROLLBACK yapılır. İzin geçmişi korunur; Q5 geri alınmış izinleri de sayar.

### Ek: Muayene açma ve gelmedi işaretleme

- **Muayene açma** (Delfin): randevu `FOR UPDATE OF a` ile kilitlenir, durumu ALINDI değilse
  işlem reddedilir; Visit ve Diagnosis eklenir, randevu TAMAMLANDI yapılır.
- **Gelmedi işaretleme** (Zeynep): randevu `FOR UPDATE OF a` ile kilitlenir; bu doktorun mu,
  ALINDI mı ve saati geçmiş mi kontrol edilir; GELMEDI yapılır.
- İki işlem **aynı randevu satırını** kilitlediği için aynı randevu aynı anda hem muayeneye
  açılıp hem GELMEDI işaretlenemez: ikinci işlem birincinin bitmesini bekler, sonra durumu
  artık ALINDI görmediği için reddedilir. psql'de denendi: birinci oturum randevuyu kilitleyip
  3 sn sonra TAMAMLANDI yaptı; 1 sn sonra başlayan ikinci oturum 2,0 sn bekledi ve kilit
  açılınca durumu `TAMAMLANDI` olarak okudu.

## 5.x.3 Eşzamanlılık: kilit ve güvenlik ağı

TX1'deki çakışma iki katmanda engellenir:

1. **`SELECT ... FOR UPDATE` (uygulama katmanı):** İkinci transaction kilidi bekler, sonra
   slotu dolu görür ve kullanıcıya "bu saat az önce başka bir hasta tarafından alındı" mesajı
   verilerek geri alınır.
2. **Partial unique index (veritabanı katmanı):**
   `CREATE UNIQUE INDEX uq_appointment_active_slot ON Appointment (slot_id) WHERE status <> 'IPTAL'`.
   Uygulama kodunda kilit unutulsa ya da başka bir program veritabanına doğrudan yazsa bile bir
   slota ikinci aktif randevu eklenemez.

İki katman psql'de ayrı ayrı denendi. Birinci oturum işlemini 3 saniye açık tuttu, ikinci oturum
1 saniye sonra başladı:

| Deney | İkinci oturum | Bekleme | Sonuç |
|---|---|---|---|
| `FOR UPDATE` ile | Aynı slotu `FOR UPDATE` ile okumaya çalıştı | 2,0 sn | Kilit açılınca `is_available = false` gördü |
| `FOR UPDATE` olmadan | Aynı slota doğrudan `INSERT` yaptı | 2,0 sn | `duplicate key value violates unique constraint "uq_appointment_active_slot"`; slotta tek aktif randevu kaldı |

İkinci deneyde PostgreSQL, çakışan INSERT'i de birinci transaction'ın sonucunu (COMMIT mi,
ROLLBACK mı) bilene kadar bekletir. Birinci geri alınsaydı ikinci INSERT başarılı olurdu.

**Uygulama üzerinden test:** `app/demo/tx1_concurrency.py` betiği, aynı boş slota birden fazla
hastanın **aynı anda** randevu isteği göndermesini sağlar (tüm istekler bir `threading.Barrier`
ile aynı anda çıkar). Sonucu veritabanından doğrular, sonra oluşan randevuyu TX2 ile iptal eder.

| Aynı anda istek | COMMIT | ROLLBACK | Slottaki aktif randevu |
|---|---:|---:|---:|
| 5 hasta | 1 | 4 | 1 |
| 10 hasta | 1 | 9 | 1 |

Tekrarlanan bütün denemelerde sonuç aynıdır. Her denemeden sonra `is_available` ile slottaki
aktif randevu arasında tutarsızlık 0'dır:

```sql
SELECT count(*) FROM v_doctor_schedule WHERE is_available = (appointment_id IS NOT NULL);   -- 0
```

## 5.x.4 Test edilen hata durumları

| İşlem | Durum | Sonuç |
|---|---|---|
| TX1 | Boş, gelecekteki slot | COMMIT |
| TX1 | Aynı slot ikinci kez / saati geçmiş slot / olmayan slot | ROLLBACK + mesaj |
| TX2 | Hastanın kendi gelecek randevusu | COMMIT; slot yeniden boş |
| TX2 | Zaten iptal edilmiş / tamamlanmış / **başka hastanın** randevusu | ROLLBACK + mesaj |
| TX2 → TX1 | İptal edilen slota yeni randevu | COMMIT (slotun geçmişinde IPTAL ve ALINDI birlikte durur) |
| Gelmedi | Saati geçmiş ALINDI randevu | COMMIT; slot dolu kalır |
| Gelmedi | Tekrar / gelecek randevu / başka doktorun randevusu | ROLLBACK + mesaj |
| TX3 | Aynı ilaç iki kez / hiç ilaç yok | ROLLBACK (birincil anahtar / ertelenmiş trigger); Delfin'in testi, ekran görüntüsü `docs/screenshots/delfin-04-doktor-recete-rollback.png` |
| TX4 | Yeni izin / dar bir izin varken daha geniş kapsam (TAHLIL varken TUMU) / geri alınmış iznin yeniden verilmesi | COMMIT |
| TX4 | Aynı kapsamda ya da onu kapsayan (TUMU) geçerli izin varken | ROLLBACK + mesaj; ekran görüntüsü `docs/screenshots/ipek-05-hasta-izin-rollback.png` |
| TX4 | Süre 0 ya da 365 günden fazla / geçersiz kapsam / olmayan doktor ya da doktor olmayan kişi | ROLLBACK + mesaj |
| TX4 | Aynı hasta, doktor ve kapsam için **10 eşzamanlı istek** | 1 COMMIT, 9 ROLLBACK; veritabanında tek izin |
| İzin geri alma | Hastanın kendi geçerli izni | COMMIT; izin "Sona erdi", satır silinmez |
| İzin geri alma | Başka hastanın / süresi dolmuş / zaten geri alınmış izni | ROLLBACK + mesaj |

TX1, TX2, gelmedi işaretleme, TX4 ve izin geri alma testleri, `bil372` veritabanının bir
kopyasında (`CREATE DATABASE ... TEMPLATE bil372`) yapılmıştır; asıl veri değişmemiştir.

TX4 ve izin geri alma testleri, çalışan uygulamaya demo hastası oturumuyla HTTP istekleri
gönderilerek yapılmıştır (13 ardışık istek + 10 eşzamanlı istek). Eşzamanlılık testinde 10 ayrı
oturum aynı anda aynı doktora aynı kapsamda izin istemiştir. İsteklerin hepsi hasta satırının
`FOR UPDATE` kilidinde sıraya girmiş; ilki izni eklemiş, diğer dokuzu kilit açıldığında yeni
izni görüp geri alınmıştır. Uygulama konsolunda 20 `BEGIN [İzin verme (TX4)]`, 4 `COMMIT`,
16 `ROLLBACK` satırı görülmüş; test sonunda aynı hasta–doktor–kapsam için birden fazla geçerli
izin bulunmadığı veritabanından doğrulanmıştır:

```sql
SELECT count(*) FROM (SELECT patient_id, doctor_id, scope FROM DataShare
                       WHERE granted_at <= LOCALTIMESTAMP AND expires_at > LOCALTIMESTAMP
                       GROUP BY 1, 2, 3 HAVING count(*) > 1) x;   -- 0
```

## 5.x.5 Demoda gösterim

**1. Uygulama:** Hasta olarak Randevu Al → bir slot alınır (konsolda `BEGIN` / `COMMIT`); aynı slot
ikinci kez denenir (`ROLLBACK`). Randevularım → iptal (TX2). Doktor olarak Reçete Yaz → aynı
ilacı iki satıra seçip ROLLBACK gösterilir (TX3). Hasta olarak Paylaşım İzinleri → yeni bir
doktora izin verilir (TX4, `COMMIT`); demo doktoruna (zaten TUMU izni var) herhangi bir kapsamda
izin denenir (`ROLLBACK`); verilen izin geri alınır ve "Sona erdi" olarak listede kalır.

**2. Eşzamanlılık betiği:** Uygulama çalışırken:

```bash
python3 app/demo/tx1_concurrency.py --patients 10
```

**3. psql'de kilit (iki terminal penceresi):** Önce boş bir gelecek slot seçilir:

```sql
SELECT slot_id FROM DoctorSchedule
 WHERE is_available AND slot_start > LOCALTIMESTAMP + INTERVAL '1 day'
 ORDER BY slot_start LIMIT 1;          -- örnek: 613
```

| Adım | Pencere A | Pencere B |
|---|---|---|
| 1 | `BEGIN;` | |
| 2 | `SELECT is_available FROM DoctorSchedule WHERE slot_id = 613 FOR UPDATE;` → `t` | |
| 3 | | `BEGIN;` |
| 4 | | `SELECT is_available FROM DoctorSchedule WHERE slot_id = 613 FOR UPDATE;` → **bekler** (imleç döner, sonuç gelmez) |
| 5 | `UPDATE DoctorSchedule SET is_available = false WHERE slot_id = 613;` | (hâlâ bekliyor) |
| 6 | `COMMIT;` | Anında sonuç gelir: `f`, yani slot artık dolu |
| 7 | | `ROLLBACK;` |
| 8 | `UPDATE DoctorSchedule SET is_available = true WHERE slot_id = 613;` (demo verisini geri al) | |

Varyasyon: 6. adımda `COMMIT` yerine `ROLLBACK` yazılırsa B penceresi `t` görür; A'nın yaptığı
değişiklik hiç olmamış gibi geri alınmıştır.
