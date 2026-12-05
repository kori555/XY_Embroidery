package stick.settings;

/** Wie das Bild in Garnfarben zerlegt wird. */
public enum ColorMode {
    AUTO("auto", "Automatisch"),
    MONO("mono", "Einfarbig"),
    MULTI("multi", "Mehrfarbig");

    public final String key;
    public final String label;

    ColorMode(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public static ColorMode fromKey(String key) {
        for (ColorMode m : values()) {
            if (m.key.equalsIgnoreCase(key) || m.name().equalsIgnoreCase(key)) {
                return m;
            }
        }
        throw new IllegalArgumentException("Unbekannter Farbmodus „" + key + "“");
    }

    @Override
    public String toString() {
        return label;
    }
}
