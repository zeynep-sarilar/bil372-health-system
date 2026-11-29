-- =========================================================
-- BIL372 şema v3 — View'lar
-- setup.sql tarafından 02_indexes.sql'den sonra çalıştırılır.
--
-- Kurallar:
--   * Herkes yalnızca kendi modülünün bölümüne yazar. Farklı satırlara yazıldığı için
--     PR'lar birleşirken git çakışması çıkmaz.
--   * Adlandırma: v_<anlamlı_ad>, snake_case (ör. v_appointment_detail).
--   * CREATE OR REPLACE VIEW kullanılır; dosya tekrar çalıştırılabilir kalır.
--   * Her view'ın üstüne kısa bir yorum: ne gösterir, hangi sayfa/rol kullanır.
--   * Satır düzeyi erişim kısıtları ("hasta yalnızca kendi kayıtlarını görür") ve
--     GRANT/REVOKE 04_roles.sql'dedir (İpek). Bir view bu kuralı kendi içinde
--     uyguluyorsa yorumunda belirtilir.
--   * Bir view başka bir modülün view'ını kullanıyorsa, kullanılan view dosyada
--     daha yukarıda tanımlı olmalıdır (bölüm sırası: Randevu → Muayene → Tahlil).
-- =========================================================


-- ---------- Randevu (Zeynep) ----------


-- ---------- Muayene / Tanı / Reçete (Delfin) ----------


-- ---------- Tahlil / Paylaşım (İpek) ----------
