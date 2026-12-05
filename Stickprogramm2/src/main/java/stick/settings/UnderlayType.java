package stick.settings;

/** Stützlage unter einer Füllung, in derselben Garnfarbe. */
public enum UnderlayType {
    NONE("none", "Keine"),
    EDGE("edge", "Kantenlauf"),
    FILL("fill", "Flächenunterlage"),
    BOTH("both", "Kante + Fläche");

    public final String key;
    public final String label;

    UnderlayType(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public boolean hasEdge() {
        return this == EDGE || this == BOTH;
    }

    public boolean hasFill() {
        return this == FILL || this == BOTH;
    }

    public static UnderlayType fromKey(String key) {
        for (UnderlayType t : values()) {
            if (t.key.equalsIgnoreCase(key) || t.name().equalsIgnoreCase(key)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unbekannte Unterlage „" + key + "“");
    }

    @Override
    public String toString() {
        return label;
    }
}
