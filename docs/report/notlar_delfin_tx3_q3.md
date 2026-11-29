# Diğer bölümlere aktarılacak notlar (Delfin)

Bu dosyadaki paragraflar başka kişilerin yazdığı bölümlere eklenmek için hazırlandı.

## Bölüm 5 → Transaction senaryoları: TX3 Reçete yazma (Zeynep'in bölümüne)

Kod: `app/src/main/java/tr/edu/etu/bil372/health/visit/DoctorPrescriptionController.java`

1. `BEGIN` (JDBC `setAutoCommit(false)`)
2. `SELECT doctor_id FROM Visit WHERE visit_id = ? FOR SHARE`: muayene var mı ve bu doktorun mu?
   `FOR SHARE` kilidi, transaction bitene kadar muayenenin silinmesini engeller.
3. `SELECT nextval(...)` ile reçete kimliği alınır, `ER<yıl>-<7 hane>` reçete numarası üretilir.
4. `INSERT INTO Prescription ...`
5. Her ilaç için `INSERT INTO PrescriptionItem ...` (`addBatch` / `executeBatch`, tek gidiş-dönüş).
6. `COMMIT`. COMMIT anında ertelenmiş `trg_prescription_not_empty` trigger'ı reçetede en az bir ilaç olduğunu denetler.

Herhangi bir adım hata verirse `ROLLBACK`: ne reçete satırı ne de ilaçlarından biri kalır.
Demoda iki şekilde gösterilir (ekran görüntüsü: `docs/screenshots/delfin-04-doktor-recete-rollback.png`):
- Aynı ilacı iki satırda seçmek: `PrescriptionItem` birincil anahtar ihlali (SQLSTATE 23505). Prescription satırı
  4. adımda eklenmiş olmasına rağmen geri alınır.
- Hiç ilaç seçmemek: INSERT'ler başarılı olur ama COMMIT, ertelenmiş trigger yüzünden hata verir ve transaction
  geri alınır.
Uygulama konsolunda `BEGIN / COMMIT / ROLLBACK [Reçete yazma (TX3)]` satırları görünür.

Ek: Muayene açma da çok tablolu bir transaction'dır (`DoctorVisitController.create`): randevu
`SELECT ... FOR UPDATE OF a` ile kilitlenir, durumu ALINDI değilse işlem reddedilir; Visit ve Diagnosis eklenir,
randevu TAMAMLANDI yapılır. Kilit sayesinde aynı randevu iki sekmeden aynı anda muayeneye açılamaz ya da
muayene açılırken başka biri onu GELMEDI işaretleyemez.

## Bölüm 5 → Sorgu tasarımları ve indeks performansı: Q3 (İpek'in bölümüne)

Sorgu: `db/queries/q3_doctors_without_prescriptions.sql` · Ölçüm betiği: `db/perf/q3_explain.sql` ·
Çıktı: `db/perf/q3_explain.txt` (`--scale full`: 262.824 Visit, 135.577 Prescription)

| | Plan | Süre |
|---|---|---|
| İndeksli | `Nested Loop Anti Join`: 400 doktorun her biri için `idx_visit_doctor_date` ile muayeneleri bulunur, her muayene için `idx_prescription_visit` üzerinde Index Only Scan yapılır. İlk reçete bulunduğu anda o doktor için arama durur (anti join) | ~195 ms |
| İndekssiz (`DROP INDEX` + `ROLLBACK`) | `Parallel Hash Right Anti Join`: Visit ve Prescription tabloları baştan sona taranır (Seq Scan), hash tablosu kurulur. Doktor başına muayene sayısı alt sorgusu da 20 kez tüm Visit tablosunu tarar | ~650 ms |

Yorum: İndeksler sorguyu yaklaşık 3,3 kat hızlandırdı. Kazancın çoğu iki yerden geliyor: (1) NOT EXISTS alt
sorgusu, çoğu doktor için ilk birkaç muayenede bir reçete bulup duruyor; indeks olmadan bunu öğrenmek için
tüm tablo okunmak zorunda. (2) `SELECT` içindeki bağlı alt sorgu (`count(*) ... WHERE v.doctor_id = d.person_id`)
indeksle doğrudan o doktorun satırlarına gidiyor (Bitmap Index Scan, ~0,5 ms), indekssiz her doktor için 263 bin satırlık
tabloyu tarıyor (~22 ms × 20).

Sorgu yazılırken yapılan bir optimizasyon da raporda anlatılabilir: poliklinik reçete oranı önce `SELECT`
içinde bağlı alt sorgu olarak yazıldı ve her doktor satırı için iki büyük tabloyu yeniden taradı (~1,4 sn).
CTE'ye alınıp `MATERIALIZED` ile bir kez hesaplanınca süre ~195 ms'ye indi.
