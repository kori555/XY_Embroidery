package stick.io;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.settings.Machine;
import stick.testkit.Check;

public class ExporterTest {

    public ExporterTest() {
    }

    public void testFormatTable() {
        Check.equal("dst", Exporter.defaultFormat().extension(), "DST ist Vorgabe");
        Check.equal("Tajima DST — für die eigene Maschine (empfohlen)", Exporter.defaultFormat().label(), "Beschriftung");
        Check.equal("dst, exp, pes, jef, svg, png", Exporter.supportedExtensions(), "Endungen");
        Check.isFalse(Exporter.formatFor(Path.of("a.DST")).carriesColor(), "DST ohne Farben");
        Check.isTrue(Exporter.formatFor(Path.of("x/y/Muster.Pes")).carriesColor(), "PES mit Farben");
        Check.equal(null, Exporter.formatFor(Path.of("a.txt")), "unbekannt");
        Check.equal(null, Exporter.formatFor(Path.of("dst")), "ohne Endung");
    }

    /** Die Planungsgrenze passt in einen Datensatz jedes Formats. */
    public void testMachineLimitFitsEveryRecord() {
        Check.equal(DstWriter.MAX_RECORD, Machine.MAX_FORMAT_UNITS, "DST ist das engste Format");
        for (int max : new int[] {ExpWriter.MAX_RECORD, JefWriter.MAX_RECORD, PesWriter.MAX_RECORD}) {
            Check.atMost(max, Machine.MAX_FORMAT_UNITS, "EXP/JEF/PES tragen mehr");
        }
    }

    public void testWritesEveryFormatKeepingTheName() throws IOException {
        Path dir = Files.createTempDirectory("export");
        Plan p = IoFixtures.roundtripPlans().get("threads3");
        for (Exporter.Format f : Exporter.FORMATS) {
            Path file = dir.resolve("unter/Muster." + f.extension().toUpperCase());
            List<String> notes = Exporter.write(p, file);
            Check.isTrue(Files.size(file) > 0, f.extension() + " geschrieben");
            try (var files = Files.list(file.getParent())) {
                Check.isTrue(files.anyMatch(q -> q.getFileName().toString()
                        .equals("Muster." + f.extension().toUpperCase())), f.extension() + ": Name wie angegeben");
            }
            if (f.extension().equals("dst")) {
                Check.isTrue(notes.stream().anyMatch(n -> n.contains("keine Garnfarben") && n.contains("2 Farbwechsel")),
                        "Hinweis Farben: " + notes);
                Check.isTrue(DstReader.read(file).hasEnd, "DST mit END");
            }
            if (f.extension().equals("pes")) {
                Check.isTrue(notes.stream().anyMatch(n -> n.contains("Brother-Palette")), "Hinweis Palette: " + notes);
            }
        }
        try (var files = Files.list(dir.resolve("unter"))) {
            Check.equal(6L, files.count(), "sechs Dateien, keine Zwischendateien");
        }
    }

    /** Ein langer, gültiger Name (249 von 255 Zeichen): Die Zwischendatei darf nicht länger sein. */
    public void testLongFileNameSaves() throws IOException {
        Path dir = Files.createTempDirectory("lang");
        String name = "a".repeat(245) + ".dst";
        Path file = dir.resolve(name);
        Exporter.write(IoFixtures.roundtripPlans().get("threads3"), file);
        Check.isTrue(Files.size(file) > 0, "geschrieben");
        try (var files = Files.list(dir)) {
            Check.equal(List.of(name), files.map(q -> q.getFileName().toString()).toList(), "keine Zwischendatei");
        }
        Files.delete(file);
        Files.delete(dir);
    }

    public void testDstSelfCheckNotes() throws IOException {
        Path file = Files.createTempDirectory("export").resolve("t.dst");
        List<String> notes = Exporter.write(IoFixtures.roundtripPlans().get("trimjump"), file, DstOptions.defaults(),
                new Machine());
        Check.equal(1, notes.size(), "nur die Zusammenfassung: " + notes);
        Check.isTrue(notes.get(0).startsWith("DST geprüft: ") && notes.get(0).contains("2 Schneide-Pausen"), notes.get(0));
        List<String> bad = Exporter.write(RoundtripDump.checkOnlyPlans().get("unpaused3"), file, DstOptions.defaults(),
                new Machine());
        Check.isTrue(bad.stream().anyMatch(n -> n.contains("Ungewollte Schneide-Pause")), "Problem gemeldet: " + bad);
    }

    public void testErrorsInGerman() throws IOException {
        Plan p = IoFixtures.roundtripPlans().get("lines");
        IllegalArgumentException unknown = Check.throwsAny(IllegalArgumentException.class,
                () -> write(p, Path.of("muster.xyz")), "Endung");
        Check.isTrue(unknown.getMessage().startsWith("Unbekanntes Dateiformat „muster.xyz“"), unknown.getMessage());
        IllegalArgumentException empty = Check.throwsAny(IllegalArgumentException.class,
                () -> write(IoFixtures.plan(new StitchList(), 0), Path.of("leer.dst")), "leer");
        Check.isTrue(empty.getMessage().contains("keine Stiche"), empty.getMessage());
        Path blocker = Files.createTempFile("datei", ".txt");
        UncheckedIOException io = Check.throwsAny(UncheckedIOException.class,
                () -> write(p, blocker.resolve("x.dst")), "Ordner ist eine Datei");
        Check.isTrue(io.getCause().getMessage().startsWith("Die Datei „x.dst“ konnte nicht gespeichert werden: „")
                && io.getCause().getMessage().endsWith("“ ist eine Datei, kein Ordner."), io.getCause().getMessage());
    }

    private static void write(Plan p, Path file) {
        try {
            Exporter.write(p, file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
