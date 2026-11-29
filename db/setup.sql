-- =========================================================
-- BIL372 — Veritabanını sıfırdan kurar.
-- Kullanım (repo kök dizininden, BOŞ bir veritabanında):
--   psql -U postgres -d bil372 -f db/setup.sql
-- \ir dosya yollarını bu dosyanın bulunduğu klasöre göre çözer.
-- =========================================================

\set ON_ERROR_STOP on

\echo '>> 00_schema.sql'
\ir 00_schema.sql
\echo '>> 01_triggers.sql'
\ir 01_triggers.sql
\echo '>> 02_indexes.sql'
\ir 02_indexes.sql
\echo '>> 03_views.sql'
\ir 03_views.sql
-- Roller, GRANT/REVOKE ve RLS. View'lara yetki verdiği için 03_views.sql'den sonra gelir.
\echo '>> 04_roles.sql'
\ir 04_roles.sql

\echo '>> Kurulum tamam.'
