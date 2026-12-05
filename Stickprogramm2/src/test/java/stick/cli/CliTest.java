package stick.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import stick.io.DstReader;
import stick.plan.DesignPlanner;
import stick.plan.Plan;
import stick.plan.Stats;
import stick.server.StickServer;
import stick.server.TestPlans;
import stick.settings.ColorMode;
import stick.settings.FillType;
import stick.settings.Hoops;
import stick.settings.Machine;
import stick.settings.OutlineType;
import stick.settings.Profiles;
import stick.settings.Settings;
import stick.settings.UnderlayType;
import stick.testkit.Check;
import stick.util.Json;

/** Aufruf, Zerlegen der Optionen, Rückgabecodes und Zusammenfassung der Kommandozeile. */
public final class CliTest {

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    public void testUsageAndErrors() throws Exception {
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Profiles profiles = new Profiles(dir);
            Check.equal(Cli.USAGE, run(profiles, null), "ohne Argumente");
            Check.equal(Cli.OK, run(profiles, null, "--help"), "Hilfe");
            Check.isTrue(out().contains("--max-bridge") && out().contains("Rückgabe"), "Hilfetext");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.dst", "--gibtsnicht"), "unbekannte Option");
            Check.isTrue(err().contains("„--gibtsnicht“"), "Meldung nennt die Option");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png"), "nur eine Datei");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.xyz"), "unbekanntes Format");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.dst", "--width"), "Wert fehlt");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.dst", "--width", "breit"), "keine Zahl");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.dst", "--fill", "blumen"), "unbekannte Stichart");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.dst", "--profile", "Gibtsnicht"), "Profil fehlt");
            Check.equal(Cli.USAGE, run(profiles, null, "a.png", "b.dst", "--spacing", "0"), "Wert außerhalb");
            Check.equal(Cli.FAILED, run(profiles, null, dir.resolve("fehlt.png").toString(),
                    dir.resolve("b.dst").toString()), "Bild fehlt");
        } finally {
            delete(dir);
        }
    }

    public void testParseOptions() throws Exception {
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Cli.Job job = Cli.parse(List.of("in.png", "out.dst", "--width", "150", "--no-trim", "--colors", "3",
                    "--invert", "--keep-background", "--fill", "perlin", "--angle", "30", "--angle2", "120",
                    "--spacing", "0,45", "--stitch", "2.5", "--underlay", "both", "--outline", "--spm", "500",
                    "--no-ties", "--max-bridge", "6", "--hoop", "r3", "--also", "out.svg", "--also", "out.png",
                    "--check", "--json", "k.json", "--quiet"), new Profiles(dir));
            Settings s = job.settings;
            Check.near(150, s.widthMm, 1e-9, "Breite");
            Check.isTrue(s.keepAspect && !job.heightOnly, "Seitenverhältnis fest");
            Check.isFalse(s.trimBorder, "kein Zuschnitt");
            Check.equal(ColorMode.MULTI, s.colorMode, "Farbanzahl → mehrfarbig");
            Check.equal(3, s.colorCount, "Farbanzahl");
            Check.isTrue(s.invert && !s.removeBackground, "Umkehren, Hintergrund behalten");
            Check.equal(FillType.NOISE, s.style.fill, "altes perlin → Fluss");
            Check.near(30, s.style.angleDeg, 1e-9, "Winkel");
            Check.near(120, s.style.angle2Deg, 1e-9, "Winkel 2");
            Check.near(0.45, s.style.spacingMm, 1e-9, "Komma als Dezimalzeichen");
            Check.near(2.5, s.style.stitchMm, 1e-9, "Stichlänge");
            Check.equal(UnderlayType.BOTH, s.style.underlay, "Unterlage");
            Check.equal(OutlineType.RUN, s.style.outline, "--outline ohne Wert");
            Check.equal(500, s.machine.spm, "Tempo");
            Check.isFalse(s.machine.ties, "ohne Vernähen");
            Check.near(6, s.machine.maxBridgeMm, 1e-9, "Brücken");
            Check.equal("r3", s.machine.hoopName, "Rahmen per Name");
            Check.equal(List.of(Paths.get("out.svg"), Paths.get("out.png")), job.also, "weitere Ausgaben");
            Check.isTrue(job.check && job.quiet, "Schalter");
            Check.equal(Paths.get("k.json"), job.json, "JSON-Datei");

            Cli.Job h = Cli.parse(List.of("in.png", "out.dst", "--height", "50", "--outline", "satin",
                    "--threshold", "100", "--colors", "3"), new Profiles(dir));
            Check.isTrue(h.heightOnly && h.settings.keepAspect, "nur Höhe");
            Check.equal(OutlineType.SATIN, h.settings.style.outline, "--outline mit Wert");
            Check.equal(ColorMode.MONO, h.settings.colorMode, "Schwelle → einfarbig, trotz Farbanzahl");
            Check.isFalse(h.settings.autoThreshold, "feste Schwelle");

            Cli.Job both = Cli.parse(List.of("in.png", "out.dst", "--width", "80", "--height", "50", "--fit",
                    "cover"), new Profiles(dir));
            Check.isFalse(both.settings.keepAspect || both.heightOnly, "festes Format");
        } finally {
            delete(dir);
        }
    }

    public void testHoop() throws Exception {
        Machine m = new Machine();
        Cli.hoop("130x80", m);
        Check.equal("r3", m.hoopName, "Maße eines bekannten Rahmens");
        Cli.hoop("100 × 90,5", m);
        Check.equal(Hoops.CUSTOM, m.hoopName, "eigene Maße");
        Check.near(90.5, m.hoopHeightMm, 1e-9, "Höhe");
        Check.near(0, m.hoopCornerMm, 1e-9, "eckig");
        Cli.hoop("R1 MIT BACKUP", m);
        Check.near(15, m.hoopCornerMm, 1e-9, "Name ohne Groß-/Kleinschreibung");
        try {
            Cli.hoop("Riesenrahmen", m);
            Check.isTrue(false, "unbekannter Rahmen abgelehnt");
        } catch (Cli.UsageException e) {
            Check.isTrue(e.getMessage().contains("„r3“"), "Meldung nennt bekannte Rahmen: " + e.getMessage());
        }
    }

    /** Reihenfolge: --settings, dann --profile, dann Einzeloptionen — unabhängig von der Zeile. */
    public void testSettingsProfileOrder() throws Exception {
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Profiles profiles = new Profiles(dir);
            Settings mine = new Settings();
            mine.style.fill = FillType.CROSS;
            mine.style.angleDeg = 20;
            profiles.save("Kreuz", mine);
            Path full = dir.resolve("stand.json");
            Settings stand = new Settings();
            stand.widthMm = 111;
            stand.style.spacingMm = 0.6;
            Files.writeString(full, Json.write(stick.settings.SettingsJson.toJson(stand), true));
            Path legacy = dir.resolve("alt.stickprofil");
            Files.writeString(legacy, "fuellung.muster=spiral\n", StandardCharsets.ISO_8859_1);

            Cli.Job job = Cli.parse(List.of("--angle", "70", "in.png", "out.dst", "--profile", "Kreuz",
                    "--settings", full.toString()), profiles);
            Check.near(111, job.settings.widthMm, 1e-9, "Größe aus dem Stand");
            // Ein Profil trägt den ganzen Stil: der Abstand aus dem Stand wird vom Profil überschrieben.
            Check.near(0.4, job.settings.style.spacingMm, 1e-9, "Abstand aus dem Profil");
            Check.equal(FillType.CROSS, job.settings.style.fill, "Stichart aus dem Profil");
            Check.near(70, job.settings.style.angleDeg, 1e-9, "Einzeloption gewinnt");

            Cli.Job old = Cli.parse(List.of("in.png", "out.dst", "--profile", legacy.toString()), profiles);
            Check.equal(FillType.SPIRAL, old.settings.style.fill, "altes Profil");
            Cli.Job preset = Cli.parse(List.of("in.png", "out.dst", "--profile", "Strichzeichnung"), profiles);
            Check.equal(FillType.CENTERLINE, preset.settings.style.fill, "Vorlage");
        } finally {
            delete(dir);
        }
    }

    /** Ganzer Lauf mit einem Testplan: Dateien, JSON, Prüfung und Zusammenfassung. */
    public void testRunWithTestPlan() throws Exception {
        Path logo = Paths.get("samples", "logo.png");
        if (!Files.isRegularFile(logo)) {
            System.out.println("       übersprungen: samples/logo.png fehlt");
            return;
        }
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Path dst = dir.resolve("logo.dst");
            Path svg = dir.resolve("logo.svg");
            Path json = dir.resolve("kennzahlen.json");
            StickServer.PlanFunction planner = (a, s, c, p) -> TestPlans.squares(0);
            int code = run(new Profiles(dir), planner, logo.toString(), dst.toString(), "--width", "60",
                    "--also", svg.toString(), "--json", json.toString(), "--check");
            Check.equal(Cli.OK, code, "Lauf: " + err());
            Check.isTrue(DstReader.read(dst).hasEnd, "DST geschrieben");
            Check.isTrue(Files.readString(svg).contains("<svg"), "SVG geschrieben");
            Map<String, Object> report = Json.parseObject(Files.readString(json));
            Check.equal(TestPlans.squares(0).stitches.needleCount(),
                    ((Number) ((Map<?, ?>) report.get("stats")).get("needles")).intValue(), "Kennzahlen");
            Check.equal(List.of(), report.get("problems"), "keine Probleme");
            String summary = out();
            for (String part : List.of("Größe", "Einstiche", "Nähzeit",
                    "Pausen        : 1 (1 Farbwechsel)", "  1. Farbwechsel nach 41 Stichen (0,1 m",
                    "Verbindungen  : 0 mm, alle verdeckt", "                32 mm Fahrt nach Pausen",
                    "Längster Stich: 2,0 mm (Grenze 3,5 mm)",
                    "Abdeckung", "Rahmen        : passt in", "Geschrieben", "keine Probleme")) {
                Check.isTrue(summary.contains(part), "Zusammenfassung enthält „" + part + "“:\n" + summary);
            }
            System.out.println("       Zusammenfassung:\n" + summary.indent(9).stripTrailing());

            Check.equal(Cli.OK, run(new Profiles(dir), planner, logo.toString(), dst.toString(), "--height", "30",
                    "--json", json.toString(), "--quiet"), "nur Höhe");
            Check.near(30, ((Number) Json.parseObject(Files.readString(json)).get("heightMm")).doubleValue(), 0.05,
                    "Höhe getroffen, Breite folgt dem Motiv");

            StickServer.PlanFunction bad = (a, s, c, p) -> TestPlans.squares(5.0);
            Check.equal(Cli.CHECK_FAILED, run(new Profiles(dir), bad, logo.toString(), dst.toString(), "--width",
                    "60", "--check", "--quiet"), "Prüfung schlägt fehl");
            Check.isTrue(err().contains("länger als erlaubt"), "Problem genannt");
            // Ohne DST-Ausgabe prüft --check die DST-Bytes im Speicher.
            Check.equal(Cli.CHECK_FAILED, run(new Profiles(dir), bad, logo.toString(), svg.toString(), "--width",
                    "60", "--check", "--quiet"), "Prüfung ohne DST-Datei");
            Check.isTrue(err().contains("länger als erlaubt"), "Problem genannt (Speicher)");
            run(new Profiles(dir), bad, logo.toString(), svg.toString(), "--width", "60");
            Check.isTrue(out().contains("Längster Stich: 5,0 mm (Grenze 3,5 mm) — 2 Stiche darüber"),
                    "Überschreitung in der Zusammenfassung:\n" + out());
        } finally {
            delete(dir);
        }
    }

    /**
     * Keine Ausgabe überschreibt eine Eingabe oder eine andere Ausgabe — früher ersetzte etwa
     * „--also foto.png“ das Bild still durch die Stichvorschau.
     */
    public void testOutputNeverOverwritesInput() throws Exception {
        Path logo = Paths.get("samples", "logo.png");
        if (!Files.isRegularFile(logo)) {
            System.out.println("       übersprungen: samples/logo.png fehlt");
            return;
        }
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Path foto = Files.copy(logo, dir.resolve("foto.png"));
            byte[] original = Files.readAllBytes(foto);
            Path stand = Files.writeString(dir.resolve("stand.json"), "{\"widthMm\": 50}");
            StickServer.PlanFunction planner = (a, s, c, p) -> TestPlans.squares(0);
            String f = foto.toString();
            String dst = dir.resolve("x.dst").toString();
            String svg = dir.resolve("x.svg").toString();
            List<List<String>> bad = new ArrayList<>(List.of(
                    List.of(f, f),
                    List.of(f, dst, "--also", f),
                    List.of(f, dst, "--json", f),
                    List.of(f, dir.resolve("gibtsnicht").resolve("..").resolve("foto.png").toString()),
                    List.of(f, dst, "--settings", stand.toString(), "--json", stand.toString()),
                    List.of(f, dst, "--also", dst),
                    List.of(f, dst, "--also", svg, "--json", svg)));
            // Groß-/Kleinschreibung, wo das Dateisystem sie nicht unterscheidet (macOS, Windows).
            if (Files.exists(dir.resolve("FOTO.png"))) {
                bad.add(List.of(f, dir.resolve("FOTO.png").toString()));
            }
            try {
                bad.add(List.of(f, Files.createSymbolicLink(dir.resolve("verknuepfung.png"), foto).toString()));
            } catch (UnsupportedOperationException | IOException e) {
                System.out.println("       ohne Verknüpfung: " + e.getMessage());
            }
            for (List<String> args : bad) {
                Check.equal(Cli.USAGE, run(new Profiles(dir), planner, args.toArray(String[]::new)), "abgelehnt: " + args);
                Check.isTrue(err().contains("überschreiben"), "Meldung zu " + args + ": " + err());
            }
            Check.isTrue(Arrays.equals(original, Files.readAllBytes(foto)), "Bild unverändert");
            Check.equal("{\"widthMm\": 50}", Files.readString(stand), "Einstellungsdatei unverändert");
            Check.isFalse(Files.exists(dir.resolve("x.dst")), "nichts geschrieben");
            System.out.println("       Meldung: " + err().lines().findFirst().orElse(""));

            Check.equal(Cli.OK, run(new Profiles(dir), planner, f, dir.resolve("foto.dst").toString(), "--also",
                    dir.resolve("foto.svg").toString(), "--json", dir.resolve("foto.json").toString(), "--quiet"),
                    "andere Namen: " + err());
            Check.isTrue(Arrays.equals(original, Files.readAllBytes(foto)), "Bild weiter unverändert");
        } finally {
            delete(dir);
        }
    }

    /** Zu wenig Speicher: eine verständliche Meldung und Rückgabe 1 statt eines Stack-Traces. */
    public void testOutOfMemoryMessage() throws Exception {
        Path logo = Paths.get("samples", "logo.png");
        if (!Files.isRegularFile(logo)) {
            System.out.println("       übersprungen: samples/logo.png fehlt");
            return;
        }
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            StickServer.PlanFunction planner = (a, s, c, p) -> {
                throw new OutOfMemoryError("Java heap space");
            };
            Check.equal(Cli.FAILED, run(new Profiles(dir), planner, logo.toString(), dir.resolve("x.dst").toString(),
                    "--quiet"), "Fehler");
            Check.isTrue(err().startsWith("Fehler: Zu wenig Arbeitsspeicher"), "Meldung: " + err());
        } finally {
            delete(dir);
        }
    }

    /** Optionen des Vorgängers: übernommen, wo es ein Gegenstück gibt, sonst mit Hinweis ohne Wirkung. */
    public void testOldOptionNames() throws Exception {
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Cli.Job job = Cli.parse(List.of("in.png", "out.dst", "--hatch", "spine", "--mono", "--outline",
                    "--outline-style", "perpendicular", "--outline-width", "1.2", "--background-tolerance", "30",
                    "--min-stitch", "0.4", "--tie", "--tie-length", "1.0", "--underlay", "edge", "--underlay-inset",
                    "0.8", "--underlay-spacing", "2.5", "--min-blob", "50", "--no-optimize", "--no-connect",
                    "--no-route", "--no-underpath", "--running-jumps", "--noise", "0.2", "--tie-count", "3",
                    "--underpath-max", "30", "--route-budget", "3000", "--running-max", "15", "--connect-gap", "1",
                    "--hoop", "100x100", "--fit", "cover"), new Profiles(dir));
            Settings s = job.settings;
            Check.equal(FillType.CENTERLINE, s.style.fill, "spine → Mittellinie");
            Check.equal(ColorMode.MONO, s.colorMode, "--mono");
            Check.equal(OutlineType.SATIN, s.style.outline, "perpendicular → Satinrand");
            Check.near(1.2, s.style.outlineWidthMm, 1e-9, "Randbreite");
            Check.near(30, s.backgroundTolerance, 1e-9, "Hintergrund-Toleranz");
            Check.near(0.4, s.machine.minStitchMm, 1e-9, "kürzester Stich");
            Check.isTrue(s.machine.ties, "--tie");
            Check.near(1.0, s.machine.tieMm, 1e-9, "Vernähstich");
            Check.near(0.8, s.style.underlayInsetMm, 1e-9, "Einzug der Unterlage");
            Check.near(2.5, s.style.underlaySpacingMm, 1e-9, "Abstand der Unterlage");
            Check.near(0.5, s.minAreaMm2, 1e-9, "50 px → 0,5 mm²");
            Check.equal(Hoops.CUSTOM, s.machine.hoopName, "100x100 ist kein eingebauter Rahmen");
            Check.equal(2, job.warnings.size(), "Hinweise (min-blob, ohne Wirkung): " + job.warnings);
            Check.isTrue(job.warnings.get(1).startsWith("Die alten Optionen „--no-optimize“, „--no-connect“,"),
                    "ein Hinweis nennt alle wirkungslosen Optionen: " + job.warnings.get(1));
            Check.isTrue(job.warnings.get(1).contains("„--connect-gap“ haben keine Wirkung"), "bis zur letzten");
            Check.equal(OutlineType.RUN, Cli.parse(List.of("in.png", "out.dst", "--outline-style", "tangent"),
                    new Profiles(dir)).settings.style.outline, "tangent → Laufstich");
            Check.equal(OutlineType.SATIN, Cli.parse(List.of("in.png", "out.dst", "--outline-style", "satin",
                    "--outline"), new Profiles(dir)).settings.style.outline, "--outline danach behält den Stil");
            for (String old : List.of("parallel", "cross", "concentric", "spiral", "perlin", "spine")) {
                Check.isTrue(Cli.parse(List.of("in.png", "out.dst", "--hatch", old), new Profiles(dir))
                        .settings.style.fill != FillType.AUTO, "alter Wert " + old);
            }
            for (FillType t : FillType.values()) {
                Check.equal(t, Cli.parse(List.of("in.png", "out.dst", "--fill", t.key), new Profiles(dir))
                        .settings.style.fill, "Stichart " + t.key);
            }
            for (UnderlayType t : UnderlayType.values()) {
                Check.equal(t, Cli.parse(List.of("in.png", "out.dst", "--underlay", t.key), new Profiles(dir))
                        .settings.style.underlay, "Unterlage " + t.key);
            }
            for (OutlineType t : OutlineType.values()) {
                Check.equal(t, Cli.parse(List.of("in.png", "out.dst", "--outline", t.key), new Profiles(dir))
                        .settings.style.outline, "Rand " + t.key);
            }
            for (stick.settings.Hoop h : Hoops.available(new java.util.ArrayList<>())) {
                if (!h.isCustom()) {
                    Check.equal(h.name(), Cli.parse(List.of("in.png", "out.dst", "--hoop", h.name()),
                            new Profiles(dir)).settings.machine.hoopName, "Rahmen „" + h.name() + "“");
                }
            }
            Check.equal(Cli.USAGE, run(new Profiles(dir), null, "in.png", "out.dst", "--noise"), "Wert fehlt");
            Check.equal(Cli.USAGE, run(new Profiles(dir), null, "in.png", "out.dst", "--outline-style", "wild"),
                    "unbekannter Stil");
        } finally {
            delete(dir);
        }
    }

    /** Bringt der Plan Überstand-Kennzahlen mit, nennt die Zusammenfassung sie je Farbe. */
    public void testSummaryShowsSpill() throws Exception {
        Path logo = Paths.get("samples", "logo.png");
        if (!Files.isRegularFile(logo)) {
            return;
        }
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            StickServer.PlanFunction planner = (a, s, c, p) -> {
                Plan plan = TestPlans.squares(0);
                Stats.compute(plan, s, null);
                plan.stats.put("spill", List.of(Map.of("layer", 0, "name", "Schwarz", "spillMm", 12.3,
                        "maxSpillMm", 0.42), Map.of("layer", 1, "name", "Rot", "spillMm", 0.0, "maxSpillMm", 0.0)));
                plan.stats.put("spillMm", 12.3);
                plan.stats.put("maxSpillMm", 0.42);
                return plan;
            };
            Check.equal(Cli.OK, run(new Profiles(dir), planner, logo.toString(), dir.resolve("x.dst").toString()),
                    "Lauf");
            String summary = out();
            Check.isTrue(summary.contains("Überstand     : 12,3 mm Faden außerhalb der Farbflächen (weitester "
                    + "Einstich 0,42 mm daneben)"), "Überstand:\n" + summary);
            Check.isTrue(summary.contains("  Schwarz: 12,3 mm (bis 0,42 mm)"), "je Farbe");
            Check.isFalse(summary.contains("  Rot:"), "Farben ohne Überstand nicht genannt");

            StickServer.PlanFunction clean = (a, s, c, p) -> {
                Plan plan = TestPlans.squares(0);
                Stats.compute(plan, s, null);
                plan.stats.put("spill", List.of());
                plan.stats.put("spillMm", 0.0);
                plan.stats.put("maxSpillMm", 0.02);
                return plan;
            };
            run(new Profiles(dir), clean, logo.toString(), dir.resolve("x.dst").toString());
            Check.isTrue(out().contains("Überstand     : keiner"), "kein Überstand:\n" + out());
        } finally {
            delete(dir);
        }
    }

    /**
     * „--height“ allein bei einem sehr schmalen Motiv: Die abgeleitete Breite fiele unter 5 mm.
     * Früher klemmte Prepare sie still (5 × 60 mm statt 40 mm hoch), ohne Hinweis, und die
     * JSON-Einstellungen hielten die ungültige Breite 3,3 mm.
     */
    public void testHeightOnlyNarrowMotif() throws Exception {
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(80, 740,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, 80, 740);
            g.setColor(java.awt.Color.BLACK);
            g.fillRect(10, 10, 60, 720);
            g.dispose();
            Path bar = dir.resolve("balken.png");
            javax.imageio.ImageIO.write(img, "png", bar.toFile());
            Path dst = dir.resolve("balken.dst");
            Path json = dir.resolve("k.json");
            StickServer.PlanFunction planner = (a, s, c, p) -> TestPlans.squares(0);

            Check.equal(Cli.OK, run(new Profiles(dir), planner, bar.toString(), dst.toString(), "--height", "40",
                    "--json", json.toString()), "Lauf: " + err());
            Map<String, Object> report = Json.parseObject(Files.readString(json));
            Map<?, ?> settings = (Map<?, ?>) report.get("settings");
            double w = ((Number) settings.get("widthMm")).doubleValue();
            Check.isTrue(w >= Settings.MIN_MM, "gespeicherte Breite gültig: " + w);
            double h = ((Number) report.get("heightMm")).doubleValue();
            Check.isTrue(h > 40.5, "Höhe folgt der Mindestbreite: " + h);
            Check.isTrue(out().contains("Höhe 40,0 mm nicht erreichbar"), "Hinweis in der Zusammenfassung:\n" + out());
            Check.isTrue(String.valueOf(report.get("notes")).contains("nicht erreichbar"), "Hinweis im JSON");

            // Gegenprobe: erreichbare Höhe — kein Hinweis, Höhe getroffen.
            Check.equal(Cli.OK, run(new Profiles(dir), planner, bar.toString(), dst.toString(), "--height", "100",
                    "--json", json.toString()), "Lauf 100 mm");
            Check.near(100, ((Number) Json.parseObject(Files.readString(json)).get("heightMm")).doubleValue(), 0.05,
                    "100 mm getroffen");
            Check.isFalse(out().contains("nicht erreichbar"), "kein Hinweis bei erreichbarer Höhe");
        } finally {
            delete(dir);
        }
    }

    /** Solange der Planer fehlt: klare Meldung und Rückgabe 1; sobald es ihn gibt: eine Datei. */
    public void testRealPlanner() throws Exception {
        Path logo = Paths.get("samples", "logo.png");
        if (!Files.isRegularFile(logo)) {
            return;
        }
        Path dir = Files.createTempDirectory("stick-clitest-");
        try {
            Path dst = dir.resolve("logo.dst");
            int code = run(new Profiles(dir), DesignPlanner::plan, logo.toString(), dst.toString(), "--width", "60",
                    "--quiet");
            if (code == Cli.FAILED) {
                Check.isTrue(err().contains("Planer ist in dieser Version noch nicht verfügbar"), "Meldung: " + err());
            } else {
                Check.equal(Cli.OK, code, "Lauf");
                Check.isTrue(Files.size(dst) > 512, "DST geschrieben");
            }
        } finally {
            delete(dir);
        }
    }

    private int run(Profiles profiles, StickServer.PlanFunction planner, String... args) {
        outBytes.reset();
        errBytes.reset();
        return Cli.run(List.of(args), out, err, profiles, planner);
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private static void delete(Path dir) throws Exception {
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
