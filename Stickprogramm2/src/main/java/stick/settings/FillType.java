package stick.settings;

/**
 * Stichart einer Farbebene.
 *
 * <p>Die Schlüssel ({@link #key}) stehen in Profilen und in der Oberfläche; sie
 * dürfen sich nicht mehr ändern.</p>
 */
public enum FillType {
    AUTO("auto", "Automatisch",
            "Wählt je Fläche selbst: dünne Linien als Mittellinie, schmale Streifen als Satin, "
                    + "breite Flächen als Tatami-Füllung.", true),
    TATAMI("tatami", "Tatami (parallel)",
            "Gerade Reihen im eingestellten Winkel, Einstiche versetzt — die ruhige Standardfüllung.", true),
    CROSS("cross", "Kreuz",
            "Zwei Tatami-Lagen in zwei Winkeln übereinander. Dichter und textiler, braucht mehr Stiche.", true),
    WAVE("wave", "Wellen",
            "Tatami-Reihen, die in sanften Wellen laufen.", true),
    ZIGZAG("zigzag", "Zickzack",
            "Tatami-Reihen im Zickzack — ein kantiges Fischgrat-Muster.", true),
    NOISE("noise", "Fluss (Perlin)",
            "Reihen, die wie gekämmtes Fell einem ruhigen Zufallsfeld folgen.", true),
    CONCENTRIC("concentric", "Konzentrisch",
            "Folgt der Kontur nach innen, Ring um Ring. Betont die Form.", true),
    SPIRAL("spiral", "Spirale",
            "Eine durchgehende Doppelspirale je Fläche (Fermat-Spirale), ohne sichtbare Ansätze.", true),
    SATIN("satin", "Satin",
            "Glänzende Stiche quer über schmale Streifen von Rand zu Rand. Für Schrift und Ränder.", true),
    CENTERLINE("centerline", "Mittellinie",
            "Eine Laufstichlinie auf der Mitte dünner Striche — für Strichzeichnungen.", false),
    OUTLINE("outline", "Nur Kontur",
            "Nur der Umriss als Laufstich, die Fläche bleibt frei.", false),
    NONE("none", "Nicht sticken",
            "Diese Farbe wird ausgelassen.", false);

    public final String key;
    public final String label;
    public final String hint;
    /** Deckt die Stichart die Fläche dicht ab (versteckt sie Faden darunter)? */
    public final boolean covers;

    FillType(String key, String label, String hint, boolean covers) {
        this.key = key;
        this.label = label;
        this.hint = hint;
        this.covers = covers;
    }

    /** Benutzt die Stichart einen Reihenwinkel? */
    public boolean usesAngle() {
        return this == TATAMI || this == CROSS || this == WAVE || this == ZIGZAG || this == NOISE || this == AUTO;
    }

    public static FillType fromKey(String key) {
        for (FillType t : values()) {
            if (t.key.equalsIgnoreCase(key) || t.name().equalsIgnoreCase(key)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unbekannte Stichart „" + key + "“");
    }

    @Override
    public String toString() {
        return label;
    }
}
