package tr.edu.etu.bil372.health.common;

import java.sql.SQLException;

/** Veritabanı hatalarını kullanıcıya gösterilebilir Türkçe mesajlara çevirir (SQLSTATE koduna göre). */
public final class SqlErrors {

    private SqlErrors() {}

    public static String message(Exception e) {
        if (e instanceof UserException) {
            return e.getMessage();
        }
        if (e instanceof SQLException sql && sql.getSQLState() != null) {
            return switch (sql.getSQLState()) {
                case "23505" -> "Bu kayıt zaten var (benzersizlik kısıtı ihlali).";
                case "23503" -> "İlişkili bir kayıt bulunamadı ya da kayıt başka kayıtlarca kullanılıyor.";
                // Trigger'larımız ve CHECK kısıtları 23514 döner; trigger mesajı zaten Türkçe.
                case "23514" -> "Kural ihlali: " + firstLine(sql.getMessage());
                case "23502" -> "Zorunlu bir alan boş bırakıldı.";
                case "40001", "40P01" -> "İşlem eşzamanlı başka bir işlemle çakıştı, lütfen tekrar deneyin.";
                default -> "Veritabanı hatası (" + sql.getSQLState() + "): " + firstLine(sql.getMessage());
            };
        }
        return "Beklenmeyen hata: " + e.getMessage();
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        s = s.replaceFirst("^ERROR: ", "").replaceFirst("^HATA: ", "");
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }
}
