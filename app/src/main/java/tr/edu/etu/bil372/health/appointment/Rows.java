package tr.edu.etu.bil372.health.appointment;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sorgu yardımcısı: PreparedStatement'ı parametrelerle çalıştırır, her satırı
 * {sütun adı: değer} haritasına çevirir (Thymeleaf'te ${row.sütun} ile okunur).
 * Parametreler her zaman setObject ile bağlanır; kullanıcı girdisi SQL metnine eklenmez
 * (SQL injection'a karşı).
 *
 * visit.Rows ile aynı kalıp; o sınıf paket içi olduğu için randevu modülü kendi kopyasını tutar.
 */
final class Rows {

    private Rows() {}

    static List<Map<String, Object>> list(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prepare(conn, sql, params);
             ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData md = rs.getMetaData();
            List<Map<String, Object>> rows = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int c = 1; c <= md.getColumnCount(); c++) {
                    row.put(md.getColumnLabel(c), rs.getObject(c));
                }
                rows.add(row);
            }
            return rows;
        }
    }

    /** Tek satır; yoksa null. */
    static Map<String, Object> one(Connection conn, String sql, Object... params) throws SQLException {
        List<Map<String, Object>> rows = list(conn, sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** INSERT / UPDATE; etkilenen satır sayısını döndürür. */
    static int update(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = prepare(conn, sql, params)) {
            return ps.executeUpdate();
        }
    }

    private static PreparedStatement prepare(Connection conn, String sql, Object... params) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(sql);
        try {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            return ps;
        } catch (SQLException e) {
            ps.close();   // parametre bağlanamazsa ifade açık kalmasın
            throw e;
        }
    }
}
