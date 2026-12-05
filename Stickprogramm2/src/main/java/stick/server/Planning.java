package stick.server;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import stick.plan.Plan;
import stick.plan.Stats;
import stick.settings.Settings;
import stick.util.Cancel;
import stick.util.Progress;

/**
 * Planungsaufträge auf einem einzigen Hintergrund-Thread.
 *
 * <p>Ein Auftrag gehört zu Bild und Einstellungen; eine Anfrage mit denselben beiden rechnet
 * nicht neu, sondern wartet auf den laufenden (oder wartenden) Auftrag mit. Ein Export mit
 * den Einstellungen des letzten fertigen Plans bekommt diesen sofort.</p>
 *
 * <p>Eine neue Vorschau ersetzt ältere Vorschauen desselben Fensters ({@code client}, auch für
 * ein anderes Bild — sonst rechnete der einzige Thread nach einem Bildwechsel das verlassene
 * Bild zu Ende), ohne Fensterkennung ältere Vorschauen desselben Bilds: deren wartende Anfragen
 * bekommen sofort ihre Abbruch-Antwort, und ein Auftrag, auf den dann niemand mehr wartet,
 * bricht ab ({@link Cancel}; der Planer steigt beim nächsten {@code check()} aus). Exporte
 * bricht nie etwas ab — auch nicht einen Auftrag, auf den eine Vorschau und ein Export
 * warten. Es rechnet immer nur ein Auftrag, die übrigen warten in der Schlange.</p>
 */
final class Planning {

    /** Was {@code /api/progress} meldet. */
    record Status(boolean running, double fraction, String message) {
        static final Status IDLE = new Status(false, 0, "");
    }

    /** Anteil der Bildanalyse am Fortschrittsbalken (sie ist meist schon im Speicher). */
    private static final double ANALYSIS_SHARE = 0.1;
    private static final String WAITING = "Wartet auf die vorige Berechnung …";

    private final Session session;
    private final StickServer.PlanFunction planner;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "stick-planung");
        t.setDaemon(true);
        return t;
    });
    /** Wartende und laufender Auftrag in Reihenfolge (nur unter der Sperre dieses Objekts). */
    private final List<Job> jobs = new ArrayList<>();
    /** Der Auftrag, den der Thread gerade rechnet; nur er meldet Fortschritt. */
    private Job running;
    private boolean closed;
    private volatile Status status = Status.IDLE;

    private static final class Job {
        final Session.Image image;
        final Settings settings;
        final String key;
        final Cancel cancel = new Cancel();
        final CompletableFuture<Session.PlanResult> result = new CompletableFuture<>();
        /** Die Anfragen, die auf diesen Auftrag warten. */
        final List<Ticket> tickets = new ArrayList<>();

        Job(Session.Image image, Settings settings, String key) {
            this.image = image;
            this.settings = settings;
            this.key = key;
        }

        void abort() {
            cancel.cancel();
            result.completeExceptionally(new Cancel.CancelledException());
        }
    }

    /** Eine wartende Anfrage: Vorschau oder Export. */
    private static final class Ticket {
        final boolean export;
        /** Kennung des Fensters ({@code null}: unbekannt, etwa Skripte und ältere Seiten). */
        final String client;
        final CompletableFuture<Session.PlanResult> result = new CompletableFuture<>();

        Ticket(boolean export, String client) {
            this.export = export;
            this.client = client;
        }

        /** Verdrängt eine neue Vorschau dieses Fensters bzw. Bilds diese Anfrage? */
        boolean supersededBy(String imageId, String byClient, Job job) {
            if (export) {
                return false;
            }
            return byClient != null && client != null ? byClient.equals(client) : job.image.id().equals(imageId);
        }
    }

    Planning(Session session, StickServer.PlanFunction planner) {
        this.session = session;
        this.planner = planner;
    }

    Status status() {
        return status;
    }

    /**
     * Plant (oder wartet auf einen gleichen Auftrag) und liefert das Ergebnis.
     *
     * @param export ein Export: nimmt auch den letzten fertigen Plan und wird nie verdrängt
     * @throws Cancel.CancelledException wenn eine neuere Vorschau diese Vorschau verdrängt hat
     * @throws Exception                 was Analyse oder Planer geworfen haben (Error unverpackt)
     */
    Session.PlanResult run(Session.Image image, Settings settings, boolean export) throws Exception {
        return run(image, settings, export, null);
    }

    /** @param client Kennung des anfragenden Fensters oder {@code null} (siehe Klassenbeschreibung) */
    Session.PlanResult run(Session.Image image, Settings settings, boolean export, String client) throws Exception {
        String key = Session.settingsKey(settings);
        Ticket ticket = new Ticket(export, client);
        Job job;
        synchronized (this) {
            if (closed) {
                throw new Cancel.CancelledException();
            }
            if (export) {
                Session.PlanResult last = session.lastPlan(image.id());
                if (last != null && last.settingsKey().equals(key)) {
                    return last;
                }
            }
            job = find(image.id(), key);
            if (!export) {
                supersede(image.id(), client, job);
            }
            if (job == null) {
                job = new Job(image, settings, key);
                jobs.add(job);
                if (running == null) {
                    status = new Status(true, 0, WAITING);
                }
                Job j = job;
                worker.execute(() -> execute(j));
            }
            job.tickets.add(ticket);
            job.result.whenComplete((r, e) -> {
                if (e == null) {
                    ticket.result.complete(r);
                } else {
                    ticket.result.completeExceptionally(e);
                }
            });
        }
        try {
            return ticket.result.get();
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof Exception ex) {
                throw ex;
            }
            // Auch OutOfMemoryError: der Server antwortet dann mit der eigenen Meldung.
            throw Session.unwrap(c);
        } finally {
            synchronized (this) {
                job.tickets.remove(ticket);
                if (job.tickets.isEmpty() && !job.result.isDone()) {
                    drop(job);
                }
            }
        }
    }

    /** Bricht alle Aufträge ab und nimmt keine neuen mehr an. */
    void close() {
        synchronized (this) {
            closed = true;
            for (Job j : jobs) {
                j.abort();
            }
            jobs.clear();
        }
        worker.shutdownNow();
    }

    /** Wartet nach {@link #close}, bis der Planungs-Thread ausgelaufen ist (ein Planer prüft den Abbruch regelmäßig). */
    boolean awaitClosed(long ms) throws InterruptedException {
        return worker.awaitTermination(ms, TimeUnit.MILLISECONDS);
    }

    // ---------------------------------------------------------------- Intern

    /** Ein nicht abgebrochener Auftrag für dasselbe Bild und dieselben Einstellungen. */
    private Job find(String imageId, String key) {
        for (Job j : jobs) {
            if (j.image.id().equals(imageId) && j.key.equals(key) && !j.cancel.isCancelled()) {
                return j;
            }
        }
        return null;
    }

    /**
     * Ältere Vorschauen dieses Fensters (ohne Kennung: dieses Bilds) bekommen ihre
     * Abbruch-Antwort; ein Auftrag ohne übrige Anfragen bricht ab. {@code keep} ist der
     * Auftrag, dem die neue Anfrage beitritt.
     */
    private void supersede(String imageId, String client, Job keep) {
        for (Iterator<Job> it = jobs.iterator(); it.hasNext(); ) {
            Job j = it.next();
            if (j == keep) {
                continue;
            }
            j.tickets.removeIf(t -> {
                if (!t.supersededBy(imageId, client, j)) {
                    return false;
                }
                t.result.completeExceptionally(new Cancel.CancelledException());
                return true;
            });
            if (j.tickets.isEmpty()) {
                it.remove();
                abortJob(j);
            }
        }
    }

    private void drop(Job job) {
        jobs.remove(job);
        abortJob(job);
    }

    private void abortJob(Job job) {
        job.abort();
        if (job == running) {
            status = new Status(true, 0, WAITING);
        }
    }

    private void execute(Job job) {
        synchronized (this) {
            if (job.cancel.isCancelled()) {
                return;
            }
            running = job;
        }
        try {
            Session.PlanResult r = compute(job);
            finish(job, "Fertig.");
            job.result.complete(r);
        } catch (Cancel.CancelledException e) {
            finish(job, "Abgebrochen.");
            job.result.completeExceptionally(e);
        } catch (Throwable t) {
            // Auch OutOfMemoryError: der Thread lebt weiter, der Speicher des Auftrags wird frei.
            finish(job, "Fehler.");
            job.result.completeExceptionally(t);
        }
    }

    private Session.PlanResult compute(Job job) {
        Progress progress = (f, m) -> report(job, f, m);
        Session.Lookup lookup = session.analysis(job.image, job.settings, job.cancel,
                progress.sub(0, ANALYSIS_SHARE));
        long t0 = System.nanoTime();
        Plan plan = planner.plan(lookup.analyzed().analysis, job.settings, job.cancel,
                progress.sub(ANALYSIS_SHARE, 1));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        // Ein Planer, der den Abbruch nicht bemerkt hat, liefert ein veraltetes Ergebnis.
        job.cancel.check();
        // Der echte Planer rechnet die Kennzahlen selbst (Stats); ein anderer bekommt sie hier.
        if (plan.stats.isEmpty()) {
            Stats.compute(plan, job.settings, lookup.analyzed().analysis.labels);
        }
        Session.PlanResult r = new Session.PlanResult(job.image.id(), job.key, lookup, plan, ms);
        // Vor dem Austragen aus der Schlange: ein Export findet so entweder den Auftrag oder den Plan.
        session.setLastPlan(r);
        return r;
    }

    private synchronized void report(Job job, double fraction, String message) {
        if (running == job && !job.cancel.isCancelled()) {
            status = new Status(true, fraction, message);
        }
    }

    /** Trägt den Auftrag aus; der Fortschritt meldet das Ende nur, wenn keiner mehr wartet. */
    private synchronized void finish(Job job, String message) {
        jobs.remove(job);
        if (running == job) {
            running = null;
            status = jobs.isEmpty() ? new Status(false, 1, message) : new Status(true, 0, WAITING);
        }
    }
}
