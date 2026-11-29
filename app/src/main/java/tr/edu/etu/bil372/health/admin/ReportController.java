package tr.edu.etu.bil372.health.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tr.edu.etu.bil372.health.common.Rows;
import tr.edu.etu.bil372.health.common.SqlErrors;
import tr.edu.etu.bil372.health.common.Tx;

/**
 * Yönetici: Raporlar (/admin/reports). Sahibi: İpek.
 *
 * Analitik sorgular Java koduna kopyalanmaz; db/queries/q*.sql dosyaları okunup olduğu gibi
 * çalıştırılır. Böylece raporda, psql'de ve ekranda aynı sorgu metni kullanılır; yeni bir
 * sorgu dosyası (ör. q3_...) eklendiğinde ekranda kendiliğinden görünür.
 *
 * Güvenlik: Çalıştırılacak dosya kullanıcıdan gelen bir yol değildir; yalnızca klasördeki
 * dosyaların listesinden ADIYLA seçilir (path traversal yok). Dosyalar repodaki sabit
 * sorgulardır, kullanıcı girdisi içermez.
 *
 * Klasör: app.queries-dir ayarı verilmemişse uygulama repo kökünden ya da app/ klasöründen
 * başlatılmış olabileceği için db/queries ve ../db/queries denenir.
 */
@Controller
public class ReportController {

    private static final int MAX_ROWS = 500;

    private final Tx tx;
    private final String configuredDir;

    public ReportController(Tx tx, @Value("${app.queries-dir:}") String configuredDir) {
        this.tx = tx;
        this.configuredDir = configuredDir;
    }

    /** Bir sorgu dosyası: dosya adı, başlık (ilk "-- Q..." satırı), açıklama ve SQL metni. */
    public record Query(String file, String title, String description, String sql) {}

    @GetMapping("/admin/reports")
    public String reports(@RequestParam(required = false) String q, Model model) {
        List<Query> queries;
        try {
            queries = loadQueries();
        } catch (IOException e) {
            model.addAttribute("error", "Sorgu klasörü okunamadı: " + e.getMessage());
            model.addAttribute("queries", List.of());
            return "admin/reports";
        }
        model.addAttribute("queries", queries);
        if (queries.isEmpty()) {
            model.addAttribute("error", "db/queries klasöründe sorgu bulunamadı.");
            return "admin/reports";
        }

        Query selected = queries.stream().filter(x -> x.file().equals(q)).findFirst()
                .orElse(q == null ? queries.get(0) : null);
        if (selected == null) {
            model.addAttribute("error", "Böyle bir sorgu yok: " + q);
            return "admin/reports";
        }
        model.addAttribute("selected", selected);

        try {
            long start = System.nanoTime();
            Map<String, Object> result = tx.read(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(selected.sql())) {
                    ps.setQueryTimeout(120);
                    try (ResultSet rs = ps.executeQuery()) {
                        ResultSetMetaData md = rs.getMetaData();
                        List<String> columns = new ArrayList<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) columns.add(md.getColumnLabel(i));
                        List<Map<String, Object>> rows = Rows.read(rs, MAX_ROWS);
                        boolean truncated = rs.next();
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("columns", columns);
                        r.put("rows", rows);
                        r.put("truncated", truncated);
                        return r;
                    }
                }
            });
            model.addAttribute("columns", result.get("columns"));
            model.addAttribute("rows", result.get("rows"));
            model.addAttribute("truncated", result.get("truncated"));
            model.addAttribute("elapsedMs", (System.nanoTime() - start) / 1_000_000);
        } catch (Exception e) {
            model.addAttribute("error", SqlErrors.message(e));
        }
        model.addAttribute("maxRows", MAX_ROWS);
        return "admin/reports";
    }

    private Path queriesDir() {
        List<Path> candidates = new ArrayList<>();
        if (configuredDir != null && !configuredDir.isBlank()) candidates.add(Path.of(configuredDir));
        candidates.add(Path.of("db", "queries"));
        candidates.add(Path.of("..", "db", "queries"));
        return candidates.stream().filter(Files::isDirectory).findFirst().orElse(candidates.get(0));
    }

    private List<Query> loadQueries() throws IOException {
        Path dir = queriesDir();
        if (!Files.isDirectory(dir)) return List.of();
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().matches("q\\d+_.*\\.sql"))
                     .sorted().toList();
        }
        List<Query> result = new ArrayList<>();
        for (Path f : files) {
            String sql = Files.readString(f, StandardCharsets.UTF_8);
            result.add(new Query(f.getFileName().toString(), title(sql, f), description(sql), sql));
        }
        return result;
    }

    /** Başlık: dosyadaki ilk "-- Q<n> — ..." satırı. */
    private static String title(String sql, Path f) {
        return sql.lines().map(String::trim)
                .filter(l -> l.matches("--\\s*Q\\d+.*"))
                .map(l -> l.replaceFirst("^--\\s*", ""))
                .findFirst().orElse(f.getFileName().toString());
    }

    /** Açıklama: başlık bloğundaki "Soru:" paragrafı (varsa). */
    private static String description(String sql) {
        StringBuilder sb = new StringBuilder();
        boolean inQuestion = false;
        for (String line : sql.lines().toList()) {
            String t = line.trim();
            if (!t.startsWith("--")) break;
            String text = t.replaceFirst("^--\\s?", "").trim();
            if (text.startsWith("Soru:")) {
                inQuestion = true;
                text = text.substring("Soru:".length()).trim();
            } else if (inQuestion && (text.isEmpty() || text.startsWith("=") || text.endsWith(":"))) {
                break;
            }
            if (inQuestion) sb.append(sb.isEmpty() ? "" : " ").append(text);
        }
        return sb.toString();
    }
}
