package stick.settings;

/** Wie das Motiv in ein fest vorgegebenes Format gelegt wird (nur ohne festes Seitenverhältnis). */
public enum FitMode {
    CONTAIN("contain", "Einpassen"),
    COVER("cover", "Ausfüllen"),
    STRETCH("stretch", "Strecken");

    public final String key;
    public final String label;

    FitMode(String key, String label) {
        this.key = key;
        this.label = label;
    }

    public static FitMode fromKey(String key) {
        for (FitMode m : values()) {
            if (m.key.equalsIgnoreCase(key) || m.name().equalsIgnoreCase(key)) {
                return m;
            }
        }
        throw new IllegalArgumentException("Unbekannte Einpassung „" + key + "“");
    }

    @Override
    public String toString() {
        return label;
    }
}
