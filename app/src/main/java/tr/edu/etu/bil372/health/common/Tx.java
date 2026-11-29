package tr.edu.etu.bil372.health.common;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Düz JDBC ile açık transaction yönetimi.
 *
 * <pre>
 *   setAutoCommit(false)  ->  BEGIN
 *   commit()              ->  COMMIT
 *   rollback()            ->  ROLLBACK   (iş sırasında herhangi bir hata olursa)
 * </pre>
 *
 * Spring'in @Transactional'ı bilerek kullanılmıyor: transaction sınırları kodda
 * açıkça görünsün ve raporda/demoda anlatılabilsin. Her BEGIN/COMMIT/ROLLBACK
 * konsola loglanır.
 *
 * Kullanım:
 * <pre>
 *   int id = tx.run("Randevu alma", conn -> {
 *       // SELECT ... FOR UPDATE, UPDATE, INSERT ...
 *       return yeniId;
 *   });
 * </pre>
 * İş içinde {@link UserException} fırlatmak da ROLLBACK yapar; mesajı kullanıcıya gösterilir.
 */
@Component
public class Tx {

    private static final Logger log = LoggerFactory.getLogger(Tx.class);

    @FunctionalInterface
    public interface Work<T> {
        T apply(Connection conn) throws SQLException;
    }

    private final DataSource dataSource;

    public Tx(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Varsayılan yalıtım düzeyiyle (PostgreSQL: READ COMMITTED) transaction. */
    public <T> T run(String name, Work<T> work) throws SQLException {
        return run(name, Connection.TRANSACTION_READ_COMMITTED, work);
    }

    /** Yalıtım düzeyi seçilerek transaction (ör. Connection.TRANSACTION_SERIALIZABLE). */
    public <T> T run(String name, int isolation, Work<T> work) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setTransactionIsolation(isolation);
            conn.setAutoCommit(false);
            log.info("BEGIN    [{}]", name);
            try {
                T result = work.apply(conn);
                conn.commit();
                log.info("COMMIT   [{}]", name);
                return result;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                log.warn("ROLLBACK [{}] sebep: {}", name, e.getMessage());
                throw e;
            } finally {
                conn.setAutoCommit(true);   // bağlantı havuza temiz dönsün
            }
        }
    }

    /** Transaction gerektirmeyen tek sorguluk okumalar için (autocommit açık). */
    public <T> T read(Work<T> work) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return work.apply(conn);
        }
    }
}
