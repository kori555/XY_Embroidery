package stick.fill;

import stick.settings.FillType;
import stick.settings.LayerStyle;

/**
 * Das Reihenfeld φ einer Tatami-Füllung: Reihe k ist die Niveaulinie
 * φ = (k + ½)·Abstand.
 *
 * <p><b>Winkel</b> a (Grad, gegen den Uhrzeigersinn, wie der Nutzer auf den Bildschirm
 * schaut): Reihenrichtung d = (cos a, −sin a) in Bildkoordinaten (y nach unten),
 * Normale n = (sin a, cos a) (die SPEC nennt (−sin a, cos a); das stünde nicht senkrecht
 * auf d). a = 0 gibt waagerechte Reihen, 90 senkrechte, 45 Reihen, die nach rechts
 * ansteigen. Jeder Punkt hat die Koordinaten u = d·p (längs der Reihen) und v = n·p
 * (quer dazu), beide vom globalen Ursprung aus — darum liegen die Reihen benachbarter
 * Inseln auf denselben Linien.</p>
 *
 * <p><b>Muster</b>: gerade φ = v; Wellen φ = c·(v + A·sin(2πu/λ)); Zickzack dasselbe
 * mit Dreieckswelle; Fluss φ = c·(v + A·N(p/σ)) mit gesätem Perlin-Rauschen N. (Die
 * SPEC schreibt φ = n·(p + W(p)) mit zweikanaligem W — in φ wirkt aber nur n·W, also
 * genügt ein Kanal.) Alle Felder sind in v streng monoton: Jede Reihe ist über u ein
 * Funktionsgraph v<sub>k</sub>(u), ohne Schleifen oder Enden im Innern. Darum schneidet
 * {@link Rows} die Reihen spaltenweise statt über Marching Squares.</p>
 *
 * <p><b>Dichte</b>: Der senkrechte Reihenabstand ist Abstand/|∇φ|. Der Faktor c legt
 * |∇φ| in [0,8; 1,25] (höchstens 25 % lockerer, 20 % dichter), möglichst so, dass die
 * lockerste Stelle genau den eingestellten Abstand hat. Reicht das nicht, wird die
 * Auslenkung A verkleinert; beim Fluss außerdem so, dass ∂φ/∂v ≥ ½ bleibt (sonst
 * kippte die Monotonie).</p>
 */
final class RowField {

    /** Untere Grenze von |∇φ|: Reihen höchstens 25 % weiter auseinander als eingestellt. */
    static final double GRAD_MIN = 0.8;
    /** Obere Grenze von |∇φ|: Reihen höchstens 20 % dichter. */
    static final double GRAD_MAX = 1.25;
    /** Größte Flankensteigung 4A/λ des Zickzacks. */
    static final double ZIGZAG_MAX_SLOPE = 3;
    /** Kleinster zulässiger Anstieg von φ quer zu den Reihen (Fluss). */
    static final double MIN_DV = 0.5;
    /** Spaltenabstand, in dem Reihen abgetastet werden (gekrümmte: siehe {@link #columnStep()}). */
    static final double STEP_MM = 0.1;
    /** Genauigkeit der Flussreihen (mm): weit unter jeder Stichgenauigkeit. */
    private static final double NEWTON_TOL_MM = 1e-5;
    /** Seitenlänge des Fensters (Rauscheinheiten), in dem die Rauschsteigung abgeschätzt wird. */
    private static final int NOISE_WINDOW = 24;
    private static final double NOISE_SAMPLE = 0.2;

    private enum Pattern { LINEAR, WAVE, ZIGZAG, NOISE }

    /** Reihenrichtung d und Normale n. */
    final double dx;
    final double dy;
    final double nx;
    final double ny;
    /** Reihenabstand (mm). */
    final double spacing;

    private final Pattern pattern;
    /** Wirksame Auslenkung A (mm), nach der Begrenzung. */
    private final double amp;
    /** Wellenlänge λ bzw. Strukturgröße σ (mm). */
    private final double length;
    /** Normierung c. */
    private final double gain;
    private final RowNoise noise;
    /** Bogenlänge einer Reihe über eine Periode, abgetastet wie in {@link Rows}. */
    private final double arcPerPeriod;

    private RowField(double angleDeg, double spacing, Pattern pattern, double amp, double length, double gain,
                     RowNoise noise) {
        double a = Math.toRadians(angleDeg);
        this.dx = Math.cos(a);
        this.dy = -Math.sin(a);
        this.nx = Math.sin(a);
        this.ny = Math.cos(a);
        this.spacing = spacing;
        this.pattern = pattern;
        this.amp = amp;
        this.length = length;
        this.gain = gain;
        this.noise = noise;
        this.arcPerPeriod = period() > 0 ? arcOverPeriod() : 0;
    }

    /** Feld für die Stichart des Stils; alles außer Wellen, Zickzack und Fluss ist gerade. */
    static RowField of(LayerStyle s, double angleDeg, double spacing) {
        FillType t = s.fill;
        if (t == FillType.WAVE || t == FillType.ZIGZAG) {
            return wave(angleDeg, spacing, s.waveAmpMm, s.waveLengthMm, t == FillType.ZIGZAG);
        }
        if (t == FillType.NOISE) {
            return noise(angleDeg, spacing, s.noiseAmpMm, s.noiseScaleMm, s.seed);
        }
        return linear(angleDeg, spacing);
    }

    static RowField linear(double angleDeg, double spacing) {
        return new RowField(angleDeg, checked(spacing), Pattern.LINEAR, 0, 0, 1, null);
    }

    /**
     * Wellen (Sinus) oder Zickzack (Dreieck). Sinus: |∇φ|/c läuft von 1 bis
     * √(1 + (2πA/λ)²), die Auslenkung wird begrenzt, bis das Verhältnis in den
     * erlaubten Bereich passt. Dreieck: die Steigung ist überall gleich, c gleicht sie
     * exakt aus; begrenzt wird sie auf {@link #ZIGZAG_MAX_SLOPE} (A ≤ 0,75 λ), weil die
     * Lücken an den Knicken mit der Steigung wachsen.
     */
    static RowField wave(double angleDeg, double spacing, double amp, double lambda, boolean zigzag) {
        double lam = Math.max(1.0, lambda);
        double a = Math.max(0, amp);
        if (!(a > 0)) {
            return linear(angleDeg, spacing);
        }
        if (zigzag) {
            // Steilere Flanken lassen an jedem Knick Stoff zwischen den Reihen frei (die Reihen
            // laufen dort fast quer zum Winkel, der Abstand am Knick wächst auf ≈ den vollen
            // Reihenabstand): Steigung höchstens 4A/λ = 3.
            a = Math.min(a, ZIGZAG_MAX_SLOPE * lam / 4);
            double g = Math.hypot(1, 4 * a / lam);
            return new RowField(angleDeg, checked(spacing), Pattern.ZIGZAG, a, lam, 1 / g, null);
        }
        double maxSlope = Math.sqrt(sq(GRAD_MAX / GRAD_MIN) - 1);
        a = Math.min(a, maxSlope * lam / (2 * Math.PI));
        double gMax = Math.hypot(1, 2 * Math.PI * a / lam);
        return new RowField(angleDeg, checked(spacing), Pattern.WAVE, a, lam, gain(1, gMax), null);
    }

    /**
     * Fluss: Steigung des Rauschens einmal in einem festen Fenster abtasten und die
     * größte Auslenkung ≤ A suchen, bei der |∇φ| und ∂φ/∂v in ihren Grenzen bleiben.
     * Das Fenster ist unabhängig von der Fläche, damit alle Inseln dieselbe Auslenkung
     * bekommen (und ihre Reihen zusammenpassen); es deckt die Extremwerte des
     * stationären Rauschens praktisch ab, garantiert sie aber nicht.
     */
    static RowField noise(double angleDeg, double spacing, double amp, double scale, long seed) {
        double sigma = Math.max(1.0, scale);
        if (!(amp > 0)) {
            return linear(angleDeg, spacing);
        }
        RowNoise rn = new RowNoise(seed);
        double ang = Math.toRadians(angleDeg);
        double ux = Math.cos(ang);
        double uy = -Math.sin(ang);
        double vx = Math.sin(ang);
        double vy = Math.cos(ang);
        int n = (int) (NOISE_WINDOW / NOISE_SAMPLE);
        double[] pu = new double[n * n];
        double[] pv = new double[n * n];
        double[] g = new double[2];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                rn.eval(i * NOISE_SAMPLE, j * NOISE_SAMPLE, g);
                pu[j * n + i] = (g[0] * ux + g[1] * uy) / sigma;
                pv[j * n + i] = (g[0] * vx + g[1] * vy) / sigma;
            }
        }
        double lo = 0;
        double hi = 1;
        if (!noiseFits(amp, pu, pv, null)) {
            for (int it = 0; it < 40; it++) {
                double mid = 0.5 * (lo + hi);
                if (noiseFits(mid * amp, pu, pv, null)) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
        } else {
            lo = 1;
        }
        double a = lo * amp;
        double[] range = new double[2];
        noiseFits(a, pu, pv, range);
        return new RowField(angleDeg, checked(spacing), Pattern.NOISE, a, sigma, gain(range[0], range[1]), rn);
    }

    /** Hält die Auslenkung a die Grenzen ein? {@code range} erhält, falls gegeben, {min, max} von |∇φ|/c. */
    private static boolean noiseFits(double a, double[] pu, double[] pv, double[] range) {
        double gMin = Double.MAX_VALUE;
        double gMax = 0;
        double dvMin = Double.MAX_VALUE;
        for (int i = 0; i < pu.length; i++) {
            double dv = 1 + a * pv[i];
            double g = Math.hypot(a * pu[i], dv);
            gMin = Math.min(gMin, g);
            gMax = Math.max(gMax, g);
            dvMin = Math.min(dvMin, dv);
        }
        if (range != null) {
            range[0] = gMin;
            range[1] = gMax;
        }
        return dvMin >= MIN_DV && gMax <= gMin * GRAD_MAX / GRAD_MIN;
    }

    /** c so, dass die lockerste Stelle den Nennabstand hat, außer die dichteste läge dann über der Grenze. */
    private static double gain(double gMin, double gMax) {
        return Math.min(1 / gMin, GRAD_MAX / gMax);
    }

    private static double checked(double spacing) {
        if (!(spacing > 0.05)) {
            throw new IllegalArgumentException("Reihenabstand zu klein: " + spacing + " mm");
        }
        return spacing;
    }

    private static double sq(double v) {
        return v * v;
    }

    // ------------------------------------------------------------------ Abfragen

    boolean straight() {
        return pattern == Pattern.LINEAR;
    }

    /** Wirksame Auslenkung A (mm) nach der Begrenzung. */
    double amplitude() {
        return amp;
    }

    double u(double x, double y) {
        return dx * x + dy * y;
    }

    double v(double x, double y) {
        return nx * x + ny * y;
    }

    double x(double u, double v) {
        return u * dx + v * nx;
    }

    double y(double u, double v) {
        return u * dy + v * ny;
    }

    /** φ an (x, y). */
    double phi(double x, double y) {
        double u = u(x, y);
        double v = v(x, y);
        return switch (pattern) {
            case LINEAR -> v;
            case WAVE, ZIGZAG -> gain * (v + shape(u));
            case NOISE -> gain * (v + amp * noise.eval(x / length, y / length, new double[2]));
        };
    }

    /** Querkoordinate der Geraden, um die Reihe k schwingt (höchstens {@link #reach()} daneben). */
    double baseV(int k) {
        return (k + 0.5) * spacing / gainOrOne();
    }

    /** Größte Abweichung einer Reihe von ihrer Geraden (mm), für die Wahl der Reihennummern. */
    double reach() {
        return pattern == Pattern.LINEAR ? 0 : amp;
    }

    /** Erste Reihe, die v ≥ vMin erreichen kann. */
    int firstRow(double vMin) {
        return (int) Math.floor((vMin - reach()) * gainOrOne() / spacing - 0.5) - 1;
    }

    /** Letzte Reihe, die v ≤ vMax erreichen kann. */
    int lastRow(double vMax) {
        return (int) Math.ceil((vMax + reach()) * gainOrOne() / spacing - 0.5) + 1;
    }

    private double gainOrOne() {
        return pattern == Pattern.LINEAR ? 1 : gain;
    }

    /**
     * Querkoordinate v der Reihe k über der Längskoordinate u. Wellen und Zickzack
     * geschlossen; Fluss per Newton ab {@code vGuess} (NaN = ab der Geraden), was mit
     * einem aus den Nachbarspalten fortgesetzten Wert meist nach einer Auswertung passt.
     */
    double rowV(int k, double u, double vGuess) {
        double target = baseV(k);
        return switch (pattern) {
            case LINEAR -> target;
            case WAVE, ZIGZAG -> target - shape(u);
            case NOISE -> solveNoise(target, u, Double.isNaN(vGuess) ? target : vGuess);
        };
    }

    private double solveNoise(double target, double u, double v0) {
        double[] g = new double[2];
        double v = v0;
        for (int it = 0; it < 12; it++) {
            double x = x(u, v);
            double y = y(u, v);
            double f = v + amp * noise.eval(x / length, y / length, g) - target;
            if (Math.abs(f) < NEWTON_TOL_MM) {
                break;
            }
            double fv = 1 + amp * (g[0] * nx + g[1] * ny) / length;
            v -= f / Math.max(fv, MIN_DV / 2);
        }
        return v;
    }

    /** Wellenform über u: A·sin(2πu/λ) bzw. Dreieck mit Knicken bei Vielfachen von λ/2. */
    private double shape(double u) {
        double t = u / length;
        if (pattern == Pattern.WAVE) {
            return amp * Math.sin(2 * Math.PI * t);
        }
        double f = t - Math.floor(t);
        return amp * (1 - 4 * Math.abs(f - 0.5));
    }

    /** Periode der Reihenform in u (0 = keine). */
    double period() {
        return pattern == Pattern.WAVE || pattern == Pattern.ZIGZAG ? length : 0;
    }

    /**
     * Spaltenabstand für gekrümmte Reihen: ≈ 0,1 mm, bei periodischen Formen so, dass
     * eine halbe Periode ganzzahlig oft hineinpasst — dann liegen die Zickzack-Knicke
     * genau auf Spalten und jede Periode hat dieselbe abgetastete Bogenlänge.
     */
    double columnStep() {
        double p = period();
        if (p <= 0) {
            return STEP_MM;
        }
        // Längs der Reihe ≈ STEP_MM: In steilen Flanken liegt eine Spalte sonst um
        // √(1 + Steigung²) × STEP_MM Faden auseinander, und schmale Löcher fielen durch.
        double slope = pattern == Pattern.ZIGZAG ? 4 * amp / length : 2 * Math.PI * amp / length;
        double step = STEP_MM / Math.hypot(1, slope);
        return p / 2 / Math.ceil(p / 2 / step);
    }

    /**
     * Globale Bogenlänge an der Spalte u0 = Vielfaches der Periode (Wellen, Zickzack):
     * Alle Reihen sind dort um v verschobene Kopien, ihre Bogenlänge ab u = 0 ist also
     * für alle gleich — so liegen die Einstiche aller Reihen auf einem gemeinsamen Gitter.
     * Für gerade Reihen und den Fluss: u0 selbst (beim Fluss eine Näherung).
     */
    double arcAtPeriodStart(double u0) {
        double p = period();
        return p > 0 ? Math.rint(u0 / p) * arcPerPeriod : u0;
    }

    private double arcOverPeriod() {
        double h = columnStep();
        int m = (int) Math.round(period() / h);
        double arc = 0;
        double prev = shape(0);
        for (int i = 1; i <= m; i++) {
            double cur = shape(i * h);
            arc += Math.hypot(h, cur - prev);
            prev = cur;
        }
        return arc;
    }
}
