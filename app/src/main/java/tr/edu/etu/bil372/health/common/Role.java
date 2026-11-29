package tr.edu.etu.bil372.health.common;

/** Person.role değerleri ve her rolün URL öneki. */
public enum Role {
    HASTA("/patient", "Hasta"),
    DOKTOR("/doctor", "Doktor"),
    ADMIN("/admin", "Yönetici");

    private final String pathPrefix;
    private final String label;

    Role(String pathPrefix, String label) {
        this.pathPrefix = pathPrefix;
        this.label = label;
    }

    public String pathPrefix() { return pathPrefix; }
    public String label() { return label; }

    public static Role forPath(String path) {
        for (Role r : values()) {
            if (path.equals(r.pathPrefix) || path.startsWith(r.pathPrefix + "/")) return r;
        }
        return null;
    }
}
