package stick.server;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import stick.image.Analysis;
import stick.image.ColorUtil;
import stick.image.LabelMap;
import stick.io.Exporter;
import stick.plan.LayerMatch;
import stick.plan.Plan;
import stick.plan.StitchList;
import stick.settings.ColorMode;
import stick.settings.FillType;
import stick.settings.FitMode;
import stick.settings.Hoop;
import stick.settings.LayerOverride;
import stick.settings.OutlineType;
import stick.settings.Settings;
import stick.settings.SettingsJson;
import stick.settings.UnderlayType;
import stick.stitch.Kind;

/** Baut die JSON-Antworten (Maps und Listen für {@link stick.util.Json}). */
final class Payloads {

    private Payloads() {
    }

    // ------------------------------------------------------------------ Info

    static Map<String, Object> info(String version, List<Hoop> hoops, String exportFolder, List<String> warnings) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("app", "Stickprogramm");
        m.put("version", version);
        m.put("defaults", SettingsJson.toJson(new Settings()));
        List<Object> fills = new ArrayList<>();
        for (FillType t : FillType.values()) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("key", t.key);
            f.put("label", t.label);
            f.put("hint", t.hint);
            f.put("covers", t.covers);
            f.put("usesAngle", t.usesAngle());
            fills.add(f);
        }
        m.put("fillTypes", fills);
        List<Object> underlays = new ArrayList<>();
        for (UnderlayType t : UnderlayType.values()) {
            underlays.add(keyLabel(t.key, t.label));
        }
        m.put("underlayTypes", underlays);
        List<Object> outlines = new ArrayList<>();
        for (OutlineType t : OutlineType.values()) {
            outlines.add(keyLabel(t.key, t.label));
        }
        m.put("outlineTypes", outlines);
        List<Object> modes = new ArrayList<>();
        for (ColorMode t : ColorMode.values()) {
            modes.add(keyLabel(t.key, t.label));
        }
        m.put("colorModes", modes);
        List<Object> fits = new ArrayList<>();
        for (FitMode t : FitMode.values()) {
            fits.add(keyLabel(t.key, t.label));
        }
        m.put("fitModes", fits);
        List<Object> hs = new ArrayList<>();
        for (Hoop h : hoops) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("name", h.name());
            o.put("widthMm", h.widthMm());
            o.put("heightMm", h.heightMm());
            o.put("cornerMm", h.cornerMm());
            o.put("custom", h.isCustom());
            hs.add(o);
        }
        m.put("hoops", hs);
        List<Object> formats = new ArrayList<>();
        for (Exporter.Format f : Exporter.FORMATS) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("ext", f.extension());
            o.put("label", f.label());
            o.put("carriesColor", f.carriesColor());
            formats.add(o);
        }
        m.put("formats", formats);
        m.put("exportFolder", exportFolder);
        // Index = Wert des Bytes in stitches.kind
        List<Object> kinds = new ArrayList<>();
        for (byte k = 0; k < Kind.COUNT; k++) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("key", Kind.key(k));
            o.put("name", Kind.name(k));
            o.put("connector", Kind.isConnector(k));
            kinds.add(o);
        }
        m.put("kinds", kinds);
        m.put("commands", List.of("stitch", "jump", "trim", "colorChange", "end"));
        m.put("sizeMm", Http.obj("min", Settings.MIN_MM, "max", Settings.MAX_MM));
        m.put("warnings", warnings);
        return m;
    }

    private static Map<String, Object> keyLabel(String key, String label) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("key", key);
        o.put("label", label);
        return o;
    }

    // ------------------------------------------------------------------ Bild

    static Map<String, Object> image(Session.Image img) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("imageId", img.id());
        m.put("name", img.name());
        m.put("widthPx", img.image().getWidth());
        m.put("heightPx", img.image().getHeight());
        m.put("hasAlpha", img.hasAlpha());
        m.put("thumb", img.thumb());
        return m;
    }

    // --------------------------------------------------------------- Analyse

    static Map<String, Object> canvas(double widthMm, double heightMm, double ppm) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("widthMm", widthMm);
        m.put("heightMm", heightMm);
        m.put("ppm", ppm);
        m.put("wPx", (int) Math.round(widthMm * ppm));
        m.put("hPx", (int) Math.round(heightMm * ppm));
        return m;
    }

    static Map<String, Object> canvas(Analysis a) {
        Map<String, Object> m = canvas(a.widthMm, a.heightMm, a.grid.ppm);
        m.put("wPx", a.grid.w);
        m.put("hPx", a.grid.h);
        return m;
    }

    /** Antwort von {@code /api/analyze}; mit den Bildern nur, wenn {@code withImages}. */
    static Map<String, Object> analysis(Session.Lookup lookup, Settings s, boolean withImages) {
        Session.Analyzed an = lookup.analyzed();
        Analysis a = an.analysis;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("imageId", an.imageId);
        m.put("canvas", canvas(a));
        m.put("modeUsed", a.modeUsed.key);
        m.put("suggestedMode", a.suggestedMode.key);
        m.put("thresholdUsed", a.thresholdUsed);
        m.put("backgroundRgb", a.backgroundRgb == null ? null : ColorUtil.hex(a.backgroundRgb));
        m.put("transparentBackground", a.transparentBackground);
        m.put("layers", layers(an, s));
        if (withImages) {
            m.put("labelsPng", an.labelsPng());
            m.put("workingPng", an.workingPng());
        }
        m.put("notes", a.notes);
        m.put("timings", timings(lookup));
        return m;
    }

    /**
     * Farbebenen der Analyse in Analyse-Reihenfolge (größte Fläche zuerst). {@code suggestedFill}
     * ist die Stichart, die „Automatisch“ auf dem größten Teil der Fläche wählen dürfte,
     * {@code autoMix} die Fläche (mm²) je so gewählter Stichart.
     */
    static List<Object> layers(Session.Analyzed an, Settings s) {
        LabelMap lm = an.analysis.labels;
        Strokes.Islands is = an.islands();
        FillType[] types = FillType.values();
        List<Object> out = new ArrayList<>(lm.count());
        LayerOverride[] matched = LayerMatch.match(s, lm);
        for (int l = 0; l < lm.count(); l++) {
            double[] mix = Strokes.autoMix(is, l, LayerMatch.style(s, matched[l]));
            int best = 0;
            Map<String, Object> mixJson = new LinkedHashMap<>();
            for (int t = 0; t < mix.length; t++) {
                if (mix[t] > mix[best]) {
                    best = t;
                }
                if (mix[t] > 0) {
                    mixJson.put(types[t].key, round1(mix[t]));
                }
            }
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("index", l);
            o.put("rgb", ColorUtil.hex(lm.rgb(l)));
            // Welche Ebenen-Einstellung (Schlüssel: deren Farbe) für diese Ebene gilt — sie kann
            // von einer leicht verschobenen früheren Analysefarbe stammen.
            o.put("override", matched[l] != null ? ColorUtil.hex(matched[l].rgb) : null);
            o.put("pixels", lm.pixels(l));
            o.put("areaMm2", round1(lm.areaMm2(l)));
            o.put("islands", lm.islands(l));
            o.put("strokeMm", Math.round(is.layerWidthMm()[l] * 100) / 100.0);
            o.put("suggestedFill", types[best].key);
            o.put("autoMix", mixJson);
            out.add(o);
        }
        return out;
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }

    private static Map<String, Object> timings(Session.Lookup lookup) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("analyzeMs", lookup.cached() ? 0 : lookup.analyzed().millis);
        t.put("cachedAnalysis", lookup.cached());
        return t;
    }

    // ------------------------------------------------------------------ Plan

    static Map<String, Object> plan(Session.PlanResult r, Settings s) {
        Session.Analyzed an = r.lookup().analyzed();
        Plan p = r.plan();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", "plan");
        m.put("imageId", r.imageId());
        m.put("canvas", canvas(an.analysis));
        m.put("layers", layers(an, s));
        m.put("threads", threads(p));
        m.put("stitches", stitches(p.stitches));
        m.put("stats", p.stats);
        // Analyse zuerst (Reihenfolge der Schritte); doppelte Sätze nur einmal.
        LinkedHashSet<String> notes = new LinkedHashSet<>(an.analysis.notes);
        notes.addAll(p.notes);
        m.put("notes", new ArrayList<>(notes));
        m.put("warnings", p.warnings);
        Map<String, Object> t = timings(r.lookup());
        t.put("planMs", r.planMs());
        m.put("timings", t);
        return m;
    }

    /**
     * Garnfarben in Stickreihenfolge mit der Zahl ihrer Einstiche (je Farbblock, aus
     * {@code stats.needlesPerThread} von {@link stick.plan.Stats}).
     */
    static List<Object> threads(Plan p) {
        List<?> needles = p.stats.get("needlesPerThread") instanceof List<?> l ? l : List.of();
        List<Object> out = new ArrayList<>();
        for (int k = 0; k < p.threads.size(); k++) {
            Plan.Thread t = p.threads.get(k);
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("rgb", t.hex());
            o.put("name", t.name);
            o.put("layer", t.layer);
            o.put("needles", k < needles.size() && needles.get(k) instanceof Number n ? n.intValue() : 0);
            out.add(o);
        }
        return out;
    }

    /**
     * Stichfolge kompakt: x/y als Int32 (Little Endian) in 0,1-mm-Einheiten, Befehl, Art und
     * Ebene als Uint8 — je Base64. So passen 150 000 Stiche in gut 2 MB statt 10 MB Zahlentext,
     * und die Seite liest sie ohne Parsen in typisierte Felder.
     */
    static Map<String, Object> stitches(StitchList s) {
        int n = s.size();
        ByteBuffer x = ByteBuffer.allocate(4 * n).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer y = ByteBuffer.allocate(4 * n).order(ByteOrder.LITTLE_ENDIAN);
        byte[] cmd = new byte[n];
        byte[] kind = new byte[n];
        byte[] layer = new byte[n];
        for (int i = 0; i < n; i++) {
            x.putInt((int) Math.round(s.x(i) * 10.0));
            y.putInt((int) Math.round(s.y(i) * 10.0));
            cmd[i] = s.cmd(i);
            kind[i] = s.kind(i);
            layer[i] = (byte) Math.max(0, Math.min(255, s.layer(i)));
        }
        Base64.Encoder b64 = Base64.getEncoder();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", n);
        m.put("x", b64.encodeToString(x.array()));
        m.put("y", b64.encodeToString(y.array()));
        m.put("cmd", b64.encodeToString(cmd));
        m.put("kind", b64.encodeToString(kind));
        m.put("layer", b64.encodeToString(layer));
        return m;
    }
}
