# 3. Kavramsal Tasarım: EER Diyagramı

> Sorumlu: Delfin Kütükcü · Diyagram: `docs/diagrams/eer.png` (kaynak: `docs/diagrams/eer_build.py`,
> düzenlenebilir sürüm: `docs/diagrams/eer.drawio`)

![EER diyagramı](../diagrams/eer.png)

## 3.1 Gösterim

Diyagram Elmasri & Navathe'nin (E)ER gösterimiyle çizildi:

| Simge | Anlamı |
|---|---|
| Dikdörtgen | Varlık tipi. **Çift çerçeve:** zayıf varlık (SLOT) |
| Elips | Öznitelik. **Altı çizili:** anahtar. **"(kısmi)":** zayıf varlığın kısmi anahtarı. **Kesikli:** türetilmiş öznitelik (`age`). Alt elipsleri olan elips: bileşik öznitelik (`name`, `address`, `ref_range`) |
| Eşkenar dörtgen | İlişki tipi. **Çift çerçeve:** tanımlayıcı (identifying) ilişki |
| Çift çizgi | Tam katılım (total participation): o varlığın her örneği ilişkiye katılmak zorunda |
| (min,max) | Yapısal kısıt: varlığın bir örneği bu ilişkiye en az `min`, en çok `max` kez katılır |
| Daire içinde "d" | Ayrık (disjoint) özelleştirme; üst sınıfa çift çizgi = tam (total) özelleştirme |

## 3.2 Varlık tipleri

| Varlık | Anahtar | Açıklama |
|---|---|---|
| PERSON | `person_id` (ayrıca `tc_no` ve `email` de tektir) | Sistemi kullanan her kişi. `name` bileşik (`first_name`, `last_name`); `age`, `birth_date`'ten türetilir ve saklanmaz |
| PATIENT, DOCTOR, ADMIN | (üst sınıftan) | PERSON'ın alt sınıfları (bkz. 3.4) |
| INSTITUTION | `institution_id` | Hastane ya da aile sağlığı merkezi; `address` bileşik (`city`, `district`) |
| DEPARTMENT | `department_id` | Poliklinik (ör. Kardiyoloji) |
| SLOT (zayıf) | kısmi anahtar `slot_start`, sahibi DOCTOR | Doktorun randevu verilebilen 15 dakikalık zaman dilimi. Bir slot doktoru olmadan anlamsızdır ve doktor + başlangıç saati ile tanımlanır |
| APPOINTMENT | `appointment_id` | Hastanın bir slot için aldığı randevu; `status` ∈ {ALINDI, IPTAL, GELMEDI, TAMAMLANDI} |
| VISIT | `visit_id` | Tamamlanan randevu sonucunda yapılan muayene |
| ICD_CODE | `icd_code` | ICD-10 tanı kataloğu (kod ve standart tanı adı). Muayenede konan tanı, muayene ile bu katalog arasındaki DIAGNOSIS ilişkisidir |
| PRESCRIPTION | `prescription_id` (ayrıca `prescription_no` tek) | Muayenede yazılan reçete. Yasal belge olduğu için ayrı ve güçlü bir varlıktır |
| MEDICINE | `medicine_id` | İlaç kataloğu |
| LAB_TEST | `test_id` | Tahlil tanımı; `ref_range` bileşik (`ref_min`, `ref_max`) |
| LAB_RESULT | `result_id` | Bir muayenede istenen tahlilin sonucu |
| DATA_SHARE | `share_id` | Hastanın bir doktora verdiği süreli veri paylaşım izni. Aynı hasta aynı doktora farklı zamanlarda birden çok izin verebildiği için ilişki değil varlık olarak modellendi |

## 3.3 İlişki tipleri ve yapısal kısıtlar

(min,max) değerleri her varlığın kendi tarafındaki katılımını gösterir.

| İlişki | Taraflar ve (min,max) | Oran | Yorum |
|---|---|---|---|
| OFFERS | INSTITUTION (1,N) — DEPARTMENT (0,N) | M:N | Her kurumda en az bir poliklinik vardır; bir poliklinik birçok kurumda bulunabilir |
| WORKS_IN | DOCTOR (1,1) — OFFERS (0,N) | N:1 | **Birleştirme (aggregation):** doktor ayrı ayrı bir kuruma ve bir polikliniğe değil, *o kurumda gerçekten bulunan* bir polikliniğe bağlıdır. İlişkisel şemada `Doctor(institution_id, department_id) → InstitutionDepartment` bileşik yabancı anahtarı olur |
| FAMILY_DOCTOR | PATIENT (0,1) — DOCTOR (0,N) | N:1 | Hastanın en fazla bir aile hekimi vardır; her hastanın olmak zorunda değil |
| HAS_SLOT (tanımlayıcı) | DOCTOR (0,N) — SLOT (1,1) | 1:N | Zayıf varlık SLOT'un sahibi doktordur |
| BOOKS | PATIENT (0,N) — APPOINTMENT (1,1) | 1:N | Her randevu tam olarak bir hastanındır |
| FOR_SLOT | SLOT (0,N) — APPOINTMENT (1,1) | 1:N | Bir slotta zaman içinde birden çok randevu olabilir (iptal edilen slot yeniden alınabilir), ama **aynı anda en fazla bir aktif randevu** olur. Bu kural EER'de gösterilemez; şemada partial unique index ile uygulanır |
| RESULTS_IN | APPOINTMENT (0,1) — VISIT (1,1) | 1:1 | Her muayene bir randevudan doğar (tam katılım); randevuların yalnızca TAMAMLANDI olanlarının muayenesi vardır |
| HELD_AT | VISIT (1,1) — INSTITUTION (0,N) | N:1 | Muayenenin yapıldığı kurum. Doktor sonradan kurum değiştirebileceği için muayenenin kurumu ayrı bir tarihsel bilgidir |
| DIAGNOSIS | VISIT (0,N) — ICD_CODE (0,N) | M:N | Muayenede konan tanılar. İlişkinin özniteliği `note`: doktorun o tanıya özel serbest notu. Bir muayenede aynı kod bir kez konur. Tanının *adı* ilişkide değil ICD_CODE'da durur (bkz. 4.6) |
| WRITTEN_IN | VISIT (0,N) — PRESCRIPTION (1,1) | 1:N | Bir muayenede sıfır ya da daha fazla reçete yazılabilir |
| CONTAINS | PRESCRIPTION (1,N) — MEDICINE (0,N) | M:N | İlişkinin öznitelikleri: `dose`, `frequency`, `duration_days`. **Reçetede en az bir ilaç olur** (min = 1): şemada ertelenmiş (deferred) trigger ile uygulanır |
| ORDERED_IN | VISIT (0,N) — LAB_RESULT (1,1) | 1:N | Tahlil sonucu bir muayeneye bağlıdır |
| OF_TEST | LAB_TEST (0,N) — LAB_RESULT (1,1) | 1:N | Sonucun hangi tahlile ait olduğu |
| GRANTS | PATIENT (0,N) — DATA_SHARE (1,1) | 1:N | İzni veren hasta |
| GRANTED_TO | DOCTOR (0,N) — DATA_SHARE (1,1) | 1:N | İzin verilen doktor |

## 3.4 Özelleştirme (specialization)

PERSON üst sınıfı `role` özniteliğine göre (attribute-defined) üç alt sınıfa ayrılır: PATIENT, DOCTOR, ADMIN.

- **Ayrık (disjoint, "d"):** Bir kişi aynı anda iki alt sınıfta olamaz. Örneğin bir doktor sisteme hasta olarak da
  girmek isterse ayrı bir hesap açar. Bu, rol tabanlı menü ve yetki yapısını basitleştirir.
- **Tam (total, çift çizgi):** Her kişi mutlaka bir alt sınıftadır; rolü olmayan "boş" kişi yoktur.
- Alt sınıflara özgü öznitelikler: PATIENT `blood_type`, DOCTOR `diploma_no`, `title`, ADMIN `admin_level`.
  Alt sınıfa özgü ilişkiler de vardır: yalnızca DOCTOR'un slotu olur ve yalnızca PATIENT randevu alır.

Bu iki kısıt ilişkisel modelde kendiliğinden korunmaz (Patient, Doctor ve Admin ayrı tablolar olduğu için bir kişi
ikisine birden eklenebilir ya da hiçbirine eklenmeyebilir). Bu yüzden `01_triggers.sql` içinde denetlenir:
ayrıklık her eklemede anında, tamlık ise kişi ile alt tablo satırı aynı transaction'da eklenebilsin diye
COMMIT anında (ertelenmiş constraint trigger) kontrol edilir.

## 3.5 EER'de gösterilemeyen kurallar

Bazı iş kuralları EER gösteriminin ifade gücünün dışındadır; bunlar şemada CHECK, partial index ya da trigger ile
uygulanır ve Bölüm 5'te ayrıntılı anlatılır:

1. Bir slotta aynı anda en fazla bir aktif (IPTAL olmayan) randevu: `uq_appointment_active_slot`.
2. Muayenenin hastası/doktoru/kurumu randevudaki ile aynı olmalı: `trg_visit_consistency`.
3. İptal edilmiş ya da hastanın gelmediği randevuya muayene açılamaz: `trg_visit_appointment_status`.
4. Reçete muayeneden önce yazılamaz; boş reçete olmaz: `trg_prescription_date`, `trg_prescription_not_empty`.
5. Randevu `IPTAL` ise `cancelled_at` doludur, değilse boştur; tahlilde `ref_min ≤ ref_max`;
   paylaşım izninde `expires_at > granted_at`: CHECK kısıtları.

## 3.6 Ara rapora göre değişiklikler

- Ara raporda Visit'in "randevusuz (acil)" olabileceği yazıyordu. Son tasarımda her muayene bir randevudan doğar
  (RESULTS_IN'de VISIT tarafı tam katılım); acil servis bu projenin kapsamı dışında bırakıldı.
- SLOT zayıf varlık olarak modellendi. İlişkisel şemada yapay (surrogate) anahtar `slot_id` verildi; bu,
  uygulamada satıra tek bir sayı ile başvurmayı kolaylaştırır. Doğal anahtar `UNIQUE (doctor_id, slot_start)`
  olarak korunur.
- Ara rapordaki DIAGNOSIS varlığı (kod + açıklama) normalizasyon analizinden sonra ikiye ayrıldı: ICD_CODE
  kataloğu ve VISIT–ICD_CODE arasındaki DIAGNOSIS ilişkisi (gerekçe: 4.6).
