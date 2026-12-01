# 8. Referanslar

> Ortak bölüm. [1]–[3] Bölüm 1 ve 2'de metin içinde atıf yapılan kaynaklardır; numaraları
> değiştirilmemelidir. Diğerleri tasarım ve uygulamada fiilen yararlanılan kitap, standart ve
> resmî dokümanlardır. Bütün bağlantılar 01.12.2026'da açılarak kontrol edildi (erişim tarihi).

## Alan ve mevcut sistemler

[1] NTV / Anadolu Ajansı, "MHRS ile 15 yılda 2 milyar randevu", 23.03.2025.
https://www.ntv.com.tr/turkiye/mhrs-ile-15-yilda-2-milyar-randevu,AtQaS2FZvU-TwHc8Xnmyqw

[2] T.C. Sağlık Bakanlığı, *e-Nabız Mobil Uygulama (iOS) Kullanım Kılavuzu*.
https://www.enabiz.gov.tr/document/IOSKILAVUZ.pdf

[3] Sözcü, "Uzmanlar uyardı: Muayeneye gitmeyecekseniz, iptal ettirin", 30.11.2022.
https://www.sozcu.com.tr/son-dakika-uzmanlar-uyardi-muayeneye-gitmeyecekseniz-iptal-ettirin-wp7508915

[4] World Health Organization, *ICD-10: International Statistical Classification of Diseases and
Related Health Problems, 10th Revision* (2019 sürümü). https://icd.who.int/browse10/2019/en
(`IcdCode` katalog tablosundaki tanı kodları ve adları.)

## Ders ve veritabanı kuramı

[5] TOBB ETÜ Bilgisayar Mühendisliği, *BIL372 Veritabanı Sistemleri Dönem Projesi Tanımı*
(`docs/Proje_Tanimi.pdf`).

[6] D. Kütükcü, Z. Sarılar, İ. Atak, *BIL372 Dönem Projesi Ara Raporu: MHRS + e-Nabız Esinli Kişisel
Sağlık ve Randevu Sistemi*, TOBB ETÜ, 20.10.2026 (`docs/BIL372_Ara_Rapor1.pdf`).

[7] R. Elmasri, S. B. Navathe, *Fundamentals of Database Systems*, 7. baskı, Addison-Wesley
(Pearson), 2016. Ders izlencesindeki ana ders kitabıdır.
(EER gösterimi, ER/EER → ilişkisel eşleme algoritması, fonksiyonel bağımlılıklar ve normal
formlar.)

## PostgreSQL

[8] The PostgreSQL Global Development Group, *PostgreSQL 16 Documentation*.
https://www.postgresql.org/docs/16/ — projede özellikle şu bölümlerden yararlanıldı:

- [8a] 5.8 Row Security Policies (RLS). https://www.postgresql.org/docs/16/ddl-rowsecurity.html
- [8b] 11.8 Partial Indexes. https://www.postgresql.org/docs/16/indexes-partial.html
- [8c] 13.2 Transaction Isolation ve 13.3 Explicit Locking (`SELECT ... FOR UPDATE / FOR SHARE`).
  https://www.postgresql.org/docs/16/transaction-iso.html ·
  https://www.postgresql.org/docs/16/explicit-locking.html
- [8d] 14.1 Using EXPLAIN. https://www.postgresql.org/docs/16/using-explain.html
- [8e] 14.4 Populating a Database (COPY kullanımı, indeksleri yüklemeden sonra kurmak).
  https://www.postgresql.org/docs/16/populate.html
- [8f] SQL komutları: COPY, CREATE VIEW (`security_invoker`), GRANT/REVOKE, CREATE POLICY,
  CREATE TRIGGER. https://www.postgresql.org/docs/16/sql-commands.html
- [8g] 43.10 PL/pgSQL Trigger Functions. https://www.postgresql.org/docs/16/plpgsql-trigger.html
- [8h] 3.5 Window Functions. https://www.postgresql.org/docs/16/tutorial-window.html

[9] PostgreSQL JDBC Driver (pgJDBC) Documentation. https://jdbc.postgresql.org/documentation/

## Uygulama

[10] Oracle, *The Java Tutorials: JDBC Database Access*, "Using Prepared Statements" ve "Using
Transactions". https://docs.oracle.com/javase/tutorial/jdbc/basics/prepared.html ·
https://docs.oracle.com/javase/tutorial/jdbc/basics/transactions.html

[11] Spring Boot Reference Documentation (3.5). https://docs.spring.io/spring-boot/3.5/index.html

[12] Thymeleaf Documentation. https://www.thymeleaf.org/documentation.html

[13] OWASP, *SQL Injection Prevention Cheat Sheet*.
https://cheatsheetseries.owasp.org/cheatsheets/SQL_Injection_Prevention_Cheat_Sheet.html

[14] K. Moriarty (Ed.), B. Kaliski, A. Rusch, *PKCS #5: Password-Based Cryptography Specification
Version 2.1*, RFC 8018, IETF, 2017. https://www.rfc-editor.org/rfc/rfc8018
(Şifre özetlemede kullanılan PBKDF2.)

## Araçlar

[15] Python Software Foundation, *Python 3 Documentation* (`csv`, `random` modülleri; sentetik veri
üretimi). https://docs.python.org/3/

[16] Graphviz Documentation (EER ve ilişkisel şema diyagramlarının yerleşimi).
https://graphviz.org/documentation/

[17] draw.io (diyagramların düzenlenebilir sürümleri). https://www.drawio.com/
