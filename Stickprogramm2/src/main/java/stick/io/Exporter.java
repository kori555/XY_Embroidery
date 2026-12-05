package stick.io;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.settings.Machine;

/**
 * Speichert einen Plan im Format, das die Dateiendung angibt.
 *
 * <p>Fehler: unbekannte Endung oder leeres Muster → {@link IllegalArgumentException},
 * Schreibfehler → {@link IOException}, beide mit deutscher Meldung für den Nutzer.
 * Eine {@link IllegalStateException} der Schreiber bedeutet einen Planungsfehler
 * (z.&nbsp;B. ein zu langer Stich) und wird durchgereicht.</p>
 */
public final class Exporter {

    /** Ein Dateiformat mit Bezeichnung für die Oberfläche. */
    public record Format(String extension, String label, boolean carriesColor) {
    }

    /** Alle Formate; das erste ist die Vorgabe. */
    public static final List<Format> FORMATS = List.of(
            new Format("dst", "Tajima DST — für die eigene Maschine (empfohlen)", false),
            new Format("exp", "Melco EXP — für andere Stickmaschinen", false),
            new Format("pes", "Brother PES — für Brother-Maschinen (Farben aus der Brother-Palette)", true),
            new Format("jef", "Janome JEF — für Janome-Maschinen (Farben aus der Janome-Palette)", true),
            new Format("svg", "SVG — Vektorbild der Stiche zum Ansehen", true),
            new Format("png", "PNG — Vorschaubild wie gestickt", true));

    /** Maßstab der PNG-Ausgabe: 10 Pixel je mm, das Bild aber höchstens so lang. */
    static final int PNG_MAX_SIDE = 4000;

    private Exporter() {
    }

    public static Format defaultFormat() {
        return FORMATS.get(0);
    }

    /** Format zur Dateiendung (Groß-/Kleinschreibung egal); {@code null}, wenn unbekannt. */
    public static Format formatFor(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        for (Format f : FORMATS) {
            if (f.extension().equals(ext)) {
                return f;
            }
        }
        return null;
    }

    /** „dst, exp, pes, jef, svg, png“ für Meldungen und Hilfe. */
    public static String supportedExtensions() {
        return FORMATS.stream().map(Format::extension).collect(Collectors.joining(", "));
    }

    /** Wie {@link #write(Plan, Path, DstOptions, Machine)} mit Standard-DST-Einstellungen und ohne Prüfung. */
    public static List<String> write(Plan plan, Path file) throws IOException {
        return write(plan, file, DstOptions.defaults(), null);
    }

    /**
     * Schreibt die Datei und liefert Hinweise für den Nutzer (deutsch).
     *
     * @param machine wenn gesetzt, wird eine DST-Datei danach mit {@link DstCheck}
     *                aus Sicht des Backends geprüft; gefundene Probleme stehen in den Hinweisen
     */
    public static List<String> write(Plan plan, Path file, DstOptions dst, Machine machine) throws IOException {
        Format format = formatFor(file);
        if (format == null) {
            throw new IllegalArgumentException("Unbekanntes Dateiformat „" + file.getFileName()
                    + "“. Möglich sind: " + supportedExtensions() + ".");
        }
        if (plan.isEmpty()) {
            throw new IllegalArgumentException("Das Muster enthält keine Stiche — es gibt nichts zu speichern.");
        }
        List<String> notes = new ArrayList<>();
        try {
            switch (format.extension()) {
                case "dst" -> DstWriter.write(plan, file, dst);
                case "exp" -> ExpWriter.write(plan, file);
                case "pes" -> PesWriter.write(plan, file);
                case "jef" -> JefWriter.write(plan, file);
                case "svg" -> SvgWriter.write(plan, file);
                default -> AtomicFile.write(file, PngRenderer.png(PngRenderer.render(plan, pngScale(plan),
                        RenderOptions.defaults())));
            }
        } catch (IOException e) {
            throw new IOException("Die Datei „" + file.getFileName() + "“ konnte nicht gespeichert werden: "
                    + reason(e) + ".", e);
        }
        int changes = count(plan.stitches, StitchList.COLOR_CHANGE);
        if (!format.carriesColor() && changes > 0) {
            notes.add(String.format(Locale.GERMANY,
                    "%s speichert keine Garnfarben. Die %d Farbwechsel stehen als Stopp in der Datei; "
                            + "welches Garn wann kommt, zeigt die Vorschau.",
                    format.extension().toUpperCase(Locale.ROOT), changes));
        }
        if (format.extension().equals("pes") || format.extension().equals("jef")) {
            notes.add(format.extension().toUpperCase(Locale.ROOT) + " kennt nur die Garne der "
                    + (format.extension().equals("pes") ? "Brother" : "Janome")
                    + "-Palette; jede Farbe wurde auf den nächstliegenden Ton gesetzt.");
        }
        if (format.extension().equals("dst") && machine != null) {
            DstCheck.Report r = DstCheck.analyze(file, machine);
            notes.addAll(r.problems);
            notes.add(String.format(Locale.GERMANY,
                    "DST geprüft: %d Einstiche, %d Farbwechsel, %d Schneide-Pausen, %.1f × %.1f mm, "
                            + "etwa %d min Nähzeit ohne Pausen.",
                    r.needles, r.colorChanges, r.trims, r.widthMm, r.heightMm, Math.round(r.seconds / 60)));
        }
        return notes;
    }

    /** Pixel je mm für die PNG-Ausgabe. */
    static double pngScale(Plan plan) {
        double[] b = plan.stitches.bounds();
        double longest = Math.max(b[2] - b[0], b[3] - b[1]) + 2 * RenderOptions.defaults().marginMm;
        return Math.min(10.0, PNG_MAX_SIDE / longest);
    }

    private static int count(StitchList s, byte cmd) {
        int k = 0;
        for (int i = 0; i < s.size(); i++) {
            if (s.cmd(i) == cmd) {
                k++;
            }
        }
        return k;
    }

    /** Kurzer deutscher Grund für die Fehlermeldung; das Betriebssystem liefert nur englische Texte. */
    static String reason(IOException e) {
        if (e instanceof AccessDeniedException) {
            return "keine Schreibrechte";
        }
        if (e instanceof NoSuchFileException) {
            return "Ordner nicht gefunden";
        }
        if (e instanceof FileAlreadyExistsException || e instanceof NotDirectoryException) {
            String f = ((FileSystemException) e).getFile();
            return f == null ? "ein Teil des Pfads ist eine Datei, kein Ordner"
                    : "„" + Path.of(f).getFileName() + "“ ist eine Datei, kein Ordner";
        }
        if (e instanceof FileSystemException fse && fse.getReason() != null) {
            String r = fse.getReason().toLowerCase(Locale.ROOT);
            if (r.contains("read-only")) {
                return "das Laufwerk ist schreibgeschützt";
            }
            if (r.contains("no space")) {
                return "kein Platz mehr auf dem Laufwerk";
            }
            if (r.contains("permission") || r.contains("not permitted")) {
                return "keine Schreibrechte";
            }
            return fse.getReason();
        }
        return e.getMessage();
    }
}
