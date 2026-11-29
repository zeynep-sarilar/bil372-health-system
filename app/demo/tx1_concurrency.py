"""
TX1 eşzamanlılık demosu: birkaç hasta AYNI boş slota AYNI ANDA randevu almaya çalışır.

Beklenen sonuç: tam olarak 1 COMMIT (randevuyu alan hasta), geri kalan herkes ROLLBACK
("Bu saat az önce başka bir hasta tarafından alındı"). Nedeni TX1'deki
SELECT ... FROM DoctorSchedule ... FOR UPDATE: ilk transaction slotu kilitler, diğerleri
kilidin bırakılmasını bekler, sonra slotu dolu görüp reddedilir.

Kullanım (uygulama çalışırken, repo kök dizininden):
    cd app && ./mvnw spring-boot:run              # başka bir terminalde
    python3 app/demo/tx1_concurrency.py           # 5 hasta, ilk uygun gelecek slot
    python3 app/demo/tx1_concurrency.py --patients 10 --slot 617
    python3 app/demo/tx1_concurrency.py --keep    # oluşan randevuyu iptal etme

Varsayılan olarak demo sonunda oluşan randevu, kazanan hastanın oturumuyla TX2 (iptal)
üzerinden iptal edilir; slot yeniden boşalır ve veritabanı demodan önceki hâline döner
(yalnızca IPTAL durumunda bir randevu kaydı kalır).

Veritabanı: slot seçimi ve sonuç doğrulaması için psql kullanılır (PGUSER, PGHOST,
PGPASSWORD gibi standart ortam değişkenleri geçerlidir). Uygulamanın bağlı olduğu
veritabanıyla aynı olmalıdır (--db, varsayılan bil372).
Windows'ta python3 yerine python yazın.

Yalnızca Python standart kütüphanesi kullanılır.
"""

import argparse
import html
import http.cookiejar
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

PASSWORD = "Parola123"   # veri üreticideki DEMO_PASSWORD (tüm sentetik kullanıcılar)


def sql(db, query):
    """psql ile tek değerli/çok satırlı sorgu; satır listesi döndürür."""
    res = subprocess.run(["psql", "-X", "-At", "-d", db, "-v", "ON_ERROR_STOP=1", "-c", query],
                         capture_output=True, text=True, encoding="utf-8")
    if res.returncode != 0:
        sys.exit(f"psql hatası:\n{res.stderr}")
    return [line for line in res.stdout.splitlines() if line]


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """Yönlendirmeyi izleme: POST'un süresi yalnızca transaction'ı ölçsün,
    ardından yüklenen sayfanın (Randevularım / Randevu Al) süresi karışmasın."""

    def redirect_request(self, *args, **kwargs):
        return None


class Patient:
    """Kendi çerez kavanozu (oturumu) olan bir hasta. Her hasta ayrı bir tarayıcı gibidir."""

    def __init__(self, base, email):
        self.base = base
        self.email = email
        jar = urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar())
        self.opener = urllib.request.build_opener(jar, _NoRedirect)

    def post(self, path, **form):
        """POST gönderir. Uygulama PRG kalıbıyla 302 döner; yönlendirme adresini döndürür."""
        data = urllib.parse.urlencode(form).encode()
        req = urllib.request.Request(self.base + path, data=data, headers={"Accept": "text/html"})
        try:
            with self.opener.open(req, timeout=30) as r:
                return r.geturl()
        except urllib.error.HTTPError as e:
            if e.code in (301, 302, 303):
                return e.headers.get("Location", "")
            raise

    def message(self, url):
        """Yönlendirilen sayfadaki tek seferlik (flash) uyarı mesajı: (tür, metin)."""
        req = urllib.request.Request(urllib.parse.urljoin(self.base + "/", url),
                                     headers={"Accept": "text/html"})
        with self.opener.open(req, timeout=30) as r:
            body = r.read().decode("utf-8", "replace")
        m = re.search(r'class="alert (error|success)">([^<]*)', body)
        return (m.group(1), html.unescape(m.group(2)).strip()) if m else (None, "")

    def login(self):
        url = self.post("/login", username=self.email, password=PASSWORD)
        if "/patient" not in url:
            sys.exit(f"{self.email} giriş yapamadı (şifre {PASSWORD} değil mi?)")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--patients", type=int, default=5, help="aynı anda deneyecek hasta sayısı (varsayılan 5)")
    ap.add_argument("--slot", type=int, help="hedef slot_id (verilmezse ilk uygun gelecek slot)")
    ap.add_argument("--base-url", default="http://localhost:8080", help="uygulamanın adresi")
    ap.add_argument("--db", default="bil372", help="uygulamanın bağlı olduğu veritabanı")
    ap.add_argument("--keep", action="store_true", help="oluşan randevuyu iptal etme")
    args = ap.parse_args()
    if args.patients < 2:
        sys.exit("En az 2 hasta gerekir.")

    # --- Hedef slot -------------------------------------------------------------
    if args.slot is None:
        rows = sql(args.db, """
            SELECT slot_id FROM DoctorSchedule
             WHERE is_available AND slot_start > LOCALTIMESTAMP + INTERVAL '1 day'
             ORDER BY slot_start, slot_id LIMIT 1""")
        if not rows:
            sys.exit("Uygun gelecek slot bulunamadı.")
        args.slot = int(rows[0])
    info = sql(args.db, f"""
        SELECT to_char(slot_start, 'DD.MM.YYYY HH24:MI') || ' · ' || doctor_title || ' ' ||
               doctor_first_name || ' ' || doctor_last_name || ' · ' || department_name
          FROM v_available_slots WHERE slot_id = {int(args.slot)}""")
    if not info:
        sys.exit(f"Slot {args.slot} boş ve gelecekte değil (v_available_slots'ta yok).")

    # --- Hastalar: demo hastası + sentetik hastalar --------------------------------
    emails = ["hasta@demo.test"] + sql(args.db, f"""
        SELECT email FROM Person WHERE role = 'HASTA' AND email LIKE '%@ornek.test'
         ORDER BY person_id LIMIT {args.patients - 1}""")
    patients = [Patient(args.base_url.rstrip("/"), e) for e in emails]
    try:
        for p in patients:
            p.login()
    except OSError as e:
        sys.exit(f"Uygulamaya bağlanılamadı ({args.base_url}): {e}\nÖnce: cd app && ./mvnw spring-boot:run")

    print(f"Hedef slot {args.slot}: {info[0]}")
    print(f"{len(patients)} hasta aynı anda 'Randevu al' diyor...\n")

    # --- Aynı anda gönder: herkes Barrier'da bekler, son gelen gelince hepsi birlikte çıkar.
    barrier = threading.Barrier(len(patients))
    results = [None] * len(patients)

    def attempt(i, p):
        barrier.wait()
        t0 = time.perf_counter()
        try:
            url = p.post("/patient/appointments", slotId=args.slot)
            ms = (time.perf_counter() - t0) * 1000      # yalnızca TX1 isteği
            kind, msg = p.message(url)
            ok = url.rstrip("/").endswith("/patient/appointments") and kind == "success"
            results[i] = (p, ok, msg, ms)
        except Exception as e:          # ağ hatası vb.
            results[i] = (p, False, f"İstek hatası: {e}", (time.perf_counter() - t0) * 1000)

    threads = [threading.Thread(target=attempt, args=(i, p)) for i, p in enumerate(patients)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    for p, ok, msg, ms in sorted(results, key=lambda r: r[3]):
        print(f"  {'COMMIT  ' if ok else 'ROLLBACK'}  {ms:7.1f} ms  {p.email:<28} {msg}")

    # --- Doğrulama (veritabanından) ----------------------------------------------
    winners = [r for r in results if r[1]]
    active = sql(args.db, f"""
        SELECT a.appointment_id || '|' || p.email FROM Appointment a JOIN Person p ON p.person_id = a.patient_id
         WHERE a.slot_id = {int(args.slot)} AND a.status <> 'IPTAL'""")
    available = sql(args.db, f"SELECT is_available FROM DoctorSchedule WHERE slot_id = {int(args.slot)}")[0]
    print(f"\nSonuç: {len(winners)} COMMIT, {len(results) - len(winners)} ROLLBACK")
    print(f"Veritabanı: slottaki aktif randevu = {len(active)}, is_available = {available}")
    passed = len(winners) == 1 and len(active) == 1 and available == "f" \
        and active[0].split("|")[1] == winners[0][0].email
    print("DOĞRU: slota tek bir randevu verildi." if passed else "HATA: beklenen sonuç değil!")

    # --- Temizlik: kazanan, randevusunu TX2 ile iptal eder --------------------------
    if passed and not args.keep:
        appt_id = int(active[0].split("|")[0])
        winner = winners[0][0]
        _, msg = winner.message(winner.post(f"/patient/appointments/{appt_id}/cancel"))
        print(f"\nTemizlik (TX2): {msg}")
        available = sql(args.db, f"SELECT is_available FROM DoctorSchedule WHERE slot_id = {int(args.slot)}")[0]
        print(f"Slot yeniden boş mu: {'evet' if available == 't' else 'HAYIR'}")
    elif passed:
        print(f"\n--keep: randevu bırakıldı ({winners[0][0].email}).")
    print("\nUygulama konsolunda BEGIN / COMMIT / ROLLBACK [Randevu alma (TX1)] satırlarına bakın.")
    sys.exit(0 if passed else 1)


if __name__ == "__main__":
    main()
