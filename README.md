# bil372-health-system

BIL372 Veritabanı Sistemleri (TOBB ETÜ) dönem projesi. MHRS ve e-Nabız'dan esinlenen,
sentetik veriyle çalışan bir kişisel sağlık ve randevu sistemi.
PostgreSQL + Java 17 / Spring Boot 3 / JDBC.

Proje kapsamı ve yol haritası: [docs/ROADMAP.md](docs/ROADMAP.md)

## Gereksinimler

- Git
- PostgreSQL 16 veya üstü (`psql` dahil)
- JDK 17 veya üstü
- Python 3.10 veya üstü (yalnızca veri üretimi için)

## Veritabanı kurulumu

Komutlar repo kök dizininde çalıştırılır.

**1. PostgreSQL sunucusunu başlatın**

| Platform | Komut |
|---|---|
| macOS (Postgres.app) | Uygulamayı açın → *Start*. `psql`'i PATH'e eklemek için: `export PATH="/Applications/Postgres.app/Contents/Versions/latest/bin:$PATH"` |
| macOS (Homebrew) | `brew services start postgresql@16` |
| Linux / WSL | `sudo service postgresql start` |
| Windows | PostgreSQL servisi kurulumla birlikte otomatik başlar |

**2. Veritabanını oluşturun ve şemayı kurun**

```bash
createdb -U postgres bil372
psql -U postgres -d bil372 -f db/setup.sql
```

**3. (İsteğe bağlı) Kısıt ve trigger testlerini çalıştırın**

```bash
psql -U postgres -d bil372 -f db/tests/schema_test.sql
psql -U postgres -d bil372 -f db/tests/roles_test.sql
```

Her satır `OK` ile başlamalı. Testler sonunda ROLLBACK yapar, veritabanında iz bırakmaz.
`roles_test.sql`, `db/04_roles.sql`'deki rolleri (`admin_role`, `doctor_role`, `patient_role`),
GRANT/REVOKE yetkilerini ve satır düzeyi güvenliği (RLS) `SET ROLE` ile dener; veri yüklenmiş
veritabanında da çalışır.

**4. Sentetik veriyi üretin ve yükleyin**

```bash
python3 data/generate.py --scale small     # geliştirme için küçük veri (saniyeler sürer)
psql -U postgres -d bil372 -f data/load.sql
```

- `--scale full` teslim ölçeğidir: büyük tablolarda (Appointment, Visit, Diagnosis, LabResult) en az 250.000 satır.
- CSV'ler `data/out/` altına yazılır (git'e eklenmez). Seed sabittir, aynı komut hep aynı veriyi üretir.
- `load.sql` tek transaction'dır: bir hata olursa hiçbir şey yüklenmez. Boş bir veritabanına yükleyin
  (önce aşağıdaki sıfırlama adımları).
- Windows'ta `python3` yerine `python` (ya da `py`) yazın.
- Her modül kendi üreticisini `data/gen/` altında doldurur: `core.py` (kişiler, kurumlar),
  `appointments.py` (Zeynep), `visits.py` (Delfin), `labs.py` (İpek). Kurallar `data/gen/common.py` başında.

**Veritabanını sıfırlamak için**

```bash
dropdb -U postgres bil372
createdb -U postgres bil372
psql -U postgres -d bil372 -f db/setup.sql
```

> Postgres.app'te varsayılan kullanıcı macOS kullanıcı adınız olabilir. `-U postgres`
> hata verirse `-U` parametresini kaldırarak deneyin.
> Linux/WSL'de `Peer authentication failed for user "postgres"` hatası alırsanız da aynısı geçerli:
> işletim sistemi kullanıcınızla aynı adda bir PostgreSQL rolü varsa `psql -d bil372` ile şifresiz
> bağlanırsınız; yoksa `sudo -u postgres psql -d bil372` kullanın.

## Analitik sorgular ve performans

Büyük veri (`--scale full`) yüklendikten sonra:

```bash
# Analitik sorgular (db/queries/)
psql -U postgres -d bil372 -f db/queries/q1_doctor_monthly_rank.sql
psql -U postgres -d bil372 -f db/queries/q2_high_no_show_departments.sql
psql -U postgres -d bil372 -f db/queries/q4_out_of_range_lab_patients.sql
psql -U postgres -d bil372 -f db/queries/q5_recent_share_doctor_rank.sql

# İndeksli / indekssiz EXPLAIN (ANALYZE, BUFFERS) karşılaştırması (db/perf/)
psql -U postgres -d bil372 -f db/perf/appointment_index_perf.sql > db/perf/appointment_index_perf.out.txt
psql -U postgres -d bil372 -f db/perf/lab_index_perf.sql > db/perf/lab_index_perf.out.txt

# Q1 ve Q2 sorgu maliyeti (indeks kullanmayan düşük seçicilikli sorgular, work_mem deneyi)
psql -U postgres -d bil372 -f db/perf/q1_q2_cost.sql > db/perf/q1_q2_cost.out.txt

# Veri yükleme ölçümleri: COPY/INSERT karşılaştırması, indeksler önce/sonra (~3 dakika)
# Geçici bir veritabanı (bil372_bench) kullanır; sonuç db/perf/load_benchmark.out.txt
PGUSER=postgres python3 db/perf/load_benchmark.py --repeat 5
# Windows (PowerShell): $env:PGUSER="postgres"; python db/perf/load_benchmark.py --repeat 5
```

Q5 ve bazı view'lar "şimdi"ye (`LOCALTIMESTAMP`) göre çalışır; sentetik verinin "bugün"ü
28.11.2026'dır. Bu tarihten çok sonra (ör. demo günü) sonuçlar boşalabilir.

Performans betikleri indeksi `BEGIN; DROP INDEX ...; ROLLBACK;` ile geçici olarak kaldırır;
betik bitince indeksler yerindedir, veritabanı değişmez.

## Analitik sorgular ve indeks performansı

`--scale full` veriyle (komutlar repo kökünden):

```bash
psql -U postgres -d bil372 -f db/queries/q3_doctors_without_prescriptions.sql
psql -U postgres -d bil372 -f db/perf/q3_explain.sql > db/perf/q3_explain.txt
```

`db/perf/*_explain.sql` betikleri aynı sorguyu önce indeksli, sonra indeksler `DROP INDEX` ile kaldırılmış hâlde
`EXPLAIN (ANALYZE, BUFFERS)` ile çalıştırır. İndeksler transaction içinde kaldırılıp sonda ROLLBACK edilir,
veritabanı değişmez. Windows'ta `q3_explain.sql` içindeki `cat` yerine Git Bash ya da WSL kullanın.

## Diyagramlar

Diyagramlar koddan üretilir ([Graphviz](https://graphviz.org/download/) gerekir: `dot` komutu).

```bash
python3 docs/diagrams/eer_build.py                              # EER: eer.png / .svg / .drawio
PGDATABASE=bil372 PGUSER=postgres python3 docs/diagrams/relational_build.py   # ilişkisel şema v3
```

## Uygulamayı çalıştırma

1. Repo kökünde `.env.example` dosyasını `.env` adıyla kopyalayın ve `DB_PASSWORD`'ü kendi PostgreSQL şifrenizle doldurun.
2. Uygulamayı başlatın (Maven kurmanıza gerek yok, `mvnw` indirir):

```bash
cd app
./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
```

3. Tarayıcıda http://localhost:8080 adresini açın. Demo hesapları (şifre `Parola123`):
   `admin@demo.test` · `doktor@demo.test` · `hasta@demo.test`. TC kimlik no ile de giriş yapılabilir.

Konsolda her transaction için `BEGIN` / `COMMIT` / `ROLLBACK` satırları görünür.
Yönetici → Raporlar ekranı `db/queries/q*.sql` dosyalarını okuyup olduğu gibi çalıştırır; yeni bir
sorgu dosyası eklendiğinde ekranda kendiliğinden görünür (uygulama `app/` ya da repo kökünden başlatılabilir).
Henüz yazılmamış menü sayfaları "yapım aşamasında" sayfası ve modül sahibini gösterir.

**TX1 eşzamanlılık demosu.** Uygulama çalışırken başka bir terminalde (repo kökünden):

```bash
python3 app/demo/tx1_concurrency.py                # 5 hasta aynı boş slota aynı anda randevu almaya çalışır
python3 app/demo/tx1_concurrency.py --patients 10  # Windows: python app/demo/tx1_concurrency.py
```

Beklenen: 1 COMMIT, geri kalanı ROLLBACK ("Bu saat az önce başka bir hasta tarafından alındı");
betik sonucu veritabanından doğrular, ardından oluşan randevuyu TX2 ile iptal eder (`--keep` ile
bırakılır). Slot seçimi ve doğrulama için `psql` kullanılır (`--db`, varsayılan `bil372`; gerekirse
`PGUSER=postgres`).

### Yeni sayfa eklerken

- Kalıp: `app/src/main/java/.../common/ProfileController.java` (okuma `tx.read`, yazma `tx.run`, hata mesajı `SqlErrors`).
- URL'ler `common/Menu.java`'daki gibi olmalı. `/patient/**`, `/doctor/**`, `/admin/**` yollarına yalnızca ilgili rol girebilir.
- Çok tablolu işlemler `tx.run("İşlem adı", conn -> { ... })` içinde yapılır: hata olursa ROLLBACK otomatik.
  Kullanıcıya gösterilecek iş kuralı hataları için `throw new UserException("...")`.
- Her sorgu `PreparedStatement` ile, parametreler `?` ile verilir. Kullanıcı girdisi SQL metnine eklenmez.
- Sorgu sonucunu şablona satır listesi olarak vermek için `common/Rows.java`:
  `model.addAttribute("rows", Rows.list(ps))`, şablonda `${row.sutun_adi}`.
- Şablonlar `templates/{patient,doctor,admin}/` altında, ortak başlık için `common/layout.html`'deki iskeleti kopyalayın.

## Klasörler

| Klasör | İçerik |
|---|---|
| `db/` | `00_schema.sql` (tablolar, kısıtlar) · `01_triggers.sql` · `02_indexes.sql` · `03_views.sql` · `setup.sql` (hepsini sırayla çalıştırır) · `tests/` |
| `data/` | `generate.py` (sentetik veri üretici) · `gen/` (modül başına üreticiler) · `load.sql` (COPY ile toplu yükleme) |
| `app/` | Spring Boot uygulaması (Java 17, düz JDBC, Thymeleaf). Ortak kod `common/`, modüller `appointment/`, `visit/`, `lab/`, `share/`, `admin/` |
| `db/queries/`, `db/perf/` | Analitik sorgular · EXPLAIN betikleri ve çıktıları |
| `docs/` | Proje tanımı, ara rapor, yol haritası · `diagrams/` (EER, ilişkisel şema) · `report/` (rapor bölümleri) · `screenshots/` |
