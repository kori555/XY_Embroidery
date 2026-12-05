package stick.util;

/**
 * Fortschrittsmeldung an Oberfläche oder Kommandozeile.
 *
 * <p>{@code fraction} liegt zwischen 0 und 1, {@code message} ist ein kurzer
 * deutscher Satz wie „Ebene 2/4: Füllung wird geplant …".</p>
 */
@FunctionalInterface
public interface Progress {

    Progress NONE = (fraction, message) -> {
    };

    void report(double fraction, String message);

    /**
     * Ein Teilbereich [from, to] dieses Fortschritts: Meldungen des Teils mit 0..1
     * werden auf den Bereich abgebildet.
     */
    default Progress sub(double from, double to) {
        Progress parent = this;
        return (f, m) -> parent.report(from + (to - from) * Math.max(0, Math.min(1, f)), m);
    }
}
