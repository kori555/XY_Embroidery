package stick.io;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Schreibt eine Datei ganz oder gar nicht.
 *
 * <p>Erst in eine Zwischendatei im selben Ordner, dann umbenennen: Ein Abbruch
 * mitten im Schreiben hinterlässt nie eine halbe Stickdatei unter dem Zielnamen,
 * und jeder Fehler kommt als {@link IOException} beim Aufrufer an (der alte
 * Exporter hat Fehler verschluckt). Der Dateiname wird genau so verwendet, wie er
 * übergeben wurde — auch die Groß-/Kleinschreibung der Endung.</p>
 *
 * <p>Die Zwischendatei wird normal angelegt (nicht mit {@code createTempFile}),
 * damit die fertige Datei die üblichen Rechte bekommt und nicht nur für den
 * Besitzer lesbar ist. Eine schreibgeschützte Zieldatei wird nicht ersetzt,
 * obwohl das Umbenennen es technisch erlauben würde.</p>
 */
final class AtomicFile {

    private static final AtomicLong COUNTER = new AtomicLong();

    private AtomicFile() {
    }

    static void write(Path file, byte[] data) throws IOException {
        Path target = file.toAbsolutePath();
        if (Files.isDirectory(target)) {
            throw new IOException("das Ziel ist ein Ordner");
        }
        if (Files.exists(target) && !Files.isWritable(target)) {
            throw new IOException("die Datei ist schreibgeschützt");
        }
        Path dir = target.getParent();
        Files.createDirectories(dir);
        Path tmp = create(dir, data);
        try {
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Legt eine neue, versteckte Zwischendatei an; bei einem Namenskonflikt der nächste Name.
     * Der Name ist kurz und hängt nicht vom Ziel ab — sonst scheiterte ein langer, aber
     * gültiger Zielname (bis 255 Zeichen) an der Länge der Zwischendatei.
     */
    private static Path create(Path dir, byte[] data) throws IOException {
        String prefix = ".stk-" + ProcessHandle.current().pid() + "-";
        while (true) {
            Path tmp = dir.resolve(prefix + COUNTER.incrementAndGet() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                out.write(data);
                return tmp;
            } catch (FileAlreadyExistsException e) {
                continue;
            } catch (IOException e) {
                Files.deleteIfExists(tmp);
                throw e;
            }
        }
    }
}
