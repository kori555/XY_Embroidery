package stick.util;

/**
 * Abbruchsignal für lange Berechnungen.
 *
 * <p>Lange Schleifen rufen regelmäßig {@link #check()} auf. Wurde abgebrochen,
 * wirft das eine {@link CancelledException}, die bis zum Aufrufer durchläuft.
 * Ein neuer Rechenauftrag der Oberfläche bricht so den vorigen zuverlässig ab,
 * statt ihn im Hintergrund weiterlaufen zu lassen.</p>
 */
public final class Cancel {

    /** Wird geworfen, sobald ein abgebrochener Auftrag {@link #check()} aufruft. */
    public static final class CancelledException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public CancelledException() {
            super("Die Berechnung wurde abgebrochen.");
        }
    }

    /** Ein Signal, das nie auslöst — für Tests und die Kommandozeile. */
    public static final Cancel NEVER = new Cancel();

    private volatile boolean cancelled;

    public void cancel() {
        if (this != NEVER) {
            cancelled = true;
        }
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /** Wirft {@link CancelledException}, wenn abgebrochen wurde. */
    public void check() {
        if (cancelled) {
            throw new CancelledException();
        }
    }
}
