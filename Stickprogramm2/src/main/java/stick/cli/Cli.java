package stick.cli;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.io.DstCheck;
import stick.io.DstOptions;
import stick.io.DstWriter;
import stick.io.Exporter;
import stick.plan.DesignPlanner;
import stick.plan.Plan;
import stick.plan.Stats;
import stick.server.StickServer;
import stick.settings.ColorMode;
import stick.settings.FillType;
import stick.settings.FitMode;
import stick.settings.Hoop;
import stick.settings.Hoops;
import stick.settings.LegacyProfile;
import stick.settings.Machine;
import stick.settings.OutlineType;
import stick.settings.Profiles;
import stick.settings.Settings;
import stick.settings.SettingsJson;
import stick.settings.UnderlayType;
import stick.util.Cancel;
import stick.util.Json;
import stick.util.Progress;

/**
 * Kommandozeile: Bild → Stickdatei ohne Oberfläche, mit derselben Analyse und Planung.
 *
 * <p>Reihenfolge der Einstellungen: Voreinstellungen, dann {@code --settings}, dann
 * {@code --profile}, dann die einzelnen Optionen — egal, in welcher Reihenfolge sie auf der
 * Zeile stehen. So lässt sich ein gespeicherter Stand gezielt übersteuern.</p>
 *
 * <p>Rückgabecodes: 0 in Ordnung, 1 Fehler beim Rechnen oder Schreiben, 2 falscher Aufruf,
 * 3 die Prüfung ({@code --check}) hat Probleme gefunden.</p>
 */
public final class Cli {

    public static final int OK = 0;
    public static final int FAILED = 1;
    public static final int USAGE = 2;
    public static final int CHECK_FAILED = 3;

    /** Alte {@code --hatch}-Werte des Vorgängers → neue Sticharten. */
    private static final Map<String, FillType> OLD_HATCH = Map.of(
            "parallel", FillType.TATAMI,
            "perlin", FillType.NOISE,
            "spine", FillType.CENTERLINE);
    private static final Pattern SIZE = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*[xX×]\\s*(\\d+(?:[.,]\\d+)?)");
    /** Alte Optionen des Vorgängers ohne Gegenstück, die einen Wert erwarten — angenommen, ohne Wirkung. */
    private static final List<String> OLD_DROPPED_VALUE = List.of("--noise", "--tie-count", "--underpath-max",
            "--route-budget", "--running-max", "--connect-gap");
    /** Alte Schalter ohne Gegenstück: die Wege plant das Programm immer selbst, Sprünge gibt es nicht. */
    private static final List<String> OLD_DROPPED_FLAG = List.of("--no-optimize", "--no-connect", "--no-route",
            "--no-underpath", "--running-jumps");
    /** Pixel je mm² der Vorgängerversion (wie in {@link LegacyProfile} für „aufraeumen.minFleckPx“). */
    private static final double OLD_PX_PER_MM2 = 100;
    /** Höchstens so viele Pausen zählt die Zusammenfassung einzeln auf. */
    private static final int LISTED_PAUSES = 8;

    private Cli() {
    }

    /** Falscher Aufruf: Meldung für den Nutzer, Rückgabecode 2. */
    static final class UsageException extends Exception {
        private static final long serialVersionUID = 1L;

        UsageException(String message) {
            super(message, null, false, false);
        }
    }

    /** Ein zerlegter Aufruf. */
    static final class Job {
        Path input;
        Path output;
        final List<Path> also = new ArrayList<>();
        Path json;
        boolean check;
        boolean quiet;
        /** Nur {@code --height}: die Breite folgt nach einer ersten Analyse aus dem Seitenverhältnis. */
        boolean heightOnly;
        Settings settings = new Settings();
        final List<String> warnings = new ArrayList<>();
    }

    /** Aufruf aus {@link stick.App}: {@code args} ohne das führende {@code --cli}. */
    public static int run(String[] args) {
        return run(Arrays.asList(args), System.out, System.err, Profiles.inUserHome(), DesignPlanner::plan);
    }

    static int run(List<String> args, PrintStream out, PrintStream err, Profiles profiles,
                   StickServer.PlanFunction planner) {
        if (args.isEmpty() || args.contains("--help") || args.contains("-h")) {
            usage(args.isEmpty() ? err : out);
            return args.isEmpty() ? USAGE : OK;
        }
        Job job;
        try {
            job = parse(args, profiles);
        } catch (UsageException e) {
            err.println("Fehler im Aufruf: " + e.getMessage());
            err.println("Alle Optionen: --cli --help");
            return USAGE;
        }
        try {
            return execute(job, planner, out, err);
        } catch (UnsupportedOperationException e) {
            err.println("Fehler: Der Planer ist in dieser Version noch nicht verfügbar — es kann noch keine "
                    + "Stickdatei entstehen" + (e.getMessage() != null ? " (" + e.getMessage() + ")." : "."));
            return FAILED;
        } catch (IOException | RuntimeException e) {
            err.println("Fehler: " + (e.getMessage() != null ? e.getMessage() : e));
            return FAILED;
        } catch (OutOfMemoryError e) {
            err.println("Fehler: Zu wenig Arbeitsspeicher für dieses Muster — bitte kleiner einstellen oder weniger "
                    + "Farben wählen (oder Java mehr Speicher geben, etwa mit -Xmx4g).");
            return FAILED;
        }
    }

    // --------------------------------------------------------------- Zerlegen

    static Job parse(List<String> args, Profiles profiles) throws UsageException {
        Job job = new Job();
        String settingsFile = valueOf(args, "--settings");
        if (settingsFile != null) {
            job.settings = loadSettingsFile(path(settingsFile, "--settings"), job.warnings);
        }
        String profile = valueOf(args, "--profile");
        if (profile != null) {
            job.settings = applyProfile(profile, job.settings, profiles, job.warnings);
        }
        Settings s = job.settings;
        List<String> positional = new ArrayList<>();
        boolean width = false;
        boolean height = false;
        boolean colors = false;
        boolean mono = false;
        List<String> dropped = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            switch (a) {
                case "--settings", "--profile" -> i++;
                case "--width" -> {
                    s.widthMm = number(args, ++i, a);
                    width = true;
                }
                case "--height" -> {
                    s.heightMm = number(args, ++i, a);
                    height = true;
                }
                case "--no-trim" -> s.trimBorder = false;
                case "--fit" -> s.fit = key(args, ++i, a, FitMode::fromKey);
                case "--colors" -> {
                    s.colorCount = integer(args, ++i, a);
                    colors = true;
                }
                case "--mono" -> {
                    s.colorMode = ColorMode.MONO;
                    mono = true;
                }
                case "--multi" -> s.colorMode = ColorMode.MULTI;
                case "--threshold" -> {
                    s.threshold = integer(args, ++i, a);
                    s.autoThreshold = false;
                    s.colorMode = ColorMode.MONO;
                    mono = true;
                }
                case "--invert" -> s.invert = true;
                case "--keep-background" -> s.removeBackground = false;
                case "--fill", "--hatch" -> s.style.fill = key(args, ++i, a, Cli::fillType);
                case "--angle" -> s.style.angleDeg = number(args, ++i, a);
                case "--angle2" -> s.style.angle2Deg = number(args, ++i, a);
                case "--spacing" -> s.style.spacingMm = number(args, ++i, a);
                case "--stitch" -> s.style.stitchMm = number(args, ++i, a);
                case "--underlay" -> s.style.underlay = key(args, ++i, a, UnderlayType::fromKey);
                case "--outline" -> {
                    // Früher ein Schalter ohne Wert; ein Wert ist nur, was eine Randart benennt. Ohne
                    // Wert bleibt eine schon gewählte Randart (etwa aus --outline-style oder dem Profil).
                    OutlineType t = i + 1 < args.size() ? outlineOrNull(args.get(i + 1)) : null;
                    s.style.outline = t != null ? t : s.style.outline != OutlineType.NONE ? s.style.outline
                            : OutlineType.RUN;
                    if (t != null) {
                        i++;
                    }
                }
                case "--outline-width" -> {
                    s.style.outlineWidthMm = number(args, ++i, a);
                    if (s.style.outline == OutlineType.NONE) {
                        s.style.outline = OutlineType.SATIN;
                    }
                }
                case "--spm" -> s.machine.spm = integer(args, ++i, a);
                case "--no-ties" -> s.machine.ties = false;
                case "--max-bridge" -> s.machine.maxBridgeMm = number(args, ++i, a);
                case "--max-stitch" -> s.machine.maxStitchMm = number(args, ++i, a);
                case "--hoop" -> hoop(value(args, ++i, a), s.machine);
                // Alte Namen des Vorgängers (Skripte laufen weiter).
                case "--background-tolerance" -> s.backgroundTolerance = number(args, ++i, a);
                case "--min-stitch" -> s.machine.minStitchMm = number(args, ++i, a);
                case "--tie" -> s.machine.ties = true;
                case "--tie-length" -> s.machine.tieMm = number(args, ++i, a);
                case "--underlay-inset" -> s.style.underlayInsetMm = number(args, ++i, a);
                case "--underlay-spacing" -> s.style.underlaySpacingMm = number(args, ++i, a);
                case "--outline-style" -> s.style.outline = key(args, ++i, a, Cli::oldOutlineStyle);
                case "--min-blob" -> {
                    s.minAreaMm2 = number(args, ++i, a) / OLD_PX_PER_MM2;
                    job.warnings.add(String.format(Locale.GERMANY, "„--min-blob“ zählte Pixel; übernommen als "
                            + "kleinste Fläche %.2f mm² (neu: Einstellung „minAreaMm2“).", s.minAreaMm2));
                }
                case "--also" -> job.also.add(path(value(args, ++i, a), a));
                case "--check" -> job.check = true;
                case "--json" -> job.json = path(value(args, ++i, a), a);
                case "--quiet" -> job.quiet = true;
                default -> {
                    if (OLD_DROPPED_VALUE.contains(a)) {
                        value(args, ++i, a);
                        dropped.add("„" + a + "“");
                    } else if (OLD_DROPPED_FLAG.contains(a)) {
                        dropped.add("„" + a + "“");
                    } else if (a.startsWith("--")) {
                        throw new UsageException("Unbekannte Option „" + a + "“.");
                    } else {
                        positional.add(a);
                    }
                }
            }
        }
        if (!dropped.isEmpty()) {
            job.warnings.add((dropped.size() == 1 ? "Die alte Option " + dropped.get(0) + " hat"
                    : "Die alten Optionen " + String.join(", ", dropped) + " haben") + " keine Wirkung mehr — Wege "
                    + "und Verbindungen plant das Programm selbst (jede Bewegung wird genäht).");
        }
        if (positional.size() != 2) {
            throw new UsageException("Erwartet werden genau zwei Dateien: Bild und Stickdatei (bekommen: "
                    + positional.size() + ").");
        }
        job.input = path(positional.get(0), "Bild");
        job.output = path(positional.get(1), "Stickdatei");
        for (Path p : outputs(job)) {
            if (Exporter.formatFor(p) == null) {
                throw new UsageException("Unbekanntes Format „" + p.getFileName() + "“. Möglich sind: "
                        + Exporter.supportedExtensions() + ".");
            }
        }
        Map<Path, String> inputs = new LinkedHashMap<>();
        inputs.put(job.input, "das Bild");
        if (settingsFile != null) {
            inputs.put(path(settingsFile, "--settings"), "die Einstellungsdatei (--settings)");
        }
        String lowerProfile = profile == null ? "" : profile.toLowerCase(Locale.ROOT);
        if (lowerProfile.endsWith(".json") || lowerProfile.endsWith("." + LegacyProfile.EXTENSION)) {
            inputs.put(path(profile, "--profile"), "die Profildatei (--profile)");
        }
        checkPaths(job, inputs);
        if (colors && !mono) {
            s.colorMode = ColorMode.MULTI;
        }
        if (width || height) {
            s.keepAspect = !(width && height);
            job.heightOnly = height && !width;
        }
        List<String> errors = s.validate();
        if (!errors.isEmpty()) {
            throw new UsageException(String.join(" ", errors));
        }
        return job;
    }

    private static List<Path> outputs(Job job) {
        List<Path> all = new ArrayList<>();
        all.add(job.output);
        all.addAll(job.also);
        return all;
    }

    /**
     * Keine Ausgabe (auch nicht {@code --json}) darf eine Eingabe sein oder zweimal vorkommen —
     * sonst ersetzt etwa „--also motiv.png“ das Motiv still durch die Stichvorschau.
     */
    private static void checkPaths(Job job, Map<Path, String> inputs) throws UsageException {
        List<Path> outs = new ArrayList<>(outputs(job));
        if (job.json != null) {
            outs.add(job.json);
        }
        for (int i = 0; i < outs.size(); i++) {
            Path o = outs.get(i);
            for (Map.Entry<Path, String> in : inputs.entrySet()) {
                if (sameFile(o, in.getKey())) {
                    throw new UsageException("„" + o + "“ ist " + in.getValue() + " — die Ausgabe würde diese "
                            + "Datei überschreiben. Bitte einen anderen Dateinamen wählen.");
                }
            }
            for (int k = 0; k < i; k++) {
                if (sameFile(o, outs.get(k))) {
                    throw new UsageException("„" + o + "“ ist mehrfach als Ausgabe angegeben — die zweite würde die "
                            + "erste überschreiben.");
                }
            }
        }
    }

    /**
     * Meinen beide Pfade dieselbe Datei? Verglichen absolut, mit aufgelösten Verknüpfungen im
     * Ordner; gibt es beide schon, entscheidet das Dateisystem (Groß-/Kleinschreibung, harte Links).
     */
    static boolean sameFile(Path a, Path b) {
        if (canonical(a).equals(canonical(b))) {
            return true;
        }
        try {
            return Files.exists(a) && Files.exists(b) && Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    private static Path canonical(Path p) {
        Path abs = p.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        if (parent != null && abs.getFileName() != null) {
            try {
                return parent.toRealPath().resolve(abs.getFileName());
            } catch (IOException e) {
                // Ordner fehlt noch: dann zählt der Pfad, wie er ist.
            }
        }
        return abs;
    }

    /** Wert einer Option, die vor allen anderen wirkt (letztes Vorkommen gilt). */
    private static String valueOf(List<String> args, String option) throws UsageException {
        String v = null;
        for (int i = 0; i < args.size(); i++) {
            if (args.get(i).equals(option)) {
                v = value(args, i + 1, option);
            }
        }
        return v;
    }

    private static String value(List<String> args, int i, String option) throws UsageException {
        if (i >= args.size() || args.get(i).startsWith("--")) {
            throw new UsageException("Zu „" + option + "“ fehlt der Wert.");
        }
        return args.get(i);
    }

    private static double number(List<String> args, int i, String option) throws UsageException {
        String v = value(args, i, option);
        try {
            double d = Double.parseDouble(v.replace(',', '.'));
            if (!Double.isFinite(d)) {
                throw new NumberFormatException();
            }
            return d;
        } catch (NumberFormatException e) {
            throw new UsageException("„" + option + "“ erwartet eine Zahl, nicht „" + v + "“.");
        }
    }

    private static int integer(List<String> args, int i, String option) throws UsageException {
        String v = value(args, i, option);
        try {
            return Integer.parseInt(v.strip());
        } catch (NumberFormatException e) {
            throw new UsageException("„" + option + "“ erwartet eine ganze Zahl, nicht „" + v + "“.");
        }
    }

    private static <T> T key(List<String> args, int i, String option, Function<String, T> parse)
            throws UsageException {
        String v = value(args, i, option);
        try {
            return parse.apply(v.strip());
        } catch (IllegalArgumentException e) {
            throw new UsageException(e.getMessage() + " bei „" + option + "“.");
        }
    }

    private static Path path(String v, String what) throws UsageException {
        try {
            return Paths.get(v);
        } catch (InvalidPathException e) {
            throw new UsageException("Ungültiger Pfad für " + what + ": „" + v + "“.");
        }
    }

    private static FillType fillType(String v) {
        FillType old = OLD_HATCH.get(v.toLowerCase(Locale.ROOT));
        return old != null ? old : FillType.fromKey(v);
    }

    /** Alte Konturstile: längs laufend → Laufstich, quer gestellt oder Satin → Satinrand. */
    private static OutlineType oldOutlineStyle(String v) {
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "tangent" -> OutlineType.RUN;
            case "perpendicular" -> OutlineType.SATIN;
            default -> OutlineType.fromKey(v);
        };
    }

    private static OutlineType outlineOrNull(String v) {
        try {
            return OutlineType.fromKey(v);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Rahmen als Maße „BxH“ (mm) oder als Name. Maße eines bekannten Rahmens übernehmen auch
     * dessen Namen und Eckenradius.
     */
    static void hoop(String v, Machine m) throws UsageException {
        Matcher mt = SIZE.matcher(v.strip());
        if (mt.matches()) {
            double w = Double.parseDouble(mt.group(1).replace(',', '.'));
            double h = Double.parseDouble(mt.group(2).replace(',', '.'));
            Hoop known = Hoops.matchSize(w, h);
            if (known != null && Math.abs(known.widthMm() - w) < 1 && Math.abs(known.heightMm() - h) < 1) {
                known.applyTo(m);
            } else {
                new Hoop(Hoops.CUSTOM, w, h, 0).applyTo(m);
            }
            return;
        }
        List<Hoop> hoops = Hoops.available(new ArrayList<>());
        for (Hoop h : hoops) {
            if (h.name().equalsIgnoreCase(v.strip()) && !h.isCustom()) {
                h.applyTo(m);
                return;
            }
        }
        List<String> names = new ArrayList<>();
        for (Hoop h : hoops) {
            if (!h.isCustom()) {
                names.add("„" + h.name() + "“");
            }
        }
        throw new UsageException("Unbekannter Rahmen „" + v + "“. Bekannt: " + String.join(", ", names)
                + " — oder Maße wie 190x130.");
    }

    /** Vollständiger Einstellungsstand (etwa letzte-einstellungen.json) oder eine Profildatei. */
    private static Settings loadSettingsFile(Path p, List<String> warnings) throws UsageException {
        Settings s = new Settings();
        SettingsJson.apply(settingsObject(p), s, warnings);
        return s;
    }

    /** Profilname, eigene JSON-Datei oder altes {@code .stickprofil}. */
    static Settings applyProfile(String v, Settings base, Profiles profiles, List<String> warnings)
            throws UsageException {
        String lower = v.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith("." + LegacyProfile.EXTENSION)) {
                return LegacyProfile.importFile(path(v, "--profile"), base, warnings);
            }
            if (lower.endsWith(".json") && Files.isRegularFile(path(v, "--profile"))) {
                Settings s = base.copy();
                SettingsJson.apply(settingsObject(path(v, "--profile")), s, warnings);
                return s;
            }
            return profiles.load(v, base, warnings);
        } catch (IOException | IllegalArgumentException e) {
            throw new UsageException(e.getMessage());
        }
    }

    private static Map<?, ?> settingsObject(Path p) throws UsageException {
        try {
            Map<String, Object> file = Json.parseObject(Files.readString(p, StandardCharsets.UTF_8));
            return file.get("settings") instanceof Map<?, ?> inner ? inner : file;
        } catch (IOException e) {
            throw new UsageException("„" + p + "“ lässt sich nicht lesen: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new UsageException("„" + p.getFileName() + "“: " + e.getMessage());
        }
    }

    // --------------------------------------------------------------- Rechnen

    private static int execute(Job job, StickServer.PlanFunction planner, PrintStream out, PrintStream err)
            throws IOException {
        long t0 = System.nanoTime();
        if (!job.quiet) {
            for (String w : job.warnings) {
                err.println("Hinweis: " + w);
            }
        }
        Settings s = job.settings;
        BufferedImage img = ImageLoader.load(job.input);
        Progress progress = job.quiet ? Progress.NONE : new ProgressLine(err);
        Analysis a = Analyzer.analyze(img, s, Cancel.NEVER, progress.sub(0, 0.1));
        List<String> notes = new ArrayList<>();
        if (job.heightOnly && a.heightMm > 0) {
            // Die Breite folgt dem Motiv — aber nur innerhalb der erlaubten 5–1000 mm. Sonst
            // klemmte Prepare sie still, die Höhe folgte dem Seitenverhältnis und die
            // gespeicherten Einstellungen hielten eine ungültige Breite.
            double wanted = s.heightMm;
            double w = wanted * a.widthMm / a.heightMm;
            s.widthMm = Math.max(Settings.MIN_MM, Math.min(Settings.MAX_MM, w));
            a = Analyzer.analyze(img, s, Cancel.NEVER, progress.sub(0, 0.1));
            if (Math.abs(a.heightMm - wanted) > 0.05) {
                notes.add(String.format(Locale.GERMANY, "Höhe %.1f mm nicht erreichbar: die Breite muss %s "
                        + "%.0f mm betragen — gestickt wird %.1f mm hoch.", wanted,
                        w < Settings.MIN_MM ? "mindestens" : "höchstens",
                        w < Settings.MIN_MM ? Settings.MIN_MM : Settings.MAX_MM, a.heightMm));
            }
        }
        long t1 = System.nanoTime();
        if (a.labels.count() == 0) {
            err.println("Fehler: Im Bild bleibt nichts zu sticken.");
            a.notes.forEach(n -> err.println("  " + n));
            return FAILED;
        }
        Plan plan = planner.plan(a, s, Cancel.NEVER, progress.sub(0.1, 1));
        long t2 = System.nanoTime();
        // Der echte Planer rechnet die Kennzahlen selbst (Stats); ein anderer bekommt sie hier.
        if (plan.stats.isEmpty()) {
            Stats.compute(plan, s, a.labels);
        }

        for (Path p : outputs(job)) {
            notes.addAll(Exporter.write(plan, p, DstOptions.defaults(), null));
        }
        List<String> problems = job.check ? check(job, plan, s.machine) : List.of();
        if (job.json != null) {
            Files.writeString(job.json, Json.write(report(job, a, plan, notes, problems, t1 - t0, t2 - t1), true)
                    + "\n", StandardCharsets.UTF_8);
        }
        if (!job.quiet) {
            Summary.print(out, job, a, plan, notes, problems, (System.nanoTime() - t0) / 1e9);
        }
        if (!problems.isEmpty()) {
            err.println("Prüfung fehlgeschlagen:");
            problems.forEach(p -> err.println("  - " + p));
            return CHECK_FAILED;
        }
        return OK;
    }

    /** {@link DstCheck} an der ersten geschriebenen DST-Datei, sonst an den DST-Bytes im Speicher. */
    private static List<String> check(Job job, Plan plan, Machine machine) throws IOException {
        for (Path p : outputs(job)) {
            if (p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dst")) {
                return DstCheck.check(p, machine);
            }
        }
        DstOptions o = DstOptions.defaults();
        return DstCheck.check(DstWriter.encode(plan.stitches, "pruefung", o.mirrorY), machine);
    }

    /** Einstiche je Garnfarbe aus {@code stats.needlesPerThread} ({@link Stats}). */
    static int needles(Plan plan, int thread) {
        return plan.stats.get("needlesPerThread") instanceof List<?> l && thread < l.size()
                && l.get(thread) instanceof Number n ? n.intValue() : 0;
    }

    private static Map<String, Object> report(Job job, Analysis a, Plan plan, List<String> notes,
                                              List<String> problems, long analyzeNs, long planNs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("input", job.input.toAbsolutePath().toString());
        List<Object> files = new ArrayList<>();
        for (Path p : outputs(job)) {
            files.add(p.toAbsolutePath().toString());
        }
        m.put("outputs", files);
        m.put("widthMm", a.widthMm);
        m.put("heightMm", a.heightMm);
        List<Object> threads = new ArrayList<>();
        for (int k = 0; k < plan.threads.size(); k++) {
            Plan.Thread t = plan.threads.get(k);
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("rgb", t.hex());
            o.put("name", t.name);
            o.put("layer", t.layer);
            o.put("needles", needles(plan, k));
            threads.add(o);
        }
        m.put("threads", threads);
        m.put("stats", plan.stats);
        List<String> allNotes = new ArrayList<>(a.notes);
        allNotes.addAll(plan.notes);
        allNotes.addAll(notes);
        m.put("notes", allNotes);
        m.put("warnings", plan.warnings);
        m.put("problems", problems);
        Map<String, Object> timings = new LinkedHashMap<>();
        timings.put("analyzeMs", analyzeNs / 1_000_000);
        timings.put("planMs", planNs / 1_000_000);
        m.put("timings", timings);
        m.put("settings", SettingsJson.toJson(job.settings));
        return m;
    }

    /**
     * Fortschritt als Zeilen: eine neue Meldung höchstens alle halbe Sekunde (und die letzte),
     * sonst schreibt ein Bild mit Hunderten Inseln Hunderte Zeilen.
     */
    private static final class ProgressLine implements Progress {
        private static final long EVERY_NS = 500_000_000L;
        private final PrintStream err;
        private String last = "";
        private long lastAt = System.nanoTime() - EVERY_NS;

        ProgressLine(PrintStream err) {
            this.err = err;
        }

        @Override
        public void report(double fraction, String message) {
            long now = System.nanoTime();
            if (message != null && !message.equals(last) && (now - lastAt >= EVERY_NS || fraction >= 1)) {
                last = message;
                lastAt = now;
                err.printf(Locale.GERMANY, "  %3.0f %%  %s%n", fraction * 100, message);
            }
        }
    }

    // ------------------------------------------------------------------ Hilfe

    static void usage(PrintStream out) {
        out.println("Stickprogramm " + StickServer.VERSION + " — Kommandozeile");
        out.println();
        out.println("  run.sh --cli <bild> <ausgabe.dst> [Optionen]");
        out.println();
        out.println("Einstellungen (wirken in dieser Reihenfolge, die Einzeloptionen zuletzt)");
        out.println("  --settings <datei.json>   gespeicherter Stand,");
        out.println("                            z. B. ~/.stickprogramm/letzte-einstellungen.json");
        out.println("  --profile <name|datei>    Profil oder Vorlage („Strichzeichnung“, „Logo / Flächen“ …),");
        out.println("                            eine .json-Profildatei oder ein altes .stickprofil");
        out.println();
        out.println("Größe und Rahmen");
        out.println("  --width <mm>              Breite (Standard 80); Höhe folgt dem Motiv");
        out.println("  --height <mm>             Höhe; mit --width zusammen: festes Format (siehe --fit)");
        out.println("  --no-trim                 leeren Bildrand nicht abschneiden");
        out.println("  --fit <art>               contain (einpassen) | cover (ausfüllen) | stretch (strecken)");
        out.println("  --hoop <BxH|name>         Stickrahmen, Maße wie 190x130 oder ein Name:");
        for (Hoop h : Hoops.available(new ArrayList<>())) {
            if (!h.isCustom()) {
                out.printf(Locale.GERMANY, "                            „%s“ (%.0f × %.0f mm)%n", h.name(),
                        h.widthMm(), h.heightMm());
            }
        }
        out.println();
        out.println("Farben");
        out.println("  --colors <n>              Anzahl Garnfarben (2–12), schaltet auf mehrfarbig");
        out.println("  --mono | --multi          einfarbig / mehrfarbig statt automatisch");
        out.println("  --threshold <0–255>       feste Helligkeitsschwelle (einfarbig)");
        out.println("  --invert                  helle statt dunkle Flächen sticken");
        out.println("  --keep-background         Hintergrundfarbe mitsticken");
        out.println();
        out.println("Stiche");
        out.println("  --fill <art>              auto | tatami | cross | wave | zigzag | noise | concentric |");
        out.println("                            spiral | satin | centerline | outline | none");
        out.println("                            (alte Werte parallel, perlin, spine gehen auch; --hatch = --fill)");
        out.println("  --angle <grad>            Reihenwinkel (Standard 45)");
        out.println("  --angle2 <grad>           zweiter Winkel für cross");
        out.println("  --spacing <mm>            Reihenabstand (Standard 0,4)");
        out.println("  --stitch <mm>             Stichlänge in den Reihen (Standard 3,0)");
        out.println("  --underlay <art>          none | edge | fill | both");
        out.println("  --outline [art]           Rand: run | triple | satin (ohne Wert: run)");
        out.println("  --outline-width <mm>      Breite des Satinrands");
        out.println();
        out.println("Maschine");
        out.println("  --spm <n>                 Stiche pro Minute (bestimmt die längste erlaubte Bewegung)");
        out.println("  --no-ties                 Fadenanfang und -ende nicht vernähen");
        out.println("  --max-bridge <mm>         längere sichtbare Verbindungen werden zur Schneide-Pause (0 = nie)");
        out.println("  --max-stitch <mm>         längster Stich, längere werden geteilt (0 = nur Tempo, sonst ab 1)");
        out.println();
        out.println("Ausgabe");
        out.println("  --also <datei>            weitere Ausgabe (mehrfach), Format aus der Endung");
        out.println("  --check                   DST prüfen wie das Backend; Rückgabe 3 bei Problemen");
        out.println("  --json <datei>            Kennzahlen als JSON schreiben");
        out.println("  --quiet                   nur Fehler ausgeben");
        out.println();
        out.println("Ältere Optionen (Vorgänger), weiter angenommen");
        out.println("  --hatch <muster>          wie --fill; parallel = tatami, perlin = noise, spine = centerline");
        out.println("  --outline-style <stil>    tangent = Laufstich, perpendicular | satin = Satinrand");
        out.println("  --background-tolerance <n>, --min-stitch <mm>, --tie, --tie-length <mm>,");
        out.println("  --underlay-inset <mm>, --underlay-spacing <mm>, --min-blob <px>   werden übernommen");
        out.println("  " + String.join(", ", OLD_DROPPED_FLAG) + ",");
        out.println("  " + String.join(", ", OLD_DROPPED_VALUE) + " <wert>");
        out.println("                            ohne Wirkung (Wege plant das Programm selbst)");
        out.println();
        out.println("Formate: " + Exporter.supportedExtensions());
        out.println("Rückgabe: 0 in Ordnung, 1 Fehler, 2 falscher Aufruf, 3 Prüfung fehlgeschlagen");
        out.println();
        out.println("Beispiel");
        out.println("  run.sh --cli dose.png dose.dst --width 150 --profile Strichzeichnung --check");
    }

    /** Die Zusammenfassung nach einem Lauf, auf Deutsch. */
    private static final class Summary {

        private Summary() {
        }

        static void print(PrintStream out, Job job, Analysis a, Plan plan, List<String> notes, List<String> problems,
                          double seconds) {
            Map<String, Object> st = plan.stats;
            Machine m = job.settings.machine;
            out.println();
            out.printf(Locale.GERMANY, "Bild          : %s%n", job.input.getFileName());
            out.printf(Locale.GERMANY, "Größe         : %.1f × %.1f mm%n", a.widthMm, a.heightMm);
            out.printf(Locale.GERMANY, "Farben        : %d%n", plan.threads.size());
            for (int k = 0; k < plan.threads.size(); k++) {
                Plan.Thread t = plan.threads.get(k);
                String name = t.name == null || t.name.isBlank() || t.name.equalsIgnoreCase(t.hex()) ? "" : t.name;
                out.printf(Locale.GERMANY, "  %d. %s %-20s %,d Stiche%n", k + 1, t.hex(), name, needles(plan, k));
            }
            out.printf(Locale.GERMANY, "Stiche        : %,d Einstiche%n", intOf(st, "needles"));
            Number secs = number(st, "estimatedSeconds");
            if (secs != null) {
                out.printf(Locale.GERMANY, "Nähzeit       : ca. %s bei %d Stichen/min (ohne Pausen)%n",
                        duration(secs.longValue()), m.spm);
            }
            pauses(out, st);
            connectors(out, st);
            moves(out, st, m);
            spill(out, st);
            Number coverage = number(st, "coverageMin");
            if (coverage != null) {
                out.printf(Locale.GERMANY, "Abdeckung     : %.1f %% (schwächste Farbe)%n", coverage.doubleValue() * 100);
            }
            if (st.get("fitsHoop") instanceof Boolean fits) {
                out.printf(Locale.GERMANY, "Rahmen        : %s „%s“ (%.0f × %.0f mm)%n", fits ? "passt in"
                        : "passt NICHT in", m.hoopName, m.hoopWidthMm, m.hoopHeightMm);
            }
            for (Path p : outputs(job)) {
                out.printf(Locale.GERMANY, "Geschrieben   : %s (%,d Bytes)%n", p.toAbsolutePath(), size(p));
            }
            if (job.check) {
                out.println("Prüfung       : " + (problems.isEmpty() ? "keine Probleme" : problems.size()
                        + (problems.size() == 1 ? " Problem" : " Probleme")));
            }
            List<String> all = new ArrayList<>(a.notes);
            all.addAll(plan.notes);
            all.addAll(notes);
            all.forEach(n -> out.println("Hinweis       : " + n));
            plan.warnings.forEach(w -> out.println("Warnung       : " + w));
            out.printf(Locale.GERMANY, "Rechenzeit    : %.1f s%n", seconds);
        }

        /** „3 (2 Farbwechsel, 1 Schneide-Pause)“ und die ersten Pausen mit ihrer Stelle. */
        private static void pauses(PrintStream out, Map<String, Object> st) {
            int colors = intOf(st, "colorChanges");
            int trims = intOf(st, "trims");
            if (colors + trims == 0) {
                out.println("Pausen        : keine — alles in einem Zug");
                return;
            }
            List<String> kinds = new ArrayList<>();
            if (colors > 0) {
                kinds.add(colors + " Farbwechsel");
            }
            if (trims > 0) {
                kinds.add(trims + (trims == 1 ? " Schneide-Pause" : " Schneide-Pausen"));
            }
            out.printf(Locale.GERMANY, "Pausen        : %d (%s), jeweils hält die Maschine%n", colors + trims,
                    String.join(", ", kinds));
            List<?> list = st.get("pauses") instanceof List<?> l ? l : List.of();
            for (int i = 0; i < Math.min(LISTED_PAUSES, list.size()); i++) {
                if (list.get(i) instanceof Map<?, ?> p) {
                    out.printf(Locale.GERMANY, "  %d. %s nach %,d Stichen (%.1f m Faden)%n", i + 1,
                            "schnitt".equals(p.get("type")) ? "Schneide-Pause" : "Farbwechsel",
                            (long) value(p.get("needleIndex")), value(p.get("atMm")) / 1000);
                }
            }
            if (list.size() > LISTED_PAUSES) {
                out.printf(Locale.GERMANY, "  … und %d weitere%n", list.size() - LISTED_PAUSES);
            }
        }

        /** Verbindungsfaden: verdeckt / sichtbar (blank, auf Stickerei), Brücken und Fahrt nach Pausen. */
        private static void connectors(PrintStream out, Map<String, Object> st) {
            if (!(st.get("connectorMm") instanceof Map<?, ?> c)) {
                return;
            }
            if (c.get("hidden") instanceof Number hidden) {
                double bare = value(c.get("bare"));
                double onTop = value(c.get("onTop"));
                if (bare + onTop > 0) {
                    out.printf(Locale.GERMANY, "Verbindungen  : %,.0f mm verdeckt · %,.1f mm sichtbar (%,.1f mm auf "
                                    + "blankem Stoff, %,.1f mm auf Stickerei; längstes Stück %.1f mm)%n",
                            hidden.doubleValue(), bare + onTop, bare, onTop, value(c.get("longestVisible")));
                } else {
                    out.printf(Locale.GERMANY, "Verbindungen  : %,.0f mm, alle verdeckt%n", hidden.doubleValue());
                }
            } else {
                out.printf(Locale.GERMANY, "Verbindungen  : %,.0f mm innerhalb der Flächen · %,.0f mm Brücken%n",
                        value(c.get("travel")), value(c.get("bridge")));
            }
            List<String> more = new ArrayList<>();
            int bridges = intOf(st, "bridgesCount");
            if (bridges > 0) {
                more.add(String.format(Locale.GERMANY, "%d %s (%,.0f mm)", bridges, bridges == 1 ? "Brücke" : "Brücken",
                        value(c.get("bridge"))));
            }
            double pause = value(c.get("pause"));
            if (pause >= 0.5) {
                more.add(String.format(Locale.GERMANY, "%,.0f mm Fahrt nach Pausen (wird abgeschnitten)", pause));
            }
            if (!more.isEmpty()) {
                out.println("                " + String.join(" · ", more));
            }
        }

        /** Längste Bewegung gegen die Maschinengrenze, dazu alles, was sie überschreitet. */
        private static void moves(PrintStream out, Map<String, Object> st, Machine m) {
            Number max = number(st, "maxMoveMm");
            if (max == null) {
                return;
            }
            StringBuilder sb = new StringBuilder(String.format(Locale.GERMANY, "Längster Stich: %.1f mm (Grenze %.1f mm)",
                    max.doubleValue(), m.maxStepUnits() / 10.0));
            int over = intOf(st, "movesOverLimit");
            int unpaused = intOf(st, "unpausedJumps");
            if (over > 0) {
                sb.append(String.format(Locale.GERMANY, " — %d %s darüber", over, over == 1 ? "Stich" : "Stiche"));
            }
            if (unpaused > 0) {
                sb.append(String.format(Locale.GERMANY, " — %d %s ohne Pause", unpaused,
                        unpaused == 1 ? "Sprung" : "Sprünge"));
            }
            out.println(sb);
        }

        /**
         * Überstand: Motivfaden außerhalb der erlaubten Farbfläche ({@code spill…} von {@link Stats},
         * nur mit Bildanalyse), je Farbe, sofern dort etwas übersteht.
         */
        private static void spill(PrintStream out, Map<String, Object> st) {
            Number total = number(st, "spillMm");
            if (total == null) {
                return;
            }
            if (total.doubleValue() < 0.05) {
                out.println("Überstand     : keiner — alles Motivgarn liegt in seinen Farbflächen");
                return;
            }
            out.printf(Locale.GERMANY, "Überstand     : %,.1f mm Faden außerhalb der Farbflächen (weitester Einstich "
                    + "%.2f mm daneben)%n", total.doubleValue(), value(st.get("maxSpillMm")));
            if (st.get("spill") instanceof List<?> list) {
                for (Object o : list) {
                    if (o instanceof Map<?, ?> l && value(l.get("spillMm")) > 0) {
                        out.printf(Locale.GERMANY, "  %s: %,.1f mm (bis %.2f mm)%n", l.get("name"),
                                value(l.get("spillMm")), value(l.get("maxSpillMm")));
                    }
                }
            }
        }

        private static double value(Object o) {
            return o instanceof Number n ? n.doubleValue() : 0;
        }

        private static int intOf(Map<String, Object> st, String key) {
            return st.get(key) instanceof Number n ? n.intValue() : 0;
        }

        private static Number number(Map<String, Object> st, String key) {
            return st.get(key) instanceof Number n ? n : null;
        }

        private static String duration(long seconds) {
            return seconds >= 3600
                    ? String.format(Locale.GERMANY, "%d:%02d h", seconds / 3600, (seconds % 3600) / 60)
                    : String.format(Locale.GERMANY, "%d:%02d min", seconds / 60, seconds % 60);
        }

        private static long size(Path p) {
            try {
                return Files.size(p);
            } catch (IOException e) {
                return -1;
            }
        }
    }
}
