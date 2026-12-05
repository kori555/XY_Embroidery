package stick.io;

/** Einstellungen für {@link DstWriter}. */
public final class DstOptions {

    /** Name im Dateikopf (LA, höchstens 16 ASCII-Zeichen); {@code null} = Dateiname ohne Endung. */
    public String label;

    /**
     * Y spiegeln. Standard-DST hat +y nach oben (Bild oben = Datei oben). Das Backend
     * zeigt und stickt DST-Dateien gegenüber seinem eigenen PNG-Import gespiegelt;
     * welche Richtung an der Maschine stimmt, entscheidet ein Probestick. Erst danach
     * soll die Oberfläche diese Option anbieten.
     */
    public boolean mirrorY;

    public static DstOptions defaults() {
        return new DstOptions();
    }
}
