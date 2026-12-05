package stick.testkit;

import stick.settings.Workspace;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Wo die Tests ihre Dateien finden — ohne festen Pfad, damit sie auch nach dem
 * Verschieben des Ordners laufen.
 */
public final class TestFiles {

    private TestFiles() {
    }

    /**
     * Projektordner {@code Stickprogramm2}: {@code -Dstick.root=…}, sonst aus dem Ort der
     * Klassen ({@link Workspace#programDir()}), sonst das Arbeitsverzeichnis.
     */
    public static Path root() {
        String prop = System.getProperty("stick.root");
        if (prop != null) {
            return Paths.get(prop);
        }
        Path dir = Workspace.programDir();
        return dir != null ? dir : Paths.get("").toAbsolutePath();
    }

    /** Testbild aus {@code samples/}. */
    public static Path sample(String name) {
        return root().resolve("samples").resolve(name);
    }

    /** Echte Stickdatei aus {@code ../muster_daten} (nur lesen). */
    public static Path muster(String name) {
        return root().toAbsolutePath().getParent().resolve("muster_daten").resolve(name);
    }

    /**
     * Ordner für Prüfbilder eines Testbausteins: {@code -D<property>=…}, sonst
     * {@code build/test-debug/<name>} im Projekt.
     */
    public static Path debugDir(String property, String name) {
        String prop = System.getProperty(property);
        return prop != null ? Paths.get(prop) : root().resolve("build").resolve("test-debug").resolve(name);
    }
}
