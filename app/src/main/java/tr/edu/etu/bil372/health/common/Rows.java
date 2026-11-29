package tr.edu.etu.bil372.health.common;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sorgu sonucunu şablonda kullanılabilecek satır listesine çevirir.
 * Her satır, sütun adı (SELECT'teki ad ya da AS ile verilen takma ad) -> değer eşlemesidir;
 * şablonda ${row.sutun_adi} ile okunur.
 */
public final class Rows {

    private Rows() {}

    /** PreparedStatement'ı çalıştırır, en fazla {@code limit} satır döndürür. */
    public static List<Map<String, Object>> list(PreparedStatement ps, int limit) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            return read(rs, limit);
        }
    }

    public static List<Map<String, Object>> list(PreparedStatement ps) throws SQLException {
        return list(ps, Integer.MAX_VALUE);
    }

    /** Tek satır beklenen sorgular için; satır yoksa null. */
    public static Map<String, Object> one(PreparedStatement ps) throws SQLException {
        List<Map<String, Object>> rows = list(ps, 1);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static List<Map<String, Object>> read(ResultSet rs, int limit) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rows.size() < limit && rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                row.put(md.getColumnLabel(i), rs.getObject(i));
            }
            rows.add(row);
        }
        return rows;
    }
}
