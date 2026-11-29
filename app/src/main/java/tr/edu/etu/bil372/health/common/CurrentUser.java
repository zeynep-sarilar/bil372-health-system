package tr.edu.etu.bil372.health.common;

import java.io.Serializable;

/** Oturum açmış kullanıcı. HttpSession'da "currentUser" anahtarıyla saklanır. */
public record CurrentUser(int personId, String fullName, Role role) implements Serializable {

    public static final String SESSION_KEY = "currentUser";
}
