-- =========================================================
-- BIL372 şema v3 — View'lar
-- setup.sql tarafından 02_indexes.sql'den sonra çalıştırılır.
--
-- Kurallar:
--   * Herkes yalnızca kendi modülünün bölümüne yazar. Farklı satırlara yazıldığı için
--     PR'lar birleşirken git çakışması çıkmaz.
--   * Adlandırma: v_<anlamlı_ad>, snake_case (ör. v_appointment_detail).
--   * CREATE OR REPLACE VIEW kullanılır; dosya tekrar çalıştırılabilir kalır.
--   * Her view WITH (security_invoker = true) ile oluşturulur:
--       CREATE OR REPLACE VIEW v_ornek WITH (security_invoker = true) AS ...
--     Böylece view, sorguyu yapan rolün yetkileriyle çalışır ve tablolardaki RLS
--     politikaları view üzerinden okurken de geçerli olur (PostgreSQL 15+).
--     Bu ayar olmadan view, sahibinin (kurulumu yapan superuser) yetkileriyle
--     çalışır ve RLS'yi atlar.
--   * Her view'ın üstüne kısa bir yorum: ne gösterir, hangi sayfa/rol kullanır.
--   * View'lar satır filtresi içermez ("hasta yalnızca kendi kayıtlarını görür" yok).
--     Satır düzeyi kısıtlar ve GRANT/REVOKE 04_roles.sql'dedir (İpek): roller ve RLS.
--     Uygulama superuser ile bağlandığı için RLS'den etkilenmez; "kendi kaydı" kısıtı
--     sayfa sorgusunda PreparedStatement ile konur (ör. WHERE patient_id = ?).
--   * Bir view başka bir modülün view'ını kullanıyorsa, kullanılan view dosyada
--     daha yukarıda tanımlı olmalıdır (bölüm sırası: Randevu → Muayene → Tahlil).
-- =========================================================


-- ---------- Randevu (Zeynep) ----------


-- ---------- Muayene / Tanı / Reçete (Delfin) ----------


-- ---------- Tahlil / Paylaşım (İpek) ----------
