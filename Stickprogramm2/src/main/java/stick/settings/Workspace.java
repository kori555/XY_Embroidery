package stick.settings;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Wo das Programm liegt und was daneben steht.
 *
 * <p>Der Arbeitsordner (bei dir {@code ~/Desktop/Projekte/sticken}) enthält das
 * Stickprogramm, das Stick-Backend und die Stickdateien nebeneinander. Er wird aus dem
 * Ort des Programms selbst bestimmt — {@code …/Stickprogramm2/build/Stickprogramm.jar}
 * oder beim Entwickeln {@code …/Stickprogramm2/build/classes} —, nicht aus einem festen
 * Pfad. So stimmt er auch, nachdem der Ordner verschoben wurde.</p>
 */
public final class Workspace {

    /** Üblicher Arbeitsordner, falls das Programm nicht aus seinem Projektordner läuft. */
    public static final Path USUAL = Paths.get(System.getProperty("user.home"), "Desktop", "Projekte", "sticken");

    private Workspace() {
    }

    /**
     * Der Projektordner des Stickprogramms ({@code Stickprogramm2}), oder {@code null},
     * wenn das Programm nicht aus ihm heraus läuft (etwa aus einer Kopie der Klassen).
     */
    public static Path programDir() {
        try {
            Path code = Paths.get(Workspace.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            // Jar und Klassenordner liegen beide in build/: zwei Ebenen höher ist der Projektordner.
            Path build = code.toAbsolutePath().normalize().getParent();
            Path dir = build == null ? null : build.getParent();
            return dir != null && Files.isRegularFile(dir.resolve("build.sh")) ? dir : null;
        } catch (URISyntaxException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Der Arbeitsordner: der Ordner über dem Projektordner, sonst {@link #USUAL}, wenn es
     * ihn gibt; {@code null}, wenn beides nicht zutrifft.
     */
    public static Path root() {
        Path program = programDir();
        if (program != null && program.getParent() != null) {
            return program.getParent();
        }
        return Files.isDirectory(USUAL) ? USUAL : null;
    }
}
