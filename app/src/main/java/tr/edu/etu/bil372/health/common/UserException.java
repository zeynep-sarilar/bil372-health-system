package tr.edu.etu.bil372.health.common;

/**
 * Kullanıcıya gösterilecek bir iş kuralı hatası (ör. "Bu slot artık dolu").
 * Tx.run içinde fırlatılırsa transaction ROLLBACK edilir.
 */
public class UserException extends RuntimeException {
    public UserException(String message) {
        super(message);
    }
}
