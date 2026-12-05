package stick.eval;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import stick.image.Analysis;
import stick.image.Analyzer;
import stick.image.ImageLoader;
import stick.io.DstCheck;
import stick.io.DstOptions;
import stick.io.DstWriter;
import stick.io.PngRenderer;
import stick.io.RenderOptions;
import stick.plan.Coverage;
import stick.plan.DesignPlanner;
import stick.plan.Plan;
import stick.plan.Stats;
import stick.plan.StitchList;
import stick.plan.Visibility;
import stick.settings.FillType;
import stick.settings.Machine;
import stick.settings.OutlineType;
import stick.settings.Settings;
import stick.stitch.Kind;
import stick.util.Cancel;
import stick.util.Json;
import stick.util.Progress;

/**
 * Auswertung von Ende zu Ende: Bild → Analyse → Planung → Kennzahlen → Dateien.
 *
 * <p>Je Fall entstehen im Ausgabeordner {@code <fall>.dst}, {@code <fall>.png} (Stickbild,
 * Verbindungen grell), {@code <fall>-sicht.png} (Verbindungen nach {@link Visibility}:
 * grün verdeckt, orange obenauf, rot auf Stoff, blau gestrichelt Fahrt nach Pause) und eine
 * JSON-Zeile in {@code metrics.jsonl} (mit {@code spillWorst}: je Farbe der am weitesten
 * überstehende Einstich, Lage, Art und Index — zum Nachsehen); am Ende eine Markdown-Tabelle
 * ({@code summary.md} und Standardausgabe), auch mit Überstand ({@code spillMm},
 * {@code maxSpillMm}, siehe {@link Stats}). Mit {@code --compare} liest zusätzlich das Python-Werkzeug
 * {@code evaldst.py} (pyembroidery, wie das Backend) alle geschriebenen DST-Dateien — eine
 * unabhängige Gegenprobe der Zählungen.</p>
 *
 * <pre>
 * java -cp classes stick.eval.EvalMain [--out ordner] [--samples ordner] [--suite]
 *      [--width mm] [--fill art] [--outline art] [bild ...]
 *      [--pxmm n] [--twice] [--warmup] [--compare] [--python pfad] [--evaldst pfad]
 * </pre>
 * <p>{@code --width/--fill/--outline} gelten für die danach genannten Bilder. Ohne Bilder läuft
 * {@code --suite}: die sechs Beispielbilder bei 80 mm (Automatik), {@code dose-linien.png} bei
 * 150 mm, {@code drache.png} bei 120 mm und {@code logo.png} mit jeder Stichart.
 * {@code --twice} plant jeden Fall zweimal und prüft, ob das Ergebnis gleich ist.</p>
 */
public final class EvalMain {

    /** Längste Bildseite der Prüfbilder in Pixeln. */
    private static final int MAX_RENDER_PX = 4000;

    /** Ein Auswertungsfall. {@code fill}/{@code outline} {@code null} = Standard der Einstellungen. */
    record Case(String name, Path image, double widthMm, FillType fill, OutlineType outline) {

        static Case of(Path image, double widthMm, FillType fill, OutlineType outline) {
            String stem = image.getFileName().toString().replaceFirst("\\.[^.]+$", "");
            String name = stem + (fill != null ? "_" + fill.key : "") + (outline != null ? "_rand-" + outline.key : "")
                    + "_" + Math.round(widthMm);
            return new Case(name, image, widthMm, fill, outline);
        }

        Settings settings() {
            Settings s = new Settings();
            s.widthMm = widthMm;
            s.keepAspect = true;
            if (fill != null) {
                s.style.fill = fill;
            }
            if (outline != null) {
                s.style.outline = outline;
            }
            return s;
        }
    }

    /** Aufrufoptionen. */
    static final class Options {
        Path out = Paths.get("build", "eval");
        Path samples = Paths.get("samples");
        double pxPerMm = 10;
        boolean twice;
        boolean warmup;
        boolean compare;
        String python = Paths.get("..", "embroidery_backend", ".venv", "bin", "python").toString();
        String evaldst = System.getenv().getOrDefault("EVALDST", Paths.get("tools", "evaldst.py").toString());
        final List<Case> cases = new ArrayList<>();
    }

    private EvalMain() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        Options o = parse(args);
        Files.createDirectories(o.out);
        if (o.warmup && !o.cases.isEmpty()) {
            runQuietly(o.cases.get(0));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        Path jsonl = o.out.resolve("metrics.jsonl");
        StringBuilder lines = new StringBuilder();
        for (Case c : o.cases) {
            System.err.println("… " + c.name);
            Map<String, Object> row = run(c, o);
            rows.add(row);
            lines.append(Json.write(row, false)).append('\n');
            Files.writeString(jsonl, lines, StandardCharsets.UTF_8);
        }
        StringBuilder md = new StringBuilder();
        md.append("## Auswertung\n\n").append(Summary.table(rows)).append('\n');
        if (o.compare) {
            List<Object> py = evaldst(o, rows);
            md.append("\n## Gegenprobe mit evaldst.py (pyembroidery, Lesart des Backends)\n\n")
                    .append(Summary.compare(rows, py)).append('\n');
            Files.writeString(o.out.resolve("evaldst.json"), Json.write(py, true), StandardCharsets.UTF_8);
        }
        Files.writeString(o.out.resolve("summary.md"), md, StandardCharsets.UTF_8);
        System.out.print(md);
        System.err.println("Ausgabe: " + o.out.toAbsolutePath());
    }

    // ------------------------------------------------------------------ Aufruf

    static Options parse(String[] args) {
        Options o = new Options();
        double width = 80;
        FillType fill = null;
        OutlineType outline = null;
        boolean suite = false;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--out" -> o.out = Paths.get(value(args, ++i, a));
                case "--samples" -> o.samples = Paths.get(value(args, ++i, a));
                case "--suite" -> suite = true;
                case "--width" -> width = Double.parseDouble(value(args, ++i, a));
                case "--fill" -> fill = FillType.fromKey(value(args, ++i, a));
                case "--outline" -> outline = OutlineType.fromKey(value(args, ++i, a));
                case "--pxmm" -> o.pxPerMm = Double.parseDouble(value(args, ++i, a));
                case "--twice" -> o.twice = true;
                case "--warmup" -> o.warmup = true;
                case "--compare" -> o.compare = true;
                case "--python" -> o.python = value(args, ++i, a);
                case "--evaldst" -> o.evaldst = value(args, ++i, a);
                default -> {
                    if (a.startsWith("--")) {
                        throw new IllegalArgumentException("Unbekannte Option " + a);
                    }
                    o.cases.add(Case.of(Paths.get(a), width, fill, outline));
                }
            }
        }
        if (suite || o.cases.isEmpty()) {
            o.cases.addAll(suite(o.samples));
        }
        if (o.compare && !Files.isRegularFile(Paths.get(o.evaldst))) {
            throw new IllegalArgumentException("--compare: " + o.evaldst + " fehlt (Pfad mit --evaldst oder EVALDST=…)");
        }
        return o;
    }

    private static String value(String[] args, int i, String option) {
        if (i >= args.length) {
            throw new IllegalArgumentException(option + " braucht einen Wert");
        }
        return args[i];
    }

    /** Die Standardfälle aus SPEC-B §B6. */
    static List<Case> suite(Path samples) {
        List<Case> cases = new ArrayList<>();
        for (String name : List.of("logo", "silhouette", "strichzeichnung", "transparenz", "verlauf",
                "weiss-auf-dunkel")) {
            cases.add(Case.of(samples.resolve(name + ".png"), 80, null, null));
        }
        cases.add(Case.of(samples.resolve("dose-linien.png"), 150, null, null));
        cases.add(Case.of(samples.resolve("drache.png"), 120, null, null));
        Path logo = samples.resolve("logo.png");
        for (FillType f : List.of(FillType.TATAMI, FillType.CROSS, FillType.WAVE, FillType.NOISE,
                FillType.CONCENTRIC, FillType.SPIRAL)) {
            cases.add(Case.of(logo, 80, f, null));
        }
        cases.add(Case.of(logo, 80, FillType.TATAMI, OutlineType.SATIN));
        return cases;
    }

    // ------------------------------------------------------------------ Ein Fall

    private static void runQuietly(Case c) {
        try {
            Settings s = c.settings();
            Analysis a = Analyzer.analyze(ImageLoader.load(c.image), s, Cancel.NEVER, Progress.NONE);
            Stats.compute(DesignPlanner.plan(a, s, Cancel.NEVER, Progress.NONE), s, a.labels);
        } catch (IOException | RuntimeException e) {
            System.err.println("Aufwärmen fehlgeschlagen: " + e);
        }
    }

    /** Führt einen Fall aus; Fehler landen in der Zeile statt den Lauf abzubrechen. */
    static Map<String, Object> run(Case c, Options o) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", c.name);
        row.put("image", c.image.toString());
        row.put("widthMm", c.widthMm);
        row.put("fill", c.fill == null ? "auto" : c.fill.key);
        row.put("outline", c.outline == null ? "none" : c.outline.key);
        Map<String, Object> t = new LinkedHashMap<>();
        row.put("timings", t);
        long start = System.nanoTime();
        try {
            Settings s = c.settings();
            long t0 = System.nanoTime();
            BufferedImage img = ImageLoader.load(c.image);
            t.put("loadMs", ms(t0));
            t0 = System.nanoTime();
            Analysis a = Analyzer.analyze(img, s, Cancel.NEVER, Progress.NONE);
            t.put("analyzeMs", ms(t0));
            row.put("analysis", analysis(a));
            t0 = System.nanoTime();
            Plan plan = DesignPlanner.plan(a, s, Cancel.NEVER, Progress.NONE);
            t.put("planMs", ms(t0));
            if (o.twice) {
                row.put("deterministic", same(plan.stitches, DesignPlanner.plan(a, s, Cancel.NEVER,
                        Progress.NONE).stitches));
            }
            t0 = System.nanoTime();
            Stats.compute(plan, s, a.labels);
            t.put("statsMs", ms(t0));
            row.put("spillWorst", spillWorst(plan, a, s));
            row.put("threads", threads(plan));
            row.put("stats", plan.stats);
            row.put("notes", plan.notes);
            row.put("warnings", plan.warnings);
            Path dst = o.out.resolve(c.name + ".dst");
            t0 = System.nanoTime();
            DstWriter.write(plan, dst, DstOptions.defaults());
            t.put("writeMs", ms(t0));
            t0 = System.nanoTime();
            row.put("dstCheck", check(DstCheck.analyze(dst, s.machine)));
            t.put("checkMs", ms(t0));
            t0 = System.nanoTime();
            Map<String, Object> files = new LinkedHashMap<>();
            files.put("dst", dst.getFileName().toString());
            files.putAll(render(plan, c, o));
            row.put("files", files);
            t.put("renderMs", ms(t0));
            row.put("ok", true);
        } catch (IOException | RuntimeException e) {
            row.put("ok", false);
            row.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        t.put("totalMs", ms(start));
        return row;
    }

    private static Map<String, Object> analysis(Analysis a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("widthMm", round1(a.widthMm));
        m.put("heightMm", round1(a.heightMm));
        m.put("mode", a.modeUsed.name());
        m.put("layers", a.labels.count());
        List<Object> islands = new ArrayList<>();
        for (int l = 0; l < a.labels.count(); l++) {
            islands.add(a.labels.islands(l));
        }
        m.put("islands", islands);
        return m;
    }

    /** Je Farbe der fernste überstehende Einstich (Lage) — zum Nachsehen im Stickbild. */
    private static List<Object> spillWorst(Plan plan, Analysis a, Settings s) {
        List<Object> out = new ArrayList<>();
        for (Coverage.Spill sp : Coverage.spill(plan, a.labels, s)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("layer", sp.layer());
            m.put("maxSpillMm", Math.round(sp.maxSpillMm() * 100) / 100.0);
            m.put("x", round1(sp.worstX()));
            m.put("y", round1(sp.worstY()));
            StitchList st = plan.stitches;
            for (int i = 0; i < st.size(); i++) {
                if (st.isNeedle(i) && st.layer(i) == sp.layer() && st.x(i) == sp.worstX() && st.y(i) == sp.worstY()) {
                    m.put("kind", Kind.key(st.kind(i)));
                    m.put("index", i);
                    break;
                }
            }
            out.add(m);
        }
        return out;
    }

    private static List<Object> threads(Plan plan) {
        List<Object> out = new ArrayList<>();
        for (Plan.Thread th : plan.threads) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rgb", th.hex());
            m.put("name", th.name);
            m.put("layer", th.layer);
            out.add(m);
        }
        return out;
    }

    private static Map<String, Object> check(DstCheck.Report r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("problems", r.problems);
        m.put("needles", r.needles);
        m.put("trims", r.trims);
        m.put("colorChanges", r.colorChanges);
        m.put("handMoves", r.handMoves);
        m.put("maxMoveUnits", r.maxMoveUnits);
        m.put("movesOverLimit", r.movesOverLimit);
        return m;
    }

    /** Gleiche Stichfolge (Befehl, Lage, Art, Ebene je Eintrag)? */
    private static boolean same(StitchList a, StitchList b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.cmd(i) != b.cmd(i) || a.x(i) != b.x(i) || a.y(i) != b.y(i) || a.kind(i) != b.kind(i)
                    || a.layer(i) != b.layer(i)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ Bilder

    /** Stickbild (Verbindungen grell) und Sichtbarkeitsbild; Dateinamen. */
    private static Map<String, Object> render(Plan plan, Case c, Options o) throws IOException {
        Map<String, Object> files = new LinkedHashMap<>();
        if (plan.isEmpty()) {
            return files;
        }
        double[] b = plan.stitches.bounds();
        RenderOptions opts = RenderOptions.defaults();
        double longest = Math.max(b[2] - b[0], b[3] - b[1]) + 2 * opts.marginMm;
        double ppm = Math.min(o.pxPerMm, MAX_RENDER_PX / longest);
        opts.highlightConnectors = true;
        Path png = o.out.resolve(c.name + ".png");
        ImageIO.write(PngRenderer.render(plan, ppm, opts), "png", png.toFile());
        files.put("png", png.getFileName().toString());
        opts.highlightConnectors = false;
        BufferedImage vis = PngRenderer.render(plan, ppm, opts);
        drawVisibility(vis, plan, b, ppm, opts.marginMm);
        Path visPng = o.out.resolve(c.name + "-sicht.png");
        ImageIO.write(vis, "png", visPng.toFile());
        files.put("visibility", visPng.getFileName().toString());
        return files;
    }

    /** Stickerei aufgehellt, darüber die Verbindungen in den Farben ihrer Klasse. */
    private static void drawVisibility(BufferedImage img, Plan plan, double[] b, double ppm, double margin) {
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(new Color(255, 255, 255, 150));
            g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            legend(g);
            g.scale(ppm, ppm);
            g.translate(margin - b[0], margin - b[1]);
            float px = (float) (1 / ppm);
            BasicStroke hidden = new BasicStroke(Math.max(0.15f, 1.2f * px));
            BasicStroke shown = new BasicStroke(Math.max(0.35f, 2.5f * px), BasicStroke.CAP_ROUND,
                    BasicStroke.JOIN_ROUND);
            BasicStroke pause = new BasicStroke(Math.max(0.15f, 1.2f * px), BasicStroke.CAP_BUTT,
                    BasicStroke.JOIN_ROUND, 10f, new float[]{Math.max(0.8f, 5 * px), Math.max(0.5f, 3 * px)}, 0f);
            Color[] colors = {new Color(0x1A, 0x9E, 0x3F, 170), new Color(0xF0, 0x8C, 0x00),
                    new Color(0xE0, 0x10, 0x20)};
            Color pauseColor = new Color(0x2050D0);
            Line2D.Double line = new Line2D.Double();
            StitchList s = plan.stitches;
            Visibility.classify(s, (entry, ax, ay, bx, by, cls) -> {
                line.setLine(ax, ay, bx, by);
                boolean isPause = s.kind(entry) == Kind.PAUSE_TRAVEL;
                g.setStroke(isPause ? pause : cls == Visibility.HIDDEN ? hidden : shown);
                g.setColor(isPause ? pauseColor : colors[cls]);
                g.draw(line);
            });
        } finally {
            g.dispose();
        }
    }

    private static void legend(Graphics2D g) {
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        String[] text = {"verdeckt", "obenauf", "auf Stoff", "nach Pause"};
        Color[] colors = {new Color(0x1A9E3F), new Color(0xF08C00), new Color(0xE01020), new Color(0x2050D0)};
        for (int k = 0; k < text.length; k++) {
            g.setColor(colors[k]);
            g.fillRect(8, 8 + 18 * k, 14, 10);
            g.setColor(Color.DARK_GRAY);
            g.drawString(text[k], 28, 18 + 18 * k);
        }
    }

    // ------------------------------------------------------------------ Gegenprobe

    /** Ruft evaldst.py mit allen geschriebenen DST-Dateien auf; Ergebnis: eine Map je Datei. */
    private static List<Object> evaldst(Options o, List<Map<String, Object>> rows)
            throws IOException, InterruptedException {
        List<String> files = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("ok"))) {
                files.add(o.out.resolve(r.get("case") + ".dst").toString());
            }
        }
        if (files.isEmpty()) {
            return List.of();
        }
        // Grenzen um eine halbe Einheit verschoben: Python rechnet mit mm-Differenzen wie
        // −16,6 − (−16,9) = 0,29999…; solche Gleitkommareste sollen nicht zählen.
        Machine m = new Settings().machine;
        String crit = String.format(Locale.ROOT, "%.3f", (m.maxStepUnits() + 0.5) / 10.0);
        String shortMm = String.format(Locale.ROOT, "%.3f", m.minStitchMm - 0.005);
        List<String> cmd = new ArrayList<>(List.of(o.python, o.evaldst, "--json", "-", "--crit", crit,
                "--short", shortMm));
        cmd.addAll(files);
        long t0 = System.nanoTime();
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String out;
        try (InputStream in = p.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!p.waitFor(10, TimeUnit.MINUTES) || p.exitValue() != 0) {
            throw new IOException("evaldst.py ist fehlgeschlagen (Rückgabe " + p.exitValue() + ")");
        }
        System.err.printf(Locale.ROOT, "evaldst.py: %d Dateien in %d ms%n", files.size(), ms(t0));
        Object parsed = Json.parse(out);
        return parsed instanceof List<?> list ? new ArrayList<>(list) : List.of();
    }

    // ------------------------------------------------------------------ Hilfen

    static long ms(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }

    static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
