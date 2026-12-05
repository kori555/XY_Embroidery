package stick.server;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import stick.image.Analysis;
import stick.plan.Plan;
import stick.settings.Profiles;
import stick.settings.Settings;
import stick.settings.SettingsJson;
import stick.util.Cancel;
import stick.util.Json;
import stick.util.Progress;

/**
 * Der Zustand der Sitzung: die zuletzt geladenen Bilder (je Fenster eins), zwischengespeicherte
 * Analysen, je Bild der letzte Plan, zuletzt gesendete Einstellungen und die Dateien, die dieser
 * Server geschrieben hat.
 *
 * <p>Mehrere Fenster teilen sich den Server; jedes nennt bei Analyse, Plan und Export die
 * Kennung seines Bilds. Die letzten {@value #MAX_IMAGES} Bilder bleiben im Speicher (zuletzt
 * benutzte zuerst verdrängt); ein verdrängtes meldet {@code imageGone}, und die Seite lädt es
 * neu hoch.</p>
 *
 * <p>Analysen rechnet ein eigener Thread; die Sperre gilt nur kurz fürs Nachschlagen. Gleiche
 * Anfragen teilen sich eine Rechnung, und sie endet vorzeitig, sobald niemand mehr auf sie
 * wartet (jeder Wartende bringt sein eigenes {@link Cancel} mit).</p>
 */
final class Session {

    /** Ein geladenes Bild. {@code id} ist ein Inhalts-Hash: dieselbe Datei erneut geladen trifft den Speicher. */
    record Image(String id, String name, BufferedImage image, boolean hasAlpha, String thumb) {
        long pixels() {
            return (long) image.getWidth() * image.getHeight();
        }
    }

    /** Eine Analyse und ihre teuren Ableitungen, die erst auf Anfrage entstehen. */
    static final class Analyzed {
        final String imageId;
        final String key;
        final Analysis analysis;
        final long millis;
        private String labelsPng;
        private String workingPng;
        private Strokes.Islands islands;

        Analyzed(String imageId, String key, Analysis analysis, long millis) {
            this.imageId = imageId;
            this.key = key;
            this.analysis = analysis;
            this.millis = millis;
        }

        synchronized String labelsPng() {
            if (labelsPng == null) {
                labelsPng = Images.dataUrl(analysis.labels.preview());
            }
            return labelsPng;
        }

        synchronized String workingPng() {
            if (workingPng == null) {
                workingPng = Images.dataUrl(analysis.working);
            }
            return workingPng;
        }

        /** Strichbreite und Fläche je Insel, siehe {@link Strokes}. */
        synchronized Strokes.Islands islands() {
            if (islands == null) {
                islands = Strokes.measure(analysis.labels);
            }
            return islands;
        }
    }

    /** Ergebnis einer Analyse-Anfrage: der Eintrag und ob er schon im Speicher lag. */
    record Lookup(Analyzed analyzed, boolean cached) {
    }

    /** Ein fertiger Plan mit allem, woran man erkennt, ob er noch zu einer Anfrage passt. */
    record PlanResult(String imageId, String settingsKey, Lookup lookup, Plan plan, long planMs) {
    }

    /** Ein Bild im Speicher mit dem, was sein Fenster zuletzt geschickt und bekommen hat. */
    private static final class Entry {
        Image image;
        PlanResult lastPlan;
        Settings lastSettings;

        Entry(Image image) {
            this.image = image;
        }
    }

    /** Eine laufende Analyse, auf die eine oder mehrere Anfragen warten. */
    private static final class Pending {
        final CompletableFuture<Analyzed> result = new CompletableFuture<>();
        /** Löst aus, wenn der letzte Wartende gegangen ist. */
        final Cancel cancel = new Cancel();
        final List<Progress> listeners = new CopyOnWriteArrayList<>();
        int waiters;
    }

    /** So viele Bilder (Fenster) bleiben im Speicher. */
    static final int MAX_IMAGES = 4;
    /** Und zusammen höchstens so viele Pixel (4 Byte je Pixel): zwei Fotos an der Ladegrenze. */
    static final long MAX_IMAGE_PIXELS = 120_000_000L;
    /** Analysen mehrerer Einstellungen und Bilder; jede hält Arbeitsbild und Beschriftung (~30 MB). */
    private static final int CACHE_SIZE = 3;
    /** So oft sieht ein Wartender nach, ob seine Anfrage abgebrochen wurde. */
    private static final long POLL_MS = 20;
    private static final String SESSION_FILE = "sitzung.json";

    final Profiles profiles;
    private final Path dataDir;
    private final StickServer.AnalyzeFunction analyzer;
    /** Schützt Bilder, Analysen und laufende Analysen — nie während einer Rechnung gehalten. */
    private final Object lock = new Object();
    /** Zugriffsreihenfolge: der zuletzt benutzte Eintrag steht hinten. */
    private final LinkedHashMap<String, Entry> images = new LinkedHashMap<>(8, 0.75f, true);
    private final LinkedHashMap<String, Analyzed> analyses = new LinkedHashMap<>(8, 0.75f, true);
    private final Map<String, Pending> pending = new HashMap<>();
    private final ExecutorService analysisWorker = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "stick-analyse");
        t.setDaemon(true);
        return t;
    });
    private final Set<Path> written = ConcurrentHashMap.newKeySet();
    /** Das zuletzt hochgeladene Bild (für Anfragen ohne Bild-Kennung und {@code /api/state}). */
    private volatile Image latest;
    private volatile Settings lastSettings;

    Session(Path dataDir, StickServer.AnalyzeFunction analyzer) {
        this.dataDir = dataDir;
        this.analyzer = analyzer;
        this.profiles = new Profiles(dataDir);
    }

    // ------------------------------------------------------------- Bilder

    /** Das zuletzt hochgeladene Bild, sonst {@code null}. */
    Image image() {
        return latest;
    }

    /** Ein Bild im Speicher, sonst {@code null} — ohne es als benutzt zu zählen ({@code get} würde es). */
    Image find(String id) {
        synchronized (lock) {
            for (Entry e : images.values()) {
                if (e.image.id().equals(id)) {
                    return e.image;
                }
            }
            return null;
        }
    }

    /**
     * Das Bild, das eine Anfrage meint: mit Kennung genau dieses (409 {@code imageGone}, wenn es
     * nicht mehr im Speicher ist), ohne das zuletzt hochgeladene (ältere Seiten, Skripte).
     */
    Image image(String id) {
        if (id == null) {
            Image img = latest;
            if (img == null) {
                throw new Http.Failure(400, Http.NO_IMAGE, "Es ist noch kein Bild geladen.");
            }
            return img;
        }
        synchronized (lock) {
            Entry e = images.get(id);
            if (e == null) {
                throw new Http.Failure(409, Http.IMAGE_GONE, "Das Bild ist nicht mehr im Speicher des Programms "
                        + "(zu viele Bilder offen oder Programm neu gestartet) — bitte das Bild neu öffnen.");
            }
            return e.image;
        }
    }

    /**
     * Neues oder erneut geladenes Bild: es wird das jüngste. Ältere Bilder über den Grenzen
     * fallen heraus, mit ihren Analysen und Plänen.
     */
    void addImage(Image img) {
        synchronized (lock) {
            Entry e = images.get(img.id());
            if (e == null) {
                images.put(img.id(), new Entry(img));
            } else {
                e.image = img;
            }
            long pixels = 0;
            for (Entry x : images.values()) {
                pixels += x.image.pixels();
            }
            Iterator<Entry> it = images.values().iterator();
            while (images.size() > 1 && (images.size() > MAX_IMAGES || pixels > MAX_IMAGE_PIXELS)) {
                Entry old = it.next();
                pixels -= old.image.pixels();
                it.remove();
            }
            analyses.values().removeIf(a -> !images.containsKey(a.imageId));
            latest = img;
        }
        rememberImageName(img.name());
    }

    // ------------------------------------------------------------ Analyse

    /**
     * Analyse aus dem Speicher, oder die laufende Rechnung desselben Schlüssels, oder eine neue.
     * Wartet, bis sie fertig ist oder {@code cancel} auslöst; {@code progress} bekommt die
     * Meldungen der Rechnung.
     *
     * @throws Cancel.CancelledException wenn {@code cancel} auslöst (oder der Thread unterbrochen wird)
     */
    Lookup analysis(Image img, Settings s, Cancel cancel, Progress progress) {
        String key = img.id() + "|" + analysisKey(s);
        Analyzed hit;
        Pending p = null;
        boolean start = false;
        synchronized (lock) {
            hit = analyses.get(key);
            if (hit == null) {
                p = pending.get(key);
                if (p == null) {
                    p = new Pending();
                    pending.put(key, p);
                    start = true;
                }
                p.waiters++;
                p.listeners.add(progress);
            }
        }
        if (hit != null) {
            progress.report(1, "Bildanalyse aus dem Speicher.");
            return new Lookup(hit, true);
        }
        if (start) {
            Pending job = p;
            Settings copy = s.copy();
            try {
                analysisWorker.execute(() -> compute(job, img, copy, key));
            } catch (RejectedExecutionException e) {
                // Der Server endet gerade.
                synchronized (lock) {
                    pending.remove(key, job);
                }
                job.result.completeExceptionally(new Cancel.CancelledException());
            }
        }
        try {
            return new Lookup(await(p.result, cancel), false);
        } finally {
            leave(p, key, progress);
        }
    }

    private void compute(Pending p, Image img, Settings s, String key) {
        try {
            p.cancel.check();
            long t0 = System.nanoTime();
            Progress fan = (f, m) -> p.listeners.forEach(l -> l.report(f, m));
            Analysis a = analyzer.analyze(img.image(), s, p.cancel, fan);
            Analyzed fresh = new Analyzed(img.id(), key, a, (System.nanoTime() - t0) / 1_000_000);
            synchronized (lock) {
                if (images.containsKey(img.id())) {
                    analyses.put(key, fresh);
                    Iterator<Analyzed> it = analyses.values().iterator();
                    while (analyses.size() > CACHE_SIZE && it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                pending.remove(key, p);
            }
            p.result.complete(fresh);
        } catch (Throwable t) {
            // Auch OutOfMemoryError: der Thread lebt weiter, jeder Wartende bekommt den Fehler.
            synchronized (lock) {
                pending.remove(key, p);
            }
            p.result.completeExceptionally(t);
        }
    }

    /** Wer geht, zählt sich ab; ging der letzte, bricht die Rechnung ab (niemand braucht sie mehr). */
    private void leave(Pending p, String key, Progress progress) {
        synchronized (lock) {
            p.listeners.remove(progress);
            if (--p.waiters == 0 && !p.result.isDone()) {
                p.cancel.cancel();
                pending.remove(key, p);
            }
        }
    }

    /**
     * Wartet auf {@code f}, bis es fertig ist oder {@code cancel} auslöst; Fehler der Rechnung
     * kommen unverpackt heraus (auch {@link Error} wie OutOfMemoryError).
     */
    static <T> T await(CompletableFuture<T> f, Cancel cancel) {
        while (true) {
            cancel.check();
            try {
                return f.get(POLL_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // weiter warten
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Cancel.CancelledException();
            } catch (ExecutionException e) {
                throw unwrap(e.getCause());
            }
        }
    }

    /** Die Ursache als ungeprüfte Ausnahme: RuntimeException und Error unverändert. */
    static RuntimeException unwrap(Throwable t) {
        if (t instanceof RuntimeException r) {
            return r;
        }
        if (t instanceof Error err) {
            throw err;
        }
        return new IllegalStateException(t);
    }

    /** Bricht laufende Analysen ab und beendet deren Thread. */
    void close() {
        synchronized (lock) {
            for (Pending p : pending.values()) {
                p.cancel.cancel();
            }
        }
        analysisWorker.shutdownNow();
    }

    boolean awaitClosed(long ms) throws InterruptedException {
        return analysisWorker.awaitTermination(ms, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------- Plan und Einstellungen

    /** Der letzte fertige Plan zu diesem Bild, sonst {@code null}. */
    PlanResult lastPlan(String imageId) {
        synchronized (lock) {
            Entry e = images.get(imageId);
            return e == null ? null : e.lastPlan;
        }
    }

    void setLastPlan(PlanResult p) {
        synchronized (lock) {
            Entry e = images.get(p.imageId());
            if (e != null) {
                e.lastPlan = p;
            }
        }
    }

    /** Die zuletzt von irgendeiner Seite gesendeten Einstellungen, sonst die gesicherten. */
    Settings lastSettings() {
        Settings s = lastSettings;
        return s != null ? s : profiles.loadLast(new ArrayList<>());
    }

    /**
     * Die zuletzt zu diesem Bild gesendeten Einstellungen — so wirkt ein Profil im zweiten
     * Fenster auf dessen Stand, nicht auf den des ersten; ohne Kennung wie {@link #lastSettings()}.
     */
    Settings lastSettings(String imageId) {
        if (imageId != null) {
            synchronized (lock) {
                Entry e = images.get(imageId);
                if (e != null && e.lastSettings != null) {
                    return e.lastSettings;
                }
            }
        }
        return lastSettings();
    }

    void setLastSettings(Settings s) {
        lastSettings = s;
    }

    /** Einstellungen, die eine Seite zu ihrem Bild geschickt hat. */
    void setLastSettings(Image img, Settings s) {
        lastSettings = s;
        synchronized (lock) {
            Entry e = images.get(img.id());
            if (e != null) {
                e.lastSettings = s;
            }
        }
    }

    void markWritten(Path p) {
        written.add(p.toAbsolutePath().normalize());
    }

    boolean wasWritten(Path p) {
        return written.contains(p.toAbsolutePath().normalize());
    }

    /** Vergleichsschlüssel aller Einstellungen (kanonisches JSON). */
    static String settingsKey(Settings s) {
        return Json.write(SettingsJson.toJson(s), false);
    }

    /**
     * Schlüssel der Werte, die die Bildanalyse liest. Höhe und Einpassung zählen nur ohne festes
     * Seitenverhältnis, die Schwelle nur ohne Automatik — sonst würde jede Anzeige der echten
     * Höhe eine neue Analyse auslösen.
     */
    static String analysisKey(Settings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("w", s.widthMm);
        if (!s.keepAspect) {
            m.put("h", s.heightMm);
            m.put("fit", s.fit.key);
        }
        m.put("trim", s.trimBorder);
        m.put("mode", s.colorMode.key);
        m.put("colors", s.colorCount);
        if (!s.autoThreshold) {
            m.put("t", s.threshold);
        }
        m.put("invert", s.invert);
        m.put("removeBg", s.removeBackground);
        m.put("bg", s.backgroundRgb);
        m.put("tol", s.backgroundTolerance);
        m.put("minArea", s.minAreaMm2);
        m.put("minWidth", s.minWidthMm);
        return Json.write(m, false);
    }

    // ------------------------------------------------ Name des letzten Bilds

    /** Name des zuletzt geladenen Bilds (auch aus einem früheren Programmlauf), sonst {@code null}. */
    String lastImageName() {
        Image img = latest;
        if (img != null) {
            return img.name();
        }
        try {
            Object name = Json.parseObject(Files.readString(dataDir.resolve(SESSION_FILE))).get("imageName");
            return name instanceof String n ? n : null;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Merkt sich den Bildnamen für den nächsten Start (Bilder selbst werden nicht gesichert).
     * Scheitert das Schreiben, fehlt nur ein Hinweis in der Oberfläche — kein Grund für einen Fehler.
     */
    private void rememberImageName(String name) {
        try {
            Files.createDirectories(dataDir);
            Path tmp = Files.createTempFile(dataDir, ".sitzung-", ".tmp");
            Files.writeString(tmp, Json.write(Map.of("imageName", name), true) + "\n", StandardCharsets.UTF_8);
            try {
                Files.move(tmp, dataDir.resolve(SESSION_FILE), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, dataDir.resolve(SESSION_FILE), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            System.err.println("Hinweis: Bildname nicht gesichert (" + e.getMessage() + ").");
        }
    }
}
