package stick.settings;

/** Rand, der nach der Füllung einer Fläche gestickt wird. */
public enum OutlineType {
    NONE("none", "Kein Rand"),
    RUN("run", "Laufstich"),
    TRIPLE("triple", "Dreifachstich"),
    SATIN("satin", "Satinrand");

    public final String key;
    public final String label;

    OutlineType(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public static OutlineType fromKey(String key) {
        for (OutlineType t : values()) {
            if (t.key.equalsIgnoreCase(key) || t.name().equalsIgnoreCase(key)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unbekannter Rand „" + key + "“");
    }

    @Override
    public String toString() {
        return label;
    }
}
