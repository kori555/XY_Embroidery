package stick.plan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import stick.image.LabelMap;
import stick.settings.Machine;
import stick.settings.Settings;
import stick.stitch.Kind;

/**
 * Kennzahlen eines fertigen Plans für Oberfläche, Kommandozeile und Auswertung.
 *
 * <p>{@link #compute} füllt {@link Plan#stats} (vorher geleert) und ergänzt
 * {@link Plan#warnings}/{@link Plan#notes} um deutsche Sätze — nur solche, die noch nicht
 * darin stehen, damit ein zweiter Aufruf nichts verdoppelt. Werte sind JSON-tauglich: Zahlen,
 * Wahrheitswerte, Listen, Maps; Längen in mm auf 0,1 gerundet, Anteile auf 0,001.</p>
 *
 * <p>Begriffe: Ein <em>Einstich</em> ist jeder STITCH- oder JUMP-Eintrag (auf dieser
 * Maschine wird beides genäht). Eine <em>Bewegung</em> führt vom vorigen zum nächsten
 * Einstich; ihr Faden gehört zur Garnfarbe des Ziels und zur Art ({@link Kind}) des Ziels.
 * <em>Gekurbelt</em> sind JUMPs direkt nach einer Pause (Schnitt, Farbwechsel) — diese fährt
 * der Nutzer von Hand; sie zählen nicht gegen die Maschinengrenze.</p>
 *
 * <h2>Schlüssel</h2>
 * <table>
 *   <caption>Inhalt von {@code plan.stats}</caption>
 *   <tr><th>Schlüssel</th><th>Typ</th><th>Bedeutung</th></tr>
 *   <tr><td>needles</td><td>int</td><td>Einstiche (STITCH + JUMP)</td></tr>
 *   <tr><td>stitchRecords</td><td>int</td><td>STITCH-Einträge</td></tr>
 *   <tr><td>jumpRecords</td><td>int</td><td>JUMP-Einträge (Anfahrt, gekurbelte Wege)</td></tr>
 *   <tr><td>trims</td><td>int</td><td>Schneide-Pausen (TRIM)</td></tr>
 *   <tr><td>colorChanges</td><td>int</td><td>Farbwechsel</td></tr>
 *   <tr><td>threadMm</td><td>mm</td><td>aller genähte Faden einschließlich Verbindungen und
 *       gekurbelter Wege</td></tr>
 *   <tr><td>threadMmPerThread</td><td>[mm]</td><td>dasselbe je Garnfarbe (Farbblock)</td></tr>
 *   <tr><td>needlesPerThread</td><td>[int]</td><td>Einstiche je Garnfarbe</td></tr>
 *   <tr><td>connectorMm</td><td>Map</td><td>Verbindungsfaden: {@code hidden}, {@code onTop},
 *       {@code bare} (TRAVEL + BRIDGE nach {@link Visibility}: verdeckt / sichtbar auf
 *       Stickerei / sichtbar auf Stoff), {@code pause} (PAUSE_TRAVEL, wird abgeschnitten),
 *       {@code travel}, {@code bridge} (mm je Art) und {@code longestVisible} (längstes
 *       zusammenhängend sichtbares Stück)</td></tr>
 *   <tr><td>connectorDetailMm</td><td>Map</td><td>je Art ({@code travel}, {@code bridge},
 *       {@code pause}) eine Map {@code hidden}/{@code onTop}/{@code bare}</td></tr>
 *   <tr><td>bridgesCount</td><td>int</td><td>Brücken (zusammenhängende BRIDGE-Folgen; hin und
 *       zurück zählt doppelt)</td></tr>
 *   <tr><td>pauses</td><td>[Map]</td><td>je Pause {@code index} (Eintrag), {@code type}
 *       („farbwechsel“/„schnitt“), {@code atMm} (Faden bis dahin), {@code needleIndex}
 *       (Einstiche davor)</td></tr>
 *   <tr><td>maxMoveUnits</td><td>int</td><td>längste Bewegung, die die Maschine selbst fährt
 *       (0,1-mm-Einheiten, Tschebyschew, gerundete Lagen; ohne gekurbelte)</td></tr>
 *   <tr><td>maxMoveMm</td><td>mm</td><td>dasselbe in mm</td></tr>
 *   <tr><td>maxStepUnits</td><td>int</td><td>Grenze der Maschine ({@link Machine#maxStepUnits()})</td></tr>
 *   <tr><td>movesOverLimit</td><td>int</td><td>STITCH-Bewegungen über der Grenze</td></tr>
 *   <tr><td>unpausedJumps</td><td>int</td><td>JUMPs ohne Pause davor (würden mit voller
 *       Geschwindigkeit genäht; soll 0 sein)</td></tr>
 *   <tr><td>handJumps</td><td>int</td><td>gekurbelte JUMPs nach Pausen</td></tr>
 *   <tr><td>shortStitches</td><td>int</td><td>STITCH-Bewegungen kürzer als
 *       {@link Machine#minStitchMm}, ohne Vernähstiche und ohne Länge 0</td></tr>
 *   <tr><td>zeroStitches</td><td>int</td><td>STITCH-Bewegungen der Länge 0 (ohne Vernähstiche)</td></tr>
 *   <tr><td>estimatedSeconds</td><td>s</td><td>Einstiche · 60 / Stiche pro Minute (ohne Pausen)</td></tr>
 *   <tr><td>designWidthMm, designHeightMm</td><td>mm</td><td>Ausdehnung der Einstiche</td></tr>
 *   <tr><td>bbox</td><td>[mm]</td><td>{minX, minY, maxX, maxY} (leer ohne Einstiche)</td></tr>
 *   <tr><td>fitsHoop</td><td>bool</td><td>passt mittig in den Rahmen, Ecken gerundet mit
 *       {@link Machine#hoopCornerMm}</td></tr>
 *   <tr><td>overflowXmm, overflowYmm</td><td>mm</td><td>so weit ist das Muster breiter/höher
 *       als der Rahmen</td></tr>
 *   <tr><td>coverage</td><td>[Map]</td><td>nur mit Bildanalyse: je Farbe {@code layer},
 *       {@code name}, {@code fraction}, {@code areaFraction}, {@code lineFraction}
 *       (je 0…1; 1 = nichts zu prüfen), {@code areaPixels}, {@code linePixels} — siehe
 *       {@link Coverage}</td></tr>
 *   <tr><td>coverageMin</td><td>0…1</td><td>kleinster Anteil über alle Farben</td></tr>
 *   <tr><td>spill</td><td>[Map]</td><td>nur mit Bildanalyse: Überstand je gestickter Farbe
 *       {@code layer}, {@code name}, {@code spillMm} (Motivfaden — Füllung, Unterlage, Satin,
 *       Linie, Kontur — der mehr als 0,3 mm außerhalb der erlaubten Fläche liegt),
 *       {@code maxSpillMm} (so weit liegt der fernste Einstich außerhalb; 0,01 mm genau).
 *       Erlaubt ist die Fläche der Farbe, um die Überlappung in später gestickte Farben
 *       erweitert, dazu ringsum der Zugausgleich — siehe {@link Coverage#spill}</td></tr>
 *   <tr><td>spillMm</td><td>mm</td><td>Summe von {@code spillMm} über alle Farben</td></tr>
 *   <tr><td>maxSpillMm</td><td>mm</td><td>größtes {@code maxSpillMm}; über 0,5 mm warnt die
 *       Planung</td></tr>
 * </table>
 */
public final class Stats {

    /** Sichtbare Verbindungen unter dieser Länge (mm) sind keinen Hinweis wert. */
    private static final double NOTE_VISIBLE_MM = 1.0;
    /**
     * Spielraum über „Brücken nähen bis“, bevor ein sichtbares Stück als Warnung gilt: Die
     * Planung misst in Zellen von 0,25 mm, die Nachrechnung in 0,05-mm-Schritten.
     */
    private static final double BRIDGE_TOL_MM = 0.5;

    private Stats() {
    }

    /**
     * Kennzahlen ohne Wissen über die Sticharten; die Abdeckung (nur mit {@code labels})
     * entscheidet Linie oder Fläche allein am Faden.
     *
     * @param labels Bildanalyse für die Abdeckungsprüfung; {@code null} = ohne
     * @return {@code plan.stats}
     */
    public static Map<String, Object> compute(Plan plan, Machine machine, LabelMap labels) {
        return compute(plan, machine, labels, null);
    }

    /** Wie {@link #compute(Plan, Machine, LabelMap)}, mit den Sticharten aus den Einstellungen. */
    public static Map<String, Object> compute(Plan plan, Settings settings, LabelMap labels) {
        return compute(plan, settings.machine, labels, settings);
    }

    private static Map<String, Object> compute(Plan plan, Machine m, LabelMap labels, Settings settings) {
        Map<String, Object> st = plan.stats;
        st.clear();
        Counts c = Counts.of(plan.stitches, Math.max(1, plan.threads.size()), m);
        st.put("needles", c.needles);
        st.put("stitchRecords", c.stitchRecords);
        st.put("jumpRecords", c.jumpRecords);
        st.put("trims", c.trims);
        st.put("colorChanges", c.colorChanges);
        st.put("threadMm", mm(c.thread));
        List<Object> perThread = new ArrayList<>();
        List<Object> needlesPer = new ArrayList<>();
        for (int t = 0; t < c.perThread.length; t++) {
            perThread.add(mm(c.perThread[t]));
            needlesPer.add(c.needlesPer[t]);
        }
        st.put("threadMmPerThread", perThread);
        st.put("needlesPerThread", needlesPer);
        // Sichtbarkeit, Abdeckung und Überstand lesen nur den fertigen Plan: nebeneinander rechnen.
        CompletableFuture<List<Coverage.Layer>> coverage = labels == null ? null
                : CompletableFuture.supplyAsync(() -> Coverage.check(plan, labels, settings));
        CompletableFuture<List<Coverage.Spill>> spill = labels == null ? null
                : CompletableFuture.supplyAsync(() -> Coverage.spill(plan, labels, settings));
        Visibility.Result vis = Visibility.classify(plan);
        putConnectors(st, c, vis);
        st.put("bridgesCount", c.bridges);
        st.put("pauses", c.pauses);
        st.put("maxMoveUnits", c.maxMove);
        st.put("maxMoveMm", c.maxMove / 10.0);
        st.put("maxStepUnits", m.maxStepUnits());
        st.put("movesOverLimit", c.overLimit);
        st.put("unpausedJumps", c.unpausedJumps);
        st.put("handJumps", c.handJumps);
        st.put("shortStitches", c.shortStitches);
        st.put("zeroStitches", c.zeroStitches);
        st.put("estimatedSeconds", Math.round(c.needles * 60.0 / Math.max(1, m.spm)));
        Size size = Size.of(plan.stitches, m);
        size.put(st);
        messages(plan, c, vis, size, m);
        if (labels != null) {
            putCoverage(plan, join(coverage));
            putSpill(plan, join(spill));
        }
        return st;
    }

    private static void putConnectors(Map<String, Object> st, Counts c, Visibility.Result vis) {
        Map<String, Object> conn = new LinkedHashMap<>();
        conn.put("hidden", mm(vis.hiddenMm()));
        conn.put("onTop", mm(vis.onTopMm()));
        conn.put("bare", mm(vis.bareMm()));
        conn.put("pause", mm(c.kindMm[Kind.PAUSE_TRAVEL]));
        conn.put("travel", mm(c.kindMm[Kind.TRAVEL]));
        conn.put("bridge", mm(c.kindMm[Kind.BRIDGE]));
        conn.put("longestVisible", mm(vis.longestVisibleMm()));
        st.put("connectorMm", conn);
        Map<String, Object> detail = new LinkedHashMap<>();
        for (byte k : new byte[]{Kind.TRAVEL, Kind.BRIDGE, Kind.PAUSE_TRAVEL}) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("hidden", mm(vis.mm(k, Visibility.HIDDEN)));
            d.put("onTop", mm(vis.mm(k, Visibility.ON_TOP)));
            d.put("bare", mm(vis.mm(k, Visibility.BARE)));
            detail.put(Kind.key(k), d);
        }
        st.put("connectorDetailMm", detail);
    }

    private static void putCoverage(Plan plan, List<Coverage.Layer> layers) {
        List<Object> list = new ArrayList<>();
        double min = 1;
        for (Coverage.Layer l : layers) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("layer", l.layer());
            o.put("name", l.name());
            o.put("fraction", fraction(l.fraction()));
            o.put("areaFraction", fraction(l.areaFraction()));
            o.put("lineFraction", fraction(l.lineFraction()));
            o.put("areaPixels", l.areaPixels());
            o.put("linePixels", l.linePixels());
            list.add(o);
            min = Math.min(min, l.fraction());
        }
        plan.stats.put("coverage", list);
        plan.stats.put("coverageMin", fraction(min));
        Coverage.warnings(layers).forEach(w -> addOnce(plan.warnings, w));
    }

    private static void putSpill(Plan plan, List<Coverage.Spill> layers) {
        List<Object> list = new ArrayList<>();
        double total = 0;
        double max = 0;
        for (Coverage.Spill l : layers) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("layer", l.layer());
            o.put("name", l.name());
            o.put("spillMm", mm(l.spillMm()));
            o.put("maxSpillMm", round2(l.maxSpillMm()));
            list.add(o);
            total += l.spillMm();
            max = Math.max(max, l.maxSpillMm());
        }
        plan.stats.put("spill", list);
        plan.stats.put("spillMm", mm(total));
        plan.stats.put("maxSpillMm", round2(max));
        Coverage.spillWarnings(layers).forEach(w -> addOnce(plan.warnings, w));
    }

    /** Deutsche Warnungen (Maschine, Rahmen) und Hinweise (sichtbare Verbindungen). */
    private static void messages(Plan plan, Counts c, Visibility.Result vis, Size size, Machine m) {
        if (c.overLimit > 0) {
            addOnce(plan.warnings, String.format(Locale.GERMANY, "%d %s länger als %.1f mm — so weit fährt der "
                    + "Rahmen je Stich nicht sicher.", c.overLimit, c.overLimit == 1 ? "Stich ist" : "Stiche sind",
                    m.maxStepUnits() / 10.0));
        }
        if (c.unpausedJumps > 0) {
            addOnce(plan.warnings, String.format(Locale.GERMANY, "%d %s ohne Pause davor — die Maschine näht sie "
                    + "mit voller Geschwindigkeit.", c.unpausedJumps, c.unpausedJumps == 1 ? "Sprung" : "Sprünge"));
        }
        if (c.needles > 0 && !size.fits) {
            addOnce(plan.warnings, size.overX > 0 || size.overY > 0
                    ? String.format(Locale.GERMANY, "Das Muster (%.1f × %.1f mm) ist größer als der Rahmen „%s“ "
                            + "(%.0f × %.0f mm).", size.width, size.height, m.hoopName, m.hoopWidthMm, m.hoopHeightMm)
                    : String.format(Locale.GERMANY, "Das Muster (%.1f × %.1f mm) ragt in die abgerundeten Ecken "
                            + "des Rahmens „%s“.", size.width, size.height, m.hoopName));
        }
        if (m.maxBridgeMm > 0 && vis.longestVisibleMm() > m.maxBridgeMm + BRIDGE_TOL_MM) {
            // Die Planung schneidet längere Stücke; bleibt trotzdem eines (die Planung hielt
            // es für überstickt, die spätere Farbe deckt es aber nicht), soll das auffallen.
            addOnce(plan.warnings, String.format(Locale.GERMANY, "Ein Stück Verbindungsfaden bleibt %.1f mm am Stück "
                    + "sichtbar — mehr als „Brücken nähen bis“ (%.0f mm). Nach dem Sticken prüfen und "
                    + "gegebenenfalls abschneiden.", vis.longestVisibleMm(), m.maxBridgeMm));
        }
        if (vis.bareMm() + vis.onTopMm() >= NOTE_VISIBLE_MM) {
            addOnce(plan.notes, String.format(Locale.GERMANY, "Sichtbarer Verbindungsfaden: %.0f mm auf freiem Stoff, "
                            + "%.0f mm auf schon gestickten Flächen (längstes Stück %.1f mm).", vis.bareMm(),
                    vis.onTopMm(), vis.longestVisibleMm()));
        }
    }

    /** Ergebnis einer Nebenrechnung; ihre Ausnahme kommt unverpackt beim Aufrufer an. */
    private static <T> T join(CompletableFuture<T> f) {
        try {
            return f.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            if (e.getCause() instanceof Error err) {
                throw err;
            }
            throw e;
        }
    }

    private static void addOnce(List<String> list, String text) {
        if (!list.contains(text)) {
            list.add(text);
        }
    }

    private static double mm(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double fraction(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static long units(double mm) {
        return Math.round(mm * 10.0);
    }

    /** Zählungen in einem Durchlauf über die Stichfolge. */
    private static final class Counts {
        int needles;
        int stitchRecords;
        int jumpRecords;
        int trims;
        int colorChanges;
        int bridges;
        int maxMove;
        int overLimit;
        int unpausedJumps;
        int handJumps;
        int shortStitches;
        int zeroStitches;
        double thread;
        final double[] perThread;
        final int[] needlesPer;
        final double[] kindMm = new double[Kind.COUNT];
        final List<Object> pauses = new ArrayList<>();

        private Counts(int threads) {
            perThread = new double[threads];
            needlesPer = new int[threads];
        }

        static Counts of(StitchList s, int threads, Machine m) {
            Counts c = new Counts(threads);
            int limit = m.maxStepUnits();
            int block = 0;
            boolean paused = true;
            byte prevKind = -1;
            int prev = -1;
            for (int i = 0; i < s.size(); i++) {
                byte cmd = s.cmd(i);
                if (cmd == StitchList.TRIM || cmd == StitchList.COLOR_CHANGE) {
                    c.pause(i, cmd);
                    if (cmd == StitchList.COLOR_CHANGE) {
                        block = Math.min(block + 1, threads - 1);
                    }
                    paused = true;
                    continue;
                }
                if (!s.isNeedle(i)) {
                    continue;
                }
                c.needles++;
                c.needlesPer[block]++;
                if (cmd == StitchList.STITCH) {
                    c.stitchRecords++;
                } else {
                    c.jumpRecords++;
                }
                byte k = s.kind(i);
                if (prev >= 0) {
                    c.move(s, prev, i, block, paused, prevKind, limit, m.minStitchMm);
                }
                if (cmd == StitchList.STITCH) {
                    paused = false;
                }
                prevKind = k;
                prev = i;
            }
            return c;
        }

        private void pause(int index, byte cmd) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("index", index);
            p.put("type", cmd == StitchList.TRIM ? "schnitt" : "farbwechsel");
            p.put("atMm", mm(thread));
            p.put("needleIndex", needles);
            pauses.add(p);
            if (cmd == StitchList.TRIM) {
                trims++;
            } else {
                colorChanges++;
            }
        }

        /** Bewegung vom Einstich {@code a} zum Einstich {@code b}. */
        private void move(StitchList s, int a, int b, int block, boolean paused, byte prevKind, int limit,
                          double minStitch) {
            double len = Math.hypot(s.x(b) - s.x(a), s.y(b) - s.y(a));
            byte k = s.kind(b);
            byte cmd = s.cmd(b);
            thread += len;
            perThread[block] += len;
            if (k >= 0 && k < Kind.COUNT) {
                kindMm[k] += len;
            }
            if (k == Kind.BRIDGE && prevKind != Kind.BRIDGE) {
                bridges++;
            }
            if (cmd == StitchList.JUMP && paused) {
                handJumps++;
                return;
            }
            if (cmd == StitchList.JUMP) {
                unpausedJumps++;
            }
            long reach = Math.max(Math.abs(units(s.x(b)) - units(s.x(a))), Math.abs(units(s.y(b)) - units(s.y(a))));
            maxMove = (int) Math.max(maxMove, reach);
            if (cmd != StitchList.STITCH) {
                return;
            }
            if (reach > limit) {
                overLimit++;
            }
            if (k == Kind.TIE) {
                return;
            }
            if (len == 0) {
                zeroStitches++;
            } else if (len < minStitch - 1e-9) {
                shortStitches++;
            }
        }
    }

    /** Größe und Rahmenprüfung: Muster mittig im Rahmen, Ecken gerundet. */
    private record Size(double[] bbox, double width, double height, double overX, double overY, boolean fits) {

        static Size of(StitchList s, Machine m) {
            double[] b = s.bounds();
            if (Double.isNaN(b[0])) {
                return new Size(null, 0, 0, 0, 0, false);
            }
            double w = b[2] - b[0];
            double h = b[3] - b[1];
            double overX = Math.max(0, w - m.hoopWidthMm);
            double overY = Math.max(0, h - m.hoopHeightMm);
            return new Size(b, w, h, overX, overY, overX == 0 && overY == 0 && insideCorners(s, b, m));
        }

        /** Liegt jeder Einstich innerhalb der gerundeten Ecken? */
        private static boolean insideCorners(StitchList s, double[] b, Machine m) {
            double hw = m.hoopWidthMm / 2;
            double hh = m.hoopHeightMm / 2;
            double r = Math.max(0, Math.min(m.hoopCornerMm, Math.min(hw, hh)));
            double cx = (b[0] + b[2]) / 2;
            double cy = (b[1] + b[3]) / 2;
            for (int i = 0; i < s.size(); i++) {
                if (!s.isNeedle(i)) {
                    continue;
                }
                double dx = Math.abs(s.x(i) - cx) - (hw - r);
                double dy = Math.abs(s.y(i) - cy) - (hh - r);
                if (dx > 0 && dy > 0 && dx * dx + dy * dy > r * r + 1e-9) {
                    return false;
                }
            }
            return true;
        }

        void put(Map<String, Object> st) {
            st.put("designWidthMm", mm(width));
            st.put("designHeightMm", mm(height));
            st.put("bbox", bbox == null ? List.of() : List.of(mm(bbox[0]), mm(bbox[1]), mm(bbox[2]), mm(bbox[3])));
            st.put("fitsHoop", fits);
            st.put("overflowXmm", mm(overX));
            st.put("overflowYmm", mm(overY));
        }
    }
}
