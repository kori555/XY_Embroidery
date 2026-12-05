"""Bildgetreue Linien fuer den PNG-Import (Umriss, Mittellinie, One-Line).

Warum die Linien bisher treppig ("dreieckig") wurden
----------------------------------------------------
Das Bild wurde vor jeder Geometrie in eine reine 0/1-Maske verwandelt. Die
Kontur einer solchen Maske laeuft zwangslaeufig auf Pixelkanten entlang, das
Skelett auf Pixelmitten - eine schraege Linie wird so zu einer Treppe mit
genau einem Arbeitspixel Stufenhoehe (bei 25 cm Motivbreite rund 0,3 mm, so
breit wie der Faden). Das Abtasten auf Stichlaenge setzte die Einstiche dann
mal auf die Stufe, mal auf die Kante: jeder Stich kippt um 10-20 Grad hin
und her. Gemessen an einer eigentlich geraden Linie: 2,8 Richtungswechsel je
10 mm, 0,07 mm Zickzack. Kein Regler (Stichlaenge, Schwelle, Entrauschen)
aendert daran etwas - die Stufe steckt in der Maske selbst.

Was dieses Modul stattdessen macht
----------------------------------
1. Subpixel. Das Graubild (die Kantenglaettung des Originals) weiss genauer
   als die Maske, wo eine Kante liegt. Daraus wird ein Feld mit Vorzeichen
   gebaut (Tinte > 0), dessen Nulllinie die Kante ist - auf Bruchteile eines
   Pixels genau. Das Vorzeichen wird an die Maske geklemmt: welche Formen,
   Loecher und Aeste es gibt, entscheidet weiter allein die Maske (also
   dieselben Pfade und dieselben Spruenge wie vorher).
   Umriss: die Kontur dieses Feldes. Mittellinie/One-Line: jeder Skelett-
   punkt wird in die Mitte zwischen die beiden Subpixel-Kanten des Strichs
   geschoben - das beseitigt nebenbei den halben Pixel Versatz des Skeletts.
2. Ecken. Nur wo das Bild eine Ecke BELEGT, wird eine gesetzt: zwei gerade
   Schenkel, kein Kreis passt, ihr Schnittpunkt liegt nah an der gerundeten
   Spitze und das Graubild zeigt bis dorthin Material. Dann liegt genau auf
   der Ecke ein Einstich. Abgerundete Ecken, Boegen und Kreise bestehen den
   Test nicht und bleiben rund - "gerade" heisst hier nicht "alles eckig".
3. Zwischen den Ecken. Leichte Glaettung entlang der Linie, deren Staerke
   dem oertlichen Kruemmungsradius folgt (eine Kurve schrumpft dadurch um
   hoechstens 0,08 px). Danach werden Abschnitte, die nachweislich gerade
   sind (Abweichung <= 0,4 px, keine Woelbung, mindestens 10 px lang), exakt
   auf ihre Ausgleichsgerade gelegt. Eine Kurve erfuellt das nicht und
   bleibt Kurve; eine Treppe oder ein Wackeln erfuellt es und wird gerade.
4. Einstiche. Exakt auf jeder Ecke und jeder scharfen Wendung, dazwischen
   gleichmaessig verteilt - nie laenger als die Stichlaenge und keine
   Winzstiche unter 0,3 mm.

Kleine Vorlagen werden fuer die Erkennung hochskaliert (f_up). Ist die
Vorlage kantengeglaettet, hat sie danach keine groesseren Stufen, nur weniger
echte Pixel: ihre Toleranzen wachsen nur mit sqrt(f_up) (f_tol), was von der
Unschaerfe der Vorlage abhaengt (Schenkellaenge, Rundungszone) mit f_up. Eine
hartkantige Vorlage hat Treppenstufen von f_up Arbeitspixeln: die werden
weggezeichnet (Weichzeichnung f_up/2, breitere Glaettung entlang langer
Linien), ueber laengere Fenster geprueft, und eine einzelne Stufe gilt nie als
Woelbung - die Toleranzen selbst wachsen aber nur mit f_up, ohne Zusatzfaktor
(der fruehere Faktor 2 machte aus Kurven Dreieckswellen und aus kleinen
Ringen D-Formen).

Umriss-Spitzen werden nur verlaengert, wo das Bild einen Keil zeigt: die
Tinte liegt innen in der Wendung (quer zu den Schenkeln gemessen), laeuft zur
Spitze hin allmaehlich aus und deckt an der Spitze noch einen Bruchteil von
phi/360. Fast parallele Schenkel (Strichende) werden nie zugespitzt.
Mittellinien-Ecken brauchen nach aussen die halbe Strichbreite Tinte - ist
der Strich selbst rund gefuehrt, bleibt die Ecke rund.

Die Zahlen sind auf 12 synthetischen Testbildern und drei echten Vorlagen
vermessen (README, "Bildgetreue Linien") und bewusst keine Regler in der
Oberflaeche. Alle Geometrie rechnet in Arbeitsbild-Pixeln (x = Spalte,
y = Zeile), erst beim Einstich-Setzen in Millimetern. Es gibt keinen
Modulzustand: was eine Umwandlung braucht, steckt in einem LineGeom-Objekt
- der Server darf mehrere Umwandlungen gleichzeitig rechnen.
"""
from __future__ import annotations

import bisect
import math
from collections import defaultdict
from dataclasses import dataclass
from typing import Optional

import numpy as np
from scipy.ndimage import fourier_gaussian, gaussian_filter, gaussian_filter1d, map_coordinates


@dataclass(frozen=True)
class LineGeomParams:
    """Vermessene Parameter. px = Arbeitsbild-Pixel; "x f_up" = waechst mit
    dem Hochskalierfaktor kleiner Vorlagen - genauer mit f_tol (build_geom):
    f_up bei hartkantigen, sqrt(f_up) bei kantengeglaetteten Vorlagen."""
    sigma_b: float = 0.5           # px, Weichzeichnung des Graufelds vor der Konturfindung
    sigma_b_mask: float = 0.8      # px, dasselbe fuer reine Masken (Farbauszuege, kein Graubild)
    h: float = 0.5                 # px, Punktabstand der dichten Arbeitslinien
    sigma_s: float = 1.2           # px (x f_up), staerkste Glaettung entlang der Linie
    sigma_min: float = 0.35        # px, schwaechste Glaettung (enge Kurven)
    shrink_max: float = 0.08       # px, so weit darf eine Kurve durch die Glaettung schrumpfen
    curv_presmooth: float = 1.2    # px (x f_up), Vorglaettung fuer die Kruemmungsschaetzung
    curv_chord: float = 3.0        # px (x f_up), Sehne fuer die Kruemmungsschaetzung
    eps_line: float = 0.40         # px (x f_up), groesste Abweichung eines geraden Stuecks
    s_max: float = 0.12            # px (x f_up), groesste Woelbung eines geraden Stuecks
    s_big: float = 0.30            # px (fest), ab dieser Woelbung immer eine Kurve (hartkantig: nur Parabeltest)
    quad_explain: float = 0.6      # dazwischen: Kurve, wenn eine Parabel den Rest auf < 60 % drueckt
    L_min: float = 10.0            # px (x f_up), Mindestlaenge eines geraden Stuecks
    corner_turn: float = 35.0      # Grad, ab dieser Richtungsaenderung ein Eckenkandidat
    hairpin_turn: float = 172.0    # Grad, darueber Wende/Strichende: festhalten, nicht zuspitzen
    edge_hairpin_turn: float = 165.0  # Grad, dasselbe fuer Umrisse (Strichenden, Dornspitzen)
    pin_turn: float = 60.0         # Grad, abgelehnte Kandidaten ab hier werden festgehalten ...
    pin_chord_rel: float = 0.5     # ... wenn sie auch ueber diese Sehne (x Stichlaenge) so stark knicken
    turn_chord: float = 2.0        # px, Sehne fuer das Richtungsprofil der Kandidaten
    c_round: float = 1.0           # px (x f_up), typische Rundung einer echten Ecke im Bild
    arm_len: float = 4.0           # px (x f_up, voll: Unschaerfe), Laenge der Eckschenkel fuer die Geradenanpassung
    arm_rms: float = 0.22          # px (x f_up), Restabweichung eines Schenkels
    arm_sag: float = 0.25          # px (x f_up), Woelbung eines Schenkels
    arm_bend: float = 0.15         # px (x f_up), biegen sich beide Schenkel so stark mit der Wendung: Bogen
    circ_rms: float = 0.12         # px (x f_up), passt ein Kreis besser, ist es eine Kurve
    circ_noise: float = 2.0        # ... oder passt er fast so gut wie die Schenkel (x deren Rauschen)
    dmax_abs: float = 0.6          # px (x f_up), Schnittpunkt hoechstens so weit + dmax_rel * erwartet
    dmax_rel: float = 1.6
    zone_tol: float = 0.35         # px (x f_up, voll: Unschaerfe), so weit darf die Rundung ausserhalb der Schenkel liegen
    ev_min_dx: float = 1.0         # px, weitere Verlaengerungen brauchen Beleg im Graubild
    ev_min: float = 0.045          # mittlere Deckung im Keil zwischen Rundung und Spitze
    ev_apex: float = 0.25          # Deckung an der Spitze mindestens das x phi/360 (echter Keil) ...
    ev_apex_steep: float = 0.6     # ... bei Wendungen ab steep_turn mindestens das x phi/360
    steep_turn: float = 150.0      # Grad
    ev_clamp: float = 1.0          # zu duenne Spitze: zuruecknehmen bis Deckung >= das x phi/360 ...
    ev_clamp_min: float = 0.2      # ... bleibt dabei weniger als dieser Anteil der Verlaengerung: keine Spitze
    ev_clamp_phi: float = 50.0     # Grad Oeffnung: nur so schmale Spitzen werden zurueckgenommen statt verworfen
    dx_cap: float = 6.0            # px (x f_up), nie weiter als das verlaengern
    anchor_turn: float = 40.0      # Grad, scharfe Wendungen bekommen einen Einstich
    anchor_chord_mm: float = 0.35  # mm, Sehne fuer diesen Test ...
    anchor_chord_stitch: float = 0.35  # ... mindestens so viele Stichlaengen (Pixelzacken zaehlen nicht)
    anchor_chord_rel: float = 0.5  # x Stichlaenge: Mindestabstand solcher Wendungen zu anderen Pflichtpunkten
    anchor_arm_rel: float = 1.0    # x Stichlaenge: so lang muessen beide Schenkel der Wendung sein
    anchor_arm_sharp: float = 90.0  # Grad: so scharfe Wendungen (Spitze einer kleinen Schlaufe) ...
    anchor_arm_sharp_rel: float = 0.5  # ... brauchen nur so lange Schenkel (x Stichlaenge)
    anchor_geo_rel: float = 0.5    # x Stichlaenge: Pflichtpunkte mit beiden Nachbarn naeher fallen weg
    min_piece_mm: float = 0.45     # mm, naeher beieinander liegende Pflichtpunkte werden vereint
    join_gap_mm: float = 0.35      # mm, Pfade mit so kleiner Luecke werden in einem Zug genaeht
    min_stitch_mm: float = 0.3     # mm, Sicherheitsnetz gegen Winzstiche
    center_max_shift: float = 1.2  # px, so weit darf ein Skelettpunkt verschoben werden
    center_round_tol: float = 0.35  # px (x f_up), Mittellinien-Ecke: Aussenkante darf so viel naeher als die halbe Strichbreite sein ...
    center_round_blur: float = 0.5  # px^2, ... plus das / halbe Strichbreite (Weichzeichnung am engen runden Stoss)
    t_radius: float = 3.0          # px, One-Line: Astende an T-Kreuzung auf die Durchgangslinie
    t_taper: float = 3.0           # px, ueber diese Laenge auslaufend
    hard_sigma: float = 0.5        # x f_up: Weichzeichnung hartkantiger, hochskalierter Vorlagen (Treppe weg)
    aa_tol_exp: float = 0.5        # geglaettete Vorlagen: Toleranzen wachsen nur mit f_up ** das
    hard_lmin: float = 2.0         # hartkantig: Mindestlaenge eines geraden Stuecks so viel laenger
    hard_smooth: float = 3.0       # hartkantig: staerkste Glaettung entlang der Linie so viel breiter ...
    hard_smooth_len: float = 8.0   # px (x f_up): ... voll erst ab Stuecken von hard_smooth x dieser Laenge
    hard_arm: float = 1.5          # hartkantig: Eckschenkel so viel laenger (Pixel-V ist noch keine Ecke)
    fft_sigma: float = 12.0        # px: breitere Weichzeichnung per FFT (gaussian_filter kostet ~ sigma)


PARAMS = LineGeomParams()


@dataclass
class LineGeom:
    """Alles, was eine Umwandlung ueber das Bild wissen muss (keine globalen Daten)."""
    field: np.ndarray      # Vorzeichenfeld (Tinte > 0), um pad Pixel gepolstert
    pad: int
    fg: float              # typischer Feldwert in der Tinte ...
    bg: float              # ... und im Hintergrund (fuer die Deckung 0..1)
    f_up: float            # Hochskalierfaktor Vorlage -> Arbeitsbild (>= 1)
    sigma: float           # tatsaechlich verwendete Weichzeichnung
    prm: LineGeomParams
    f_tol: float = 1.0     # so wachsen die "x f_up"-Toleranzen tatsaechlich (siehe build_geom)
    hard: bool = False     # hartkantige, hochskalierte Vorlage
    stitch_px: float = 0.0  # Stichlaenge in Arbeitspixeln (0 = unbekannt), setzt png_import

    def ink(self, P) -> np.ndarray:
        """Tintendeckung 0..1 des (weichgezeichneten) Arbeitsbilds an den Punkten P."""
        P = np.atleast_2d(P)
        v = map_coordinates(self.field, [P[:, 1] + self.pad, P[:, 0] + self.pad], order=1, mode="nearest")
        return np.clip((v - self.bg) / (self.fg - self.bg), 0.0, 1.0)


def is_hard_edged(gray_src: np.ndarray) -> bool:
    """Hat die VORLAGE harte Kanten (keine Kantenglaettung)? Gemessen am
    Anteil mittlerer Grauwerte direkt an den Kanten: unter 8 % = hart."""
    g = gray_src.astype(np.float64)
    lo, hi = float(g.min()), float(g.max())
    rng = max(hi - lo, 1.0)
    dx = np.abs(np.diff(g, axis=1)) > 0.5 * rng
    dy = np.abs(np.diff(g, axis=0)) > 0.5 * rng
    e = np.zeros(g.shape, bool)
    e[:, :-1] |= dx
    e[:, 1:] |= dx
    e[:-1, :] |= dy
    e[1:, :] |= dy
    ee = e.copy()
    ee[1:] |= e[:-1]
    ee[:-1] |= e[1:]
    ee[:, 1:] |= e[:, :-1]
    ee[:, :-1] |= e[:, 1:]
    v = g[ee]
    if v.size == 0:
        return False
    return bool(np.mean((v > lo + 0.15 * rng) & (v < hi - 0.15 * rng)) < 0.08)


def _gauss_fft(F, sigma):
    """Gauss-Weichzeichnung ueber die FFT - Aufwand unabhaengig von sigma.
    gaussian_filter kostet proportional zu sigma: eine hartkantige Winz-
    vorlage (2x2 px, f_up 400, sigma 200) brauchte damit bis zu 7 s. Das Feld
    ist ringsum mehr als 3 sigma breit mit Hintergrund gepolstert, der
    periodische Rand der FFT sieht dort also dasselbe wie mode="nearest"
    (Abweichung im Ergebnis unter 1 Mikrometer)."""
    H = fourier_gaussian(np.fft.rfft2(F), sigma, n=F.shape[1])
    return np.fft.irfft2(H, s=F.shape)


def build_geom(mask: np.ndarray, gray: Optional[np.ndarray] = None, t: float = 128,
               dark: bool = True, f_up: float = 1.0, hard: bool = False,
               prm: LineGeomParams = PARAMS) -> LineGeom:
    """Vorzeichenfeld aus dem Graubild (oder, ohne passendes Graubild, aus
    der weichgezeichneten Maske). Das Vorzeichen folgt exakt der Maske -
    damit bleibt die Topologie (Formen, Loecher, Aeste) die der Maske."""
    hard = bool(hard and f_up >= 1.5)
    f_up = max(1.0, float(f_up))
    # Toleranzen: Eine hochskalierte GEGLAETTETE Vorlage hat keine groesseren
    # Stufen, nur weniger echte Pixel - ihre Toleranzen wachsen nur mit
    # sqrt(f_up). Eine hartkantige hat Treppenstufen von f_up Arbeitspixeln:
    # die werden zuerst weggezeichnet (sigma ~ f_up / 2), die Toleranzen
    # wachsen dann mit f_up - aber nie mit einem Zusatzfaktor obendrauf.
    f_tol = f_up if hard else f_up ** prm.aa_tol_exp
    F = None
    sigma = prm.sigma_b
    if gray is not None and gray.shape == mask.shape:
        gf = gray.astype(np.float64)
        F = ((t - 0.5) - gf) if dark else (gf - (t + 0.5))
        diff = (F > 0) != mask
        if diff.mean() > 0.02:
            F = None                              # Maske stammt nicht aus diesem Graubild
        elif diff.any():
            # Entrauschen hat Flecken entfernt / Loecher gefuellt: dort gilt die Maske
            fg = float(np.median(F[mask])) if mask.any() else 64.0
            bg = float(np.median(F[~mask])) if (~mask).any() else -64.0
            F[diff & mask] = max(fg, 1.0)
            F[diff & ~mask] = min(bg, -1.0)
    if F is None:
        F = (mask.astype(np.float64) - 0.5) * 128.0
        sigma = max(sigma, prm.sigma_b_mask)
    if hard:
        sigma = max(sigma, prm.hard_sigma * f_up)
    pad = int(math.ceil(3 * sigma)) + 2
    Fp = np.pad(F, pad, constant_values=float(min(F.min(), -1.0)))
    if sigma > prm.fft_sigma:
        Fp = _gauss_fft(Fp, sigma)
    elif sigma > 0:
        Fp = gaussian_filter(Fp, sigma, mode="nearest")
    Mp = np.pad(mask, pad)
    fg = float(np.median(F[mask])) if mask.any() else 1.0
    bg = float(np.median(F[~mask])) if (~mask).any() else -1.0
    Fp[Mp & (Fp <= 1e-3)] = 1e-3                  # gleiches Vorzeichenmuster wie die Maske
    Fp[~Mp & (Fp >= -1e-3)] = -1e-3
    return LineGeom(Fp, pad, max(fg, 1e-3), min(bg, -1e-3), f_up, sigma, prm, f_tol, hard)


# --------------------------------------------------------------------------
# Polylinien-Helfer (Pixel, (x, y) = (Spalte, Zeile))
# --------------------------------------------------------------------------

def _dedup(P):
    if len(P) < 2:
        return P
    d = np.hypot(*np.diff(P, axis=0).T)
    return P[np.r_[True, d > 1e-9]]


def _arc(P):
    return np.r_[0.0, np.cumsum(np.hypot(*np.diff(P, axis=0).T))]


def _resample(P, h, closed=False):
    """Gleichmaessig nach Bogenlaenge; beide Enden bleiben (geschlossen: erster == letzter)."""
    P = _dedup(np.asarray(P, float))
    if len(P) < 2:
        return P
    s = _arc(P)
    n = max(2, int(round(s[-1] / h)) + 1)
    t = np.linspace(0.0, s[-1], n)
    Q = np.column_stack([np.interp(t, s, P[:, 0]), np.interp(t, s, P[:, 1])])
    Q[0], Q[-1] = P[0], P[-1]
    return Q


def _turn_profile(U, k, closed):
    """Vorzeichenbehaftete Richtungsaenderung (Grad) an jedem Punkt zwischen
    Sehnen ueber k Punkte."""
    n = len(U)
    ang = np.zeros(n)
    if closed:
        B = U[:-1]
        if len(B) < 2 * k + 1:
            return ang
        v1 = B - np.roll(B, k, axis=0)
        v2 = np.roll(B, -k, axis=0) - B
        a = np.degrees(np.arctan2(v1[:, 0] * v2[:, 1] - v1[:, 1] * v2[:, 0], (v1 * v2).sum(1)))
        ang[:-1] = a
        ang[-1] = a[0]
        return ang
    if n < 2 * k + 1:
        return ang
    v1 = U[k:n - k] - U[:n - 2 * k]
    v2 = U[2 * k:] - U[k:n - k]
    ang[k:n - k] = np.degrees(np.arctan2(v1[:, 0] * v2[:, 1] - v1[:, 1] * v2[:, 0], (v1 * v2).sum(1)))
    return ang


def _local_max(a, k, closed, thr):
    """Stellen mit |a| >= thr, die im Umkreis +-k das Maximum sind. Ein
    Plateau gleicher Maxima (z.B. exakte Wende um 180 Grad) liefert seine Mitte."""
    A = np.abs(a[:-1] if closed else a)
    m = len(A)
    cand = []
    for i in np.flatnonzero(A >= thr):
        w = A[np.arange(i - k, i + k + 1) % m] if closed else A[max(0, i - k):min(m, i + k + 1)]
        if A[i] >= w.max() - 1e-9:
            cand.append(int(i))
    idx, g = [], []
    for i in cand:
        if g and i - g[-1] <= 1 and abs(A[i] - A[g[-1]]) < 1e-6:
            g.append(i)
            continue
        if g:
            idx.append(g[len(g) // 2])
        g = [i]
    if g:
        idx.append(g[len(g) // 2])
    return idx


def _tls(P):
    """Ausgleichsgerade (senkrechte Abstaende): Schwerpunkt c, Richtung u,
    Lage entlang der Geraden x und Abstaende r je Punkt. Hauptachse der
    2x2-Streumatrix geschlossen gerechnet (laeuft zehntausendfach)."""
    c = P.mean(0)
    X = P - c
    X0, X1 = X[:, 0], X[:, 1]
    th = 0.5 * math.atan2(2.0 * float(X0 @ X1), float(X0 @ X0) - float(X1 @ X1))
    cu, su = math.cos(th), math.sin(th)
    return c, np.array([cu, su]), X0 * cu + X1 * su, X1 * cu - X0 * su


def _sagitta(x, r):
    """Parabel r ~ a + b*xn + k*xn^2 ueber der auf [-1, 1] normierten
    Laufkoordinate xn. k ist die Woelbung des Stuecks. Rueckgabe
    ((a, b, k), xn) oder (None, None) fuer ein entartetes Stueck."""
    half = 0.5 * (x.max() - x.min())
    if half <= 0:
        return None, None
    xn = x / half
    x2 = xn * xn
    # Normalgleichungen (3x3, gut konditioniert da xn in [-1, 1]) per Cramer
    s0, s1, s2 = float(len(xn)), float(xn.sum()), float(x2.sum())
    s3, s4 = float(x2 @ xn), float(x2 @ x2)
    b0, b1, b2 = float(r.sum()), float(xn @ r), float(x2 @ r)
    m00, m01, m02 = s2 * s4 - s3 * s3, s1 * s4 - s2 * s3, s1 * s3 - s2 * s2
    det = s0 * m00 - s1 * m01 + s2 * m02
    if abs(det) < 1e-12 * max(1.0, s0 * s2 * s4):
        coef, *_ = np.linalg.lstsq(np.column_stack([np.ones_like(xn), xn, x2]), r, rcond=None)
        return coef, xn
    a = (b0 * m00 - s1 * (b1 * s4 - s3 * b2) + s2 * (b1 * s3 - s2 * b2)) / det
    b = (s0 * (b1 * s4 - s3 * b2) - b0 * m01 + s2 * (s1 * b2 - b1 * s2)) / det
    k = (s0 * (s2 * b2 - s3 * b1) - s1 * (s1 * b2 - s3 * b0) + s2 * (s1 * b1 - s2 * b0)) / det
    return (a, b, k), xn


def _circle_rms(P):
    x, y = P[:, 0], P[:, 1]
    A = np.column_stack([x, y, np.ones_like(x)])
    try:
        sol, *_ = np.linalg.lstsq(A, x * x + y * y, rcond=None)
    except np.linalg.LinAlgError:
        return 0.0
    cx, cy = sol[0] / 2, sol[1] / 2
    R2 = sol[2] + cx * cx + cy * cy
    if R2 <= 0:
        return 1e9
    d = np.hypot(x - cx, y - cy) - math.sqrt(R2)
    return float(np.sqrt(np.mean(d * d)))


def _edge_dist(g: LineGeom, P, d, rmax):
    """Abstand von P (in der Tinte) entlang der Richtung d bis zur Subpixel-
    Kante (Nulldurchgang des Felds); rmax, wenn keine kommt."""
    ts = np.arange(0.0, rmax + 1e-9, 0.1)
    Q = P[None, :] + ts[:, None] * d[None, :]
    v = map_coordinates(g.field, [Q[:, 1] + g.pad, Q[:, 0] + g.pad], order=1, mode="nearest")
    j = np.flatnonzero(v <= 0.0)
    if not len(j):
        return float(rmax)
    j = int(j[0])
    if j == 0:
        return 0.0
    a, b = float(v[j - 1]), float(v[j])
    return float(ts[j - 1] + 0.1 * a / max(a - b, 1e-12))


def _intersect(c1, u1, c2, u2):
    A = np.array([[u1[0], -u2[0]], [u1[1], -u2[1]]])
    if abs(np.linalg.det(A)) < 1e-9:
        return None
    t = np.linalg.solve(A, c2 - c1)
    return c1 + u1 * t[0]


# --------------------------------------------------------------------------
# Ecken finden und zuspitzen
# --------------------------------------------------------------------------

def _arm_bend(A, g: LineGeom):
    """Ein Schenkel taugt nur, wenn er gerade ist: kleine Restabweichung, keine
    Woelbung. Rueckgabe None (krumm) oder seine Woelbung mit Vorzeichen
    (> 0 = nach links, in Laufrichtung A[0] -> A[-1])."""
    _c, u, x, r = _tls(A)
    if math.sqrt(float(np.mean(r * r))) > g.prm.arm_rms * g.f_tol:
        return None
    coef, _xn = _sagitta(x, r)
    if coef is None or abs(coef[2]) > g.prm.arm_sag * g.f_tol:
        return None
    return float(coef[2]) if np.dot(u, A[-1] - A[0]) >= 0 else -float(coef[2])


def _find_corners(U, closed, h, g: LineGeom, extra_round, kind):
    """Rueckgabe (Ecken, Festpunkte). Ecke = (i_Spitze, X, i_lo, i_hi):
    U[i_lo..i_hi] (die gerundete Spitze) wird durch den Schnittpunkt X der
    beiden Schenkelgeraden ersetzt. Festpunkte: Wenden/Strichenden und
    starke Knicke, die den Eckentest nicht bestehen - dort wird nicht
    geglaettet, aber auch nichts zugespitzt."""
    p, f_tol = g.prm, g.f_tol
    k = max(1, int(round(p.turn_chord * f_tol / h)))
    ang = _turn_profile(U, k, closed)
    cand = _local_max(ang, k, closed, p.corner_turn)
    if not cand:
        return [], []
    cand.sort(key=lambda i: -abs(ang[i]))
    body = U[:-1] if closed else U
    m = len(body)
    # Die Rundung einer echten Ecke kommt von der Unschaerfe der Vorlage und
    # waechst deshalb voll mit f_up (wie arm_n und zone_tol), nicht nur mit
    # f_tol - sonst setzten die Schenkel auf kleinen geglaetteten Vorlagen
    # mitten in der Rundung an und scharfe Ecken fielen durch.
    c_round = p.c_round * g.f_up + extra_round
    pin_turn = p.pin_turn
    # Schenkel beginnen erst hinter der Unschaerfe der Vorlage (waechst mit f_up)
    arm_n = int(math.ceil(p.arm_len * g.f_up * (p.hard_arm if g.hard else 1.0) / h))
    taken = np.zeros(m, bool)
    corners, pins = [], []

    def seg(i0, i1):
        if closed:
            return np.arange(i0, i1 + 1) % m
        return np.arange(max(0, i0), min(m - 1, i1) + 1)

    def free_reach(i, jmax):
        for jj in range(1, jmax + 1):
            for q in (i - jj, i + jj):
                if not closed and (q <= 0 or q >= m - 1):
                    return jj - 1
                if taken[q % m]:
                    return jj - 1
        return jmax

    def try_corner(i):
        # Schenkel ausserhalb der erwarteten Rundung anpassen; der Winkel
        # bestimmt, wie weit die Rundung reicht -> zweimal nachbessern
        tau = min(abs(ang[i]), 170.0)
        fit = None
        for _it in range(3):
            phi = max(180.0 - tau, 10.0)
            r0 = min(max(c_round / math.tan(math.radians(phi / 2.0)), 1.0), 12.0 * f_tol)
            j0 = int(math.ceil(r0 / h))
            j1 = min(j0 + arm_n, free_reach(i, j0 + arm_n))
            if j1 - j0 < max(3, int(math.ceil(1.5 * f_tol / h))):
                return "noarm"
            A1 = body[seg(i - j1, i - j0)]
            A2 = body[seg(i + j0, i + j1)]
            c1, u1, _x1, r1 = _tls(A1)
            c2, u2, _x2, r2 = _tls(A2)
            if np.dot(u1, A1[-1] - A1[0]) < 0:
                u1 = -u1
            if np.dot(u2, A2[-1] - A2[0]) < 0:
                u2 = -u2
            tau_new = abs(math.degrees(math.atan2(u1[0] * u2[1] - u1[1] * u2[0], float(np.dot(u1, u2)))))
            fit = (A1, A2, c1, u1, c2, u2, j0, j1, r1, r2)
            done = abs(tau_new - tau) < 3.0
            tau = tau_new
            if done:
                break
        A1, A2, c1, u1, c2, u2, j0, j1, r1, r2 = fit
        if tau >= (p.hairpin_turn if kind == "center" else p.edge_hairpin_turn):
            # Umriss: fast parallele Schenkel sind ein Strichende (runde
            # Kuppe), keine Spitze - ihr Schnittpunkt laege weit im Papier
            return "hairpin"
        if tau < p.corner_turn:
            return "smallturn"
        b1, b2 = _arm_bend(A1, g), _arm_bend(A2, g)
        if b1 is None or b2 is None:
            return "arm"                          # gebogene Schenkel: Kurve, keine Ecke
        # beide Schenkel biegen sich merklich MIT der Wendung: die Rundung
        # laeuft in die Schenkel hinein - ein Bogen (Sinuskuppe, runde Ecke)
        sgn = 1.0 if (u1[0] * u2[1] - u1[1] * u2[0]) > 0 else -1.0
        if min(sgn * b1, sgn * b2) > p.arm_bend * f_tol:
            return "bend"
        # ein Kreis erklaert die Stelle (kaum schlechter als die Schenkel ihre
        # Geraden): Bogen. Der Vergleich mit dem Rauschen der Schenkel haelt
        # verrauschte Kurvenkuppen (Treppe, Textur) rund.
        noise = math.sqrt(0.5 * (float(np.mean(r1 * r1)) + float(np.mean(r2 * r2))))
        if _circle_rms(body[seg(i - j1, i + j1)]) < max(p.circ_rms * f_tol, p.circ_noise * noise):
            return "circle"
        X = _intersect(c1, u1, c2, u2)
        if X is None:
            return "parallel"
        phi = max(180.0 - tau, 10.0)
        expect = c_round * (1.0 / math.sin(math.radians(phi / 2.0)) - 1.0)
        dX = float(np.hypot(*(X - body[i])))
        if dX > p.dmax_abs * f_tol + p.dmax_rel * expect:
            return "dmax"                         # Spitze viel weiter weg als eine Bildrundung: runde Ecke
        if np.dot(X - A1[-1], u1) < -0.5 or np.dot(A2[0] - X, u2) < -0.5:
            return "order"
        # Beleg im Graubild: zwischen gerundeter Spitze und X muss Material
        # allmaehlich auslaufen (echte Spitze), nicht schlagartig fehlen
        if kind == "center":
            # eine Mittellinien-Ecke liegt im Strich
            c = g.ink(body[i] + (X - body[i]) * np.array([0.25, 0.5, 0.75, 1.0])[:, None])
            if c.min() < 0.5 or dX > p.dx_cap * f_tol:
                return "evidence"
            # Eine scharfe Mittellinien-Ecke (Gehrung oder runder Stoss) hat
            # nach aussen mindestens die halbe Strichbreite Tinte vor sich. Ist
            # die Aussenkante naeher, ist schon der Strich selbst rund gefuehrt.
            n1 = np.array([-u1[1], u1[0]])
            n2 = np.array([-u2[1], u2[0]])
            rmax = 4.0 * extra_round + 4.0
            hw_arm = 0.25 * (_edge_dist(g, c1, n1, rmax) + _edge_dist(g, c1, -n1, rmax)
                             + _edge_dist(g, c2, n2, rmax) + _edge_dist(g, c2, -n2, rmax))
            b_out = u1 - u2
            nb = float(np.hypot(*b_out))
            # (ein runder Stoss hat aussen genau die halbe Strichbreite, die
            # Weichzeichnung zieht den engen Bogen dort etwas nach innen)
            tol = p.center_round_tol * f_tol + p.center_round_blur / max(hw_arm, 0.5)
            if nb > 1e-9 and _edge_dist(g, X, b_out / nb, rmax) < hw_arm - tol:
                return "round"
        elif dX > p.ev_min_dx:
            # Liegt die Tinte innen in der Wendung (Spitze einer Form) oder
            # aussen (Kerbe)? Quer zu beiden Schenkeln abgetastet - der Wert an
            # der Rundung selbst ist fuer dunne, blasse Strichenden zu unsicher.
            n1 = np.array([-u1[1], u1[0]])
            n2 = np.array([-u2[1], u2[0]])
            turn = 1.0 if (u1[0] * u2[1] - u1[1] * u2[0]) > 0 else -1.0
            side = (g.ink(c1 + 0.7 * n1)[0] - g.ink(c1 - 0.7 * n1)[0]
                    + g.ink(c2 + 0.7 * n2)[0] - g.ink(c2 - 0.7 * n2)[0])
            ink_wedge = side * turn >= 0.0
            c = g.ink(body[i] + (X - body[i]) * np.array([0.35, 0.55, 0.75, 0.95])[:, None])
            w = c if ink_wedge else 1.0 - c
            if float(w.mean()) < p.ev_min or not np.all(np.diff(w) <= 0.08) or dX > p.dx_cap * f_tol:
                return "evidence"
            # an der Spitze eines echten Keils (Oeffnung phi) deckt die Tinte
            # auch weichgezeichnet noch phi/360 - liegt X im leeren Papier,
            # ist die Spitze erfunden (Strichende, Dornspitze)
            wX = float(g.ink(X)[0]) if ink_wedge else 1.0 - float(g.ink(X)[0])
            # sehr spitze Keile (fast parallele Schenkel) brauchen mehr Beleg:
            # ein weich auslaufendes Strichende sieht dort fast wie ein Keil aus
            if wX < (p.ev_apex_steep if tau >= p.steep_turn else p.ev_apex) * phi / 360.0:
                # Zu wenig Tinte am Schnittpunkt. Bei schmalen Spitzen (Blatt,
                # Dorn, Oeffnung bis ev_clamp_phi) die Spitze nicht ganz
                # verwerfen, sondern bis dorthin zuruecknehmen, wo ein Keil
                # dieser Oeffnung seine Spitze haette (Deckung phi/360): die
                # Rasterung kappt echte Spitzen etwas - frueher fiel dann die
                # ganze Spitze weg und der Faden wendete 0,4 mm zu frueh.
                # Breitere Ecken bleiben rund (abgerundete Rechtecke!), und
                # bleibt von der Verlaengerung kaum etwas, war es keine Spitze.
                if phi > p.ev_clamp_phi:
                    return "evidence"
                ts = np.linspace(1.0, 0.0, 41)
                Q = body[i][None, :] + (X - body[i])[None, :] * ts[:, None]
                v = g.ink(Q)
                v = v if ink_wedge else 1.0 - v
                ok = np.flatnonzero(v >= p.ev_clamp * phi / 360.0)
                if not len(ok) or ts[ok[0]] < p.ev_clamp_min:
                    return "evidence"
                X = Q[ok[0]]
        # die gerundete Zone darf nicht nennenswert AUSSERHALB der Schenkel liegen
        Z = body[seg(i - j0 + 1, i + j0 - 1)]
        if len(Z):
            n1 = np.array([-u1[1], u1[0]])
            n2 = np.array([-u2[1], u2[0]])
            sgn = 1.0 if (u1[0] * u2[1] - u1[1] * u2[0]) > 0 else -1.0
            tol = p.zone_tol * g.f_up         # Rundung durch die Bildunschaerfe: waechst mit f_up
            if (sgn * ((Z - c1) @ n1)).min() < -tol or (sgn * ((Z - c2) @ n2)).min() < -tol:
                return "zone"
        lo, hi = i - j0 + 1, i + j0 - 1
        if taken[seg(lo, hi)].any():
            return "overlap"
        taken[seg(i - j1, i + j1)] = True
        corners.append((i, X, lo, hi))
        return "corner"

    # Festpunkte muessen auch auf der Skala eines halben Stichs noch knicken:
    # ein Buckel der Garntextur (Foto) oder ein Pixelrest, viel kleiner als
    # ein Stich, bekommt keinen eigenen Pflicht-Einstich
    soft_ok = ("corner",) if g.hard else ("corner", "smallturn", "circle", "bend")
    angp = ang
    if g.stitch_px > 0:
        kp = int(round(p.pin_chord_rel * g.stitch_px / h))
        if kp > k:
            angp = _turn_profile(U, kp, closed)
    for i in cand:
        if taken[i]:
            continue
        why = try_corner(i)
        # festhalten: Wenden und starke Knicke, die der Eckentest nicht
        # erklaert - bei geglaetteten Vorlagen nicht aber Zacken, deren
        # Schenkel kaum abknicken ("smallturn", Garntextur im Foto) oder die
        # ein Bogen erklaert (bei hartkantigen halten solche Festpunkte die
        # Treppenglaettung auf kleinen Ringen im Zaum)
        if why == "hairpin" or (why not in soft_ok and abs(ang[i]) >= pin_turn
                                and abs(angp[i]) >= pin_turn):
            pins.append(i)
            taken[seg(i - k, i + k)] = True
    return corners, pins


# --------------------------------------------------------------------------
# Glaetten und Geradelegen eines Stuecks (offen mit festen Enden, oder Ring)
# --------------------------------------------------------------------------

def _smooth_open(Q, sig):
    n = len(Q)
    if n < 3 or sig <= 0:
        return Q
    m = int(math.ceil(4 * sig))
    if n - 1 < m:
        sig = max(0.0, (n - 1) / 4.0)
        m = n - 1
        if sig < 0.3:
            return Q
    # an den Enden punktgespiegelt fortsetzen: die Enden bleiben liegen
    left = 2 * Q[0] - Q[1:m + 1][::-1]
    right = 2 * Q[-1] - Q[-m - 1:-1][::-1]
    Y = gaussian_filter1d(np.vstack([left, Q, right]), sig, axis=0, mode="nearest")[m:m + n]
    Y[0], Y[-1] = Q[0], Q[-1]
    return Y


def _smooth_closed(Q, sig):
    if len(Q) < 5 or sig <= 0:
        return Q
    Y = gaussian_filter1d(Q[:-1], sig, axis=0, mode="wrap")
    return np.vstack([Y, Y[:1]])


def _snap_runs(Q, h, g: LineGeom):
    """Maximale gerade Stuecke suchen (verdoppeln, dann halbieren) und exakt
    auf ihre Ausgleichsgerade legen."""
    p, f_tol = g.prm, g.f_tol
    n = len(Q)
    # s_big bleibt bei geglaetteten Vorlagen in Arbeitspixeln: ab dieser
    # Woelbung ist es eine Kurve, egal wie gross die Vorlage war.
    # Hartkantig: eine einzelne Treppenstufe im Fenster hat ebenfalls eine
    # grosse "Woelbung", die aber keine Parabel erklaert - dort entscheidet
    # allein der Parabeltest, ueber laengere Fenster (mehr Stufen je Fenster).
    eps, s_max, s_big = p.eps_line * f_tol, p.s_max * f_tol, p.s_big
    L_min = p.L_min * f_tol
    if g.hard:
        s_big = math.inf
        L_min *= p.hard_lmin
    minpts = int(math.ceil(L_min / h)) + 1
    if n < minpts:
        return Q
    out = Q.copy()
    # Ausgleichsgerade jedes Fensters [i, j] aus Praefixsummen (relativ zu
    # Q[0], damit die Summen klein und genau bleiben) - der Test laeuft je
    # Linie hunderte Male auf ueberlappenden Fenstern.
    x, y = Q[:, 0] - Q[0, 0], Q[:, 1] - Q[0, 1]
    S = np.zeros((5, n + 1))
    np.cumsum(np.stack([x, y, x * x, y * y, x * y]), axis=1, out=S[:, 1:])

    def line(i, j):
        m = j - i + 1
        sx, sy, sxx, syy, sxy = (S[:, j + 1] - S[:, i]).tolist()
        mx, my = sx / m, sy / m
        th = 0.5 * math.atan2(2.0 * (sxy - sx * my), (sxx - sx * mx) - (syy - sy * my))
        return mx, my, math.cos(th), math.sin(th)

    def ok(i, j):
        """Ist Q[i..j] ein gerades Stueck?"""
        mx, my, cu, su = line(i, j)
        X0, X1 = x[i:j + 1] - mx, y[i:j + 1] - my
        r = X1 * cu - X0 * su                    # Abstand zur Geraden
        if np.abs(r).max() > eps:
            return False
        coef, xn = _sagitta(X0 * cu + X1 * su, r)
        if coef is None:
            return False
        sag = abs(coef[2])
        if sag > s_max:
            if sag > s_big:
                return False                      # eindeutig eine Kurve
            # dazwischen: Kurve nur, wenn die Parabel die Abweichung erklaert
            # (eine Pixeltreppe oder ein Wackeln erklaert sie nicht)
            rq = r - (coef[0] + coef[1] * xn + coef[2] * xn * xn)
            if math.sqrt(float(rq @ rq)) < p.quad_explain * math.sqrt(float(r @ r)):
                return False
        return True

    i = 0
    while i <= n - minpts:
        if not ok(i, i + minpts - 1):
            i += max(1, minpts // 4)
            continue
        good, step, bad = i + minpts - 1, minpts, None
        while True:
            j = good + step
            if j >= n:
                j = n - 1
                if j != good:
                    if ok(i, j):
                        good = j
                    else:
                        bad = j
                break
            if ok(i, j):
                good = j
                step *= 2
            else:
                bad = j
                break
        if bad is not None:
            lo, hi = good, bad
            while hi - lo > 1:
                mid = (lo + hi) // 2
                if ok(i, mid):
                    lo = mid
                else:
                    hi = mid
            good = lo
        mx, my, cu, su = line(i, good)
        t = (x[i:good + 1] - mx) * cu + (y[i:good + 1] - my) * su
        out[i:good + 1, 0] = Q[0, 0] + mx + t * cu
        out[i:good + 1, 1] = Q[0, 1] + my + t * su
        if good >= n - 1:
            break
        i = good
    out[0], out[-1] = Q[0], Q[-1]
    return out


def _adaptive_smooth(Q, hh, g: LineGeom, closed):
    """Glaettung entlang der Linie, deren Breite dem oertlichen Kruemmungs-
    radius r folgt: sigma = sqrt(2 * shrink_max * r) - eine Kurve schrumpft
    so um hoechstens shrink_max (Gauss-Schrumpf = sigma^2 / 2r). Gerade und
    sanft gebogene Stellen bekommen die volle Glaettung, enge Schriftboegen
    nur wenig."""
    p, f_tol = g.prm, g.f_tol
    # hartkantig: lange flache Treppen (fast waagrechte Linien) brauchen eine
    # breitere Glaettung; die Kruemmung dafuer ueber eine laengere Sehne
    # schaetzen, sonst halten die Stufen selbst sie klein
    fs = f_tol
    if g.hard:
        # ... aber nur auf langen Stuecken: ein kurzes Stueck (zwischen zwei
        # Ecken, kleiner Ring) wuerde sie zur Sehne hin plattdruecken
        L = hh * (len(Q) - 1)
        fs = f_tol * min(p.hard_smooth, max(1.0, L / (p.hard_smooth_len * f_tol)))
    smax = p.sigma_s * fs
    smin = min(p.sigma_min, smax)
    sm = _smooth_closed if closed else _smooth_open
    if len(Q) < 5 or smax <= 0:
        return Q
    pre = sm(Q, p.curv_presmooth * fs / hh)
    k = max(1, int(round(p.curv_chord * fs / hh)))
    turn = np.radians(np.abs(_turn_profile(pre, k, closed)))
    if not closed and len(turn) > 2 * k:
        turn[:k] = turn[k]                        # am Rand ist das Profil 0: naechsten Wert nehmen
        turn[len(turn) - k:] = turn[len(turn) - k - 1]
    r = (k * hh) / np.maximum(turn, 1e-6)
    sig = np.clip(np.sqrt(2.0 * p.shrink_max * r), smin, smax)
    # fuenf feste Glaettungsstufen rechnen und je Punkt dazwischen mischen
    levels = np.unique(np.r_[np.geomspace(smin, smax, 5) if smax > smin else [smax]])
    Ys = np.stack([sm(Q, lv / hh) for lv in levels])
    if len(levels) == 1:
        return Ys[0]
    pos = np.interp(sig, levels, np.arange(len(levels)))
    lo = np.floor(pos).astype(int)
    hi = np.minimum(lo + 1, len(levels) - 1)
    w = (pos - lo)[:, None]
    idx = np.arange(len(Q))
    out = Ys[lo, idx] * (1 - w) + Ys[hi, idx] * w
    if closed:
        out[-1] = out[0]
    else:
        out[0], out[-1] = Q[0], Q[-1]
    return out


def _process_piece(Q, h, g: LineGeom, closed=False):
    """Ein Stueck zwischen zwei Ecken (oder ein ganzer Ring ohne Ecke):
    glaetten, dann gerade Abschnitte geradelegen."""
    if closed:
        L = _arc(Q)[-1]
        hh = L / max(8, int(round(L / h)))
        Q = _adaptive_smooth(_resample(Q, hh, closed=True), hh, g, True)
        # Ring an der staerksten Kruemmung aufschneiden, damit kein gerades
        # Stueck an der Nahtstelle zerteilt wird
        a = np.abs(_turn_profile(Q, max(1, int(round(g.prm.turn_chord / h))), True))
        B = np.roll(Q[:-1], -int(np.argmax(a[:-1])), axis=0)
        return _snap_runs(np.vstack([B, B[:1]]), hh, g)
    Q = _resample(Q, h)
    if len(Q) < 3:
        return Q
    hh = _arc(Q)[-1] / max(1, len(Q) - 1)
    return _snap_runs(_adaptive_smooth(Q, hh, g, False), hh, g)


def straighten(xy, closed, g: LineGeom, extra_round=0.0, kind="edge"):
    """Subpixel-Linie (px) -> (dichte, geglaettete Linie, Pflichtpunkt-Indizes, geschlossen).

    kind: "edge" (Umriss) oder "center" (Mittellinie) - bestimmt, welcher
    Graubild-Beleg fuer eine Ecke verlangt wird. extra_round: wie stark das
    Bild eine echte Ecke ohnehin rundet (Weichzeichnung bzw. halbe Strichbreite)."""
    h = g.prm.h
    xy = _dedup(np.asarray(xy, float))
    if len(xy) < 2:
        return xy, [], closed
    U = _resample(xy, h, closed=closed)
    if len(U) < 4:
        return U, [0, len(U) - 1], closed
    corners, pins = _find_corners(U, closed, h, g, extra_round, kind)
    m = len(U) - 1 if closed else len(U)
    bps = {i: (X, lo, hi) for (i, X, lo, hi) in corners}   # Trennstellen: Ersatzpunkt + ersetzter Bereich
    for i in pins:
        bps.setdefault(i, (U[i].copy(), i, i))
    if not bps:
        Q = _process_piece(U, h, g, closed=closed)
        return Q, [0, len(Q) - 1], closed
    keys = sorted(bps)
    pieces = []
    if closed:
        for a_i, b_i in zip(keys, keys[1:] + [keys[0] + m]):
            Xa, _loa, hia = bps[a_i]
            Xb, lob, _hib = bps[b_i % m]
            if b_i >= m:
                lob += m
            idx = np.arange(hia + 1, lob) % m
            pieces.append(np.vstack([Xa[None, :], U[idx], Xb[None, :]]) if len(idx) else np.vstack([Xa, Xb]))
    else:
        prev_pt, prev_hi = U[0], 0
        for a_i in keys:
            Xa, loa, hia = bps[a_i]
            idx = np.arange(prev_hi + 1, max(loa, prev_hi + 1))
            pieces.append(np.vstack([prev_pt[None, :], U[idx], Xa[None, :]]))
            prev_pt, prev_hi = Xa, hia
        pieces.append(np.vstack([prev_pt[None, :], U[np.arange(prev_hi + 1, m - 1)], U[-1][None, :]]))
    out, anchors = [], []
    for pc in pieces:
        pc = _dedup(pc)
        if len(pc) < 2:
            continue
        Q = _process_piece(pc, h, g)
        # Pflichtpunkt ist der Anfang des Stuecks (die Ecke) - beim zweiten und
        # jedem weiteren Stueck ist das der schon uebernommene letzte Punkt
        anchors.append(len(out) - 1 if out else 0)
        if out:
            Q = Q[1:]
        out.extend(Q.tolist())
    if len(out) < 2:                              # entartet (Mini-Ring): Rohlinie behalten
        return U, [0, len(U) - 1], closed
    anchors.append(len(out) - 1)
    return np.asarray(out, float), sorted(set(anchors)), closed


def px_to_mm(D, shape, mm_per_px):
    """Wie png_import._to_mm, fuer ganze Arrays (Bildzeile 0 = oben = groesstes y)."""
    return np.column_stack([D[:, 0] * mm_per_px, (shape[0] - 1 - D[:, 1]) * mm_per_px])


# --------------------------------------------------------------------------
# Einstiche setzen
# --------------------------------------------------------------------------

def _turn_anchors(D_mm, closed, prm, stitch_mm=None, fixed=()):
    """Scharfe Wendungen der fertigen mm-Linie, die einen Einstich bekommen.
    Wendungen naeher als eine halbe Stichlaenge an einem Pflichtpunkt oder
    einer staerkeren Wendung entfallen: eine Folge kleiner Buckel (Garntextur
    im Foto, Pixelrest) bekommt nicht an jedem Buckel einen Einstich."""
    if len(D_mm) < 5:
        return []
    s = _arc(D_mm)
    L = s[-1]
    if L <= 0:
        return []
    hh = L / (len(D_mm) - 1)                      # die Linie ist (fast) gleichmaessig
    chord = prm.anchor_chord_mm
    if stitch_mm:
        chord = max(chord, prm.anchor_chord_stitch * stitch_mm)
    k = max(1, int(round(chord / max(hh, 1e-9))))
    ang = _turn_profile(D_mm, k, closed)
    idx = _local_max(ang, k, closed, prm.anchor_turn)
    if not stitch_mm or not idx:
        return idx
    gap = prm.anchor_chord_rel * stitch_mm

    def dist(a, b):
        d = abs(s[a] - s[b])
        return min(d, L - d) if closed else d
    keep = [int(a) for a in fixed if 0 <= a < len(D_mm)]
    if not closed:
        keep += [0, len(D_mm) - 1]
    out = []
    for i in sorted(idx, key=lambda q: -abs(ang[q])):
        if all(dist(i, a) >= gap for a in keep):
            keep.append(i)
            out.append(i)
    # ... und nur, wenn beide Schenkel bis zum naechsten Pflichtpunkt
    # mindestens eine Stichlaenge haben: sonst ist es eine Zackenfolge oder
    # ein kurzer Umweg (Kreuzungsstueck im Eulerweg), keine Ecke
    # (ein Pfadende zaehlt dabei nicht: eine Ecke gleich am Anfang eines
    # Zugs, etwa wo der Eulerweg in ein Dreieck einsteigt, bleibt eine Ecke)
    arm = prm.anchor_arm_rel * stitch_mm
    ends = set() if closed else {0, len(D_mm) - 1}
    res = []
    for i in out:
        others = [a for a in keep if a != i and a not in ends]
        if closed:
            fw = [((s[a] - s[i]) % L) for a in others]
            bw = [((s[i] - s[a]) % L) for a in others]
            nb, nf = min(bw, default=L), min(fw, default=L)
        else:
            nb = min((s[i] - s[a] for a in others if s[a] < s[i]), default=L)
            nf = min((s[a] - s[i] for a in others if s[a] > s[i]), default=L)
        # Die Spitze einer kleinen Schlaufe (Scheinwerfer, Schleife in der
        # Schrift) hat auf einer Seite nur einen kurzen Schenkel, ist aber
        # eindeutig eine Spitze: eine scharfe Wendung darf einen halb so
        # langen Schenkel haben, wenn der andere volle Laenge hat und in
        # einer Stichlaenge Umkreis hoechstens eine weitere Wendung liegt.
        # Eine Zackenfolge hat dort viele - sie bleibt ohne Einstiche.
        a_min = arm
        if abs(ang[i]) >= prm.anchor_arm_sharp and max(nb, nf) >= arm:
            if sum(1 for q in idx if q != i and dist(q, i) < arm) <= 1:
                a_min = arm * prm.anchor_arm_sharp_rel
        if min(nb, nf) >= a_min:
            res.append(i)
    return sorted(res)


def _drop_short(out, is_anc, stitch_mm, lim):
    """Sicherheitsnetz: ein Einstich naeher als lim am vorigen (nur moeglich,
    wo der Weg umkehrt, z.B. an einem Aststummel) faellt weg - der, der kein
    Pflichtpunkt ist, und nur wenn der Stich dadurch <= 1,05 x Stichlaenge bleibt."""
    if len(out) < 3:
        return out
    res, fl = [out[0]], [True]
    n = len(out)
    for i in range(1, n):
        q = out[i]
        if math.dist(res[-1], q) >= lim:
            res.append(q)
            fl.append(is_anc[i])
            continue
        if not is_anc[i] and i != n - 1 and math.dist(res[-1], out[i + 1]) <= 1.05 * stitch_mm:
            continue                              # diesen Zwischenpunkt weglassen
        if len(res) >= 2 and not fl[-1] and math.dist(res[-2], q) <= 1.05 * stitch_mm:
            res[-1] = q                           # den vorigen Zwischenpunkt weglassen
            fl[-1] = is_anc[i]
            continue
        res.append(q)
        fl.append(is_anc[i])
    return res


def place_needles(D, anchors, closed, stitch_mm, prm: LineGeomParams = PARAMS):
    """Dichte mm-Linie -> Einstiche. Auf jeden Pflichtpunkt (Ecke, Festpunkt,
    scharfe Wendung, Pfadenden) kommt genau ein Einstich, dazwischen
    gleichmaessig verteilt, kein Stich laenger als stitch_mm."""
    D = np.asarray(D, float)
    if len(D) < 2:
        return [tuple(map(float, p)) for p in D]
    anchors = list(anchors) + _turn_anchors(D, closed, prm, stitch_mm, anchors)
    s = _arc(D)
    L = s[-1]
    if L <= 1e-9:
        return [tuple(map(float, D[0]))]
    n = len(D)

    def out_and_back():
        # Winzring (Fleck): einmal quer hin und zurueck; weg, wenn selbst das
        # ein Winzstich waere
        d = np.hypot(*(D - D[0]).T)
        j = int(np.argmax(d))
        if d[j] < prm.min_stitch_mm:
            return []
        k = max(1, int(math.ceil(d[j] / stitch_mm - 1e-9)))
        there = [tuple(map(float, D[0] + (D[j] - D[0]) * t)) for t in np.arange(k + 1) / k]
        return there + there[-2::-1]

    if closed and L < 4.0 * prm.min_stitch_mm:
        return out_and_back()
    anc = sorted(set(int(a) for a in anchors if 0 < a < n - 1))
    if closed and anc:
        # Der Einstieg kommt aus der Reihenfolge-Optimierung und bleibt. Liegt
        # eine Ecke naeher als min_piece daneben, genau auf der Ecke beginnen
        # (Einstieg rueckt < min_piece, statt die Ecke zu verlieren).
        near = [a for a in anc if min(s[a], L - s[a]) < prm.min_piece_mm]
        if near:
            j = min(near, key=lambda a: min(s[a], L - s[a]))
            B = np.roll(D[:-1], -j, axis=0)
            D = np.vstack([B, B[:1]])
            anc = [a for a in sorted(((a - j) % (n - 1)) for a in anc if a != j) if 0 < a < n - 1]
            s = _arc(D)
    anc = sorted(set(anc) | {0, n - 1})
    # zu dicht liegende Pflichtpunkte vereinen (Pfadenden bleiben)
    changed = True
    while changed and len(anc) > 2:
        changed = False
        for q in range(len(anc) - 1):
            a, b = anc[q], anc[q + 1]
            if min(s[b] - s[a], float(np.hypot(*(D[b] - D[a])))) < prm.min_piece_mm:
                if a in (0, n - 1) and b in (0, n - 1):
                    continue
                anc.remove(b if a in (0, n - 1) else (a if b in (0, n - 1) else b))
                changed = True
                break
    # Pflichtpunkte, deren beide Nachbar-Stuecke kuerzer als eine halbe
    # Stichlaenge sind, gehoeren zu einer Zackenfolge unterhalb der
    # Stichaufloesung (Garntextur, Pixelrest): nicht jeden einzeln treffen
    lim = prm.anchor_geo_rel * stitch_mm
    if len(anc) > 3 and lim > 0:
        gaps = np.diff([s[a] for a in anc])
        keep = [anc[0]] + [a for q, a in enumerate(anc[1:-1], start=1)
                           if max(gaps[q - 1], gaps[q]) >= lim] + [anc[-1]]
        anc = keep
    out = [tuple(map(float, D[anc[0]]))]
    is_anc = [True]
    kmin = 3 if closed and len(anc) == 2 else 1   # ein Ring braucht mindestens 3 Stiche
    for a, b in zip(anc, anc[1:]):
        Lab = s[b] - s[a]
        if Lab <= 1e-9:
            continue
        k = max(kmin, int(math.ceil(Lab / stitch_mm - 1e-9)))
        ts = s[a] + Lab * np.arange(1, k) / k
        xs = np.interp(ts, s[a:b + 1], D[a:b + 1, 0])
        ys = np.interp(ts, s[a:b + 1], D[a:b + 1, 1])
        out.extend(zip(xs.tolist(), ys.tolist()))
        is_anc.extend([False] * len(ts))
        out.append(tuple(map(float, D[b])))
        is_anc.append(True)
    res = _drop_short(out, is_anc, stitch_mm, prm.min_stitch_mm)
    if closed and len(set(res)) < 3:
        return out_and_back()
    return res


# --------------------------------------------------------------------------
# Mittellinien: Skelettketten auf die Strichmitte legen
# --------------------------------------------------------------------------

def _refine_chain(xy, closed, g: LineGeom, edt):
    """Jeden Skelettpunkt in die Mitte zwischen die beiden Subpixel-Kanten
    entlang der oertlichen Normalen schieben. Unsichere Punkte (Kreuzungen,
    Enden) bleiben, wo sie sind."""
    n = len(xy)
    if n < 3:
        return xy
    k = 3
    if closed:
        P = xy[:-1] if np.allclose(xy[0], xy[-1]) and n > 3 else xy
        T = np.roll(P, -k, axis=0) - np.roll(P, k, axis=0)
    else:
        P = xy
        T = xy[np.clip(np.arange(n) + k, 0, n - 1)] - xy[np.clip(np.arange(n) - k, 0, n - 1)]
    Tn = np.hypot(T[:, 0], T[:, 1])
    Tn[Tn < 1e-9] = 1.0
    T = T / Tn[:, None]
    N = np.column_stack([-T[:, 1], T[:, 0]])
    hw = edt[np.clip(np.rint(P[:, 1]).astype(int), 0, edt.shape[0] - 1),
             np.clip(np.rint(P[:, 0]).astype(int), 0, edt.shape[1] - 1)]
    # quer zur Linie abtasten und beidseits den Nulldurchgang suchen
    R = float(min(14.0, max(3.0, 2.0 * np.percentile(hw, 90) + 2.0)))
    ts = np.arange(-R, R + 0.0625, 0.125)
    X = P[:, 0][:, None] + N[:, 0][:, None] * ts[None, :]
    Y = P[:, 1][:, None] + N[:, 1][:, None] * ts[None, :]
    vals = map_coordinates(g.field, [Y.ravel() + g.pad, X.ravel() + g.pad], order=1,
                           mode="nearest").reshape(X.shape)
    c0 = len(ts) // 2
    pos = vals > 0
    ar = np.arange(len(P))
    right = ~pos[:, c0:]                          # erste Nicht-Tinte zur +Seite ...
    left = ~pos[:, :c0 + 1][:, ::-1]              # ... und zur -Seite
    jp = np.clip(c0 + np.argmax(right, axis=1), 1, len(ts) - 1)
    jm = np.clip(c0 - np.argmax(left, axis=1), 0, len(ts) - 2)
    a, b = vals[ar, jp - 1], vals[ar, jp]
    tp = ts[jp - 1] + (ts[jp] - ts[jp - 1]) * a / np.where(a - b == 0, 1e-9, a - b)
    a, b = vals[ar, jm + 1], vals[ar, jm]
    tm = ts[jm + 1] + (ts[jm] - ts[jm + 1]) * a / np.where(a - b == 0, 1e-9, a - b)
    mid = 0.5 * (tp + tm)
    valid = (pos[:, c0] & right.any(1) & left.any(1) & (tp - tm <= 2.0 * hw + 2.5)
             & (np.abs(mid) <= g.prm.center_max_shift))
    # nur trauen, wenn auch die Nachbarn gueltig sind (Kreuzungsbereiche)
    if valid.any():
        valid &= gaussian_filter1d(valid.astype(float), 1.0, mode="wrap" if closed else "nearest") > 0.75
    out = P + N * np.where(valid, mid, 0.0)[:, None]
    if not closed:
        out[0], out[-1] = xy[0], xy[-1]          # Enden bleiben (Kreuzungen / Eulerknoten)
        return out
    return np.vstack([out, out[:1]])


def chain_to_dense(path_rc, g: LineGeom, edt, allow_close=True):
    """Skelettkette (Zeile, Spalte) -> (dichte Mittellinie px, Pflichtpunkte, geschlossen)."""
    xy = np.array([(c, r) for r, c in path_rc], float)
    closed = False
    if len(xy) > 3 and np.allclose(xy[0], xy[-1]):
        closed = True
    elif allow_close and len(xy) > 8 and np.max(np.abs(xy[0] - xy[-1])) <= 1.0:
        xy = np.vstack([xy, xy[:1]])              # als offene Kette verfolgter Ring: schliessen
        closed = True
    ref = _refine_chain(xy, closed, g, edt)
    hw = float(np.median(edt[np.clip(np.rint(xy[:, 1]).astype(int), 0, edt.shape[0] - 1),
                             np.clip(np.rint(xy[:, 0]).astype(int), 0, edt.shape[1] - 1)]))
    D, anc, closed = straighten(ref, closed, g, extra_round=hw, kind="center")
    if not closed and len(D) >= 2:
        D[0], D[-1] = xy[0], xy[-1]               # Enden auf dem Skelett: Kreuzungen treffen sich weiter
    return D, anc, closed


# --------------------------------------------------------------------------
# One-Line: Eulerweg auf den Rohketten, genaeht auf den geglaetteten Linien
# --------------------------------------------------------------------------

def _nearest_on_polyline(D, e):
    A, B = D[:-1], D[1:]
    AB = B - A
    L2 = np.einsum("ij,ij->i", AB, AB)
    t = np.clip(np.einsum("ij,ij->i", e - A, AB) / np.maximum(L2, 1e-12), 0.0, 1.0)
    Q = A + AB * t[:, None]
    d = np.hypot(Q[:, 0] - e[0], Q[:, 1] - e[1])
    k = int(np.argmin(d))
    return Q[k], float(d[k])


def snap_junction_ends(chains, dense, knoten, prm: LineGeomParams = PARAMS):
    """Endet ein Ast an einer Kreuzung, durch die ein anderer hindurchlaeuft
    (T-Stoss), wird sein Ende auf dessen geglaettete Mittellinie gelegt -
    auslaufend ueber t_taper px, damit kein Haken entsteht.
    chains: [(Pixelkette, geschlossen)], dense: die geglaetteten Linien (px, wird veraendert)."""
    through = defaultdict(set)
    for j, (z, _c) in enumerate(chains):
        for px in z[1:-1]:
            kid = knoten.get(px)
            if kid is not None:
                through[kid].add(j)
    for i, (z, closed) in enumerate(chains):
        if closed:
            continue
        D = dense[i]
        for end in (0, -1):
            kid = knoten.get(z[end])
            cands = [j for j in through.get(kid, ()) if j != i] if kid is not None else []
            if not cands:
                continue
            e = D[end].copy()
            best, bd = None, 1e9
            for j in cands:
                q, d = _nearest_on_polyline(dense[j], e)
                if d < bd:
                    best, bd = q, d
            if best is None or bd > prm.t_radius or bd < 1e-9:
                continue
            w = np.clip(1.0 - _arc(D if end == 0 else D[::-1]) / prm.t_taper, 0.0, 1.0)[:, None]
            D[:] = D + (best - e) * (w if end == 0 else w[::-1])
            D[end] = best


def map_walk_to_smooth(runs, raw_paths, dense_mm):
    """Der Eulerweg ist eine Folge roher Pixelpunkte (mm). Jeder Schritt
    zwischen zwei benachbarten Punkten DERSELBEN Kette wird durch die
    geglaettete Linie dieser Kette ueber denselben (relativen) Bogenlaengen-
    abschnitt ersetzt; alle uebrigen Schritte (Knotenluecken, eingefuegte
    Zwischenpunkte) bleiben gerade Verbindungen zwischen den abgebildeten
    Punkten. runs: die zusammenhaengenden Zuege des Wegs (mm-Punkte)."""
    where = defaultdict(list)
    s_raw, s_sm, XY = [], [], []
    for k, p in enumerate(raw_paths):
        for i, q in enumerate(p):
            where[q].append((k, i))
        sr = _arc(np.asarray(p, float))
        s_raw.append((sr / max(sr[-1], 1e-12)).tolist())
        s_sm.append(_arc(dense_mm[k]).tolist())
        XY.append(dense_mm[k].tolist())

    def pos(k, i):
        # Punkt auf der geglaetteten Kette k an der relativen Position von Rohpunkt i
        ss, D = s_sm[k], XY[k]
        t = s_raw[k][i] * ss[-1]
        j = min(max(bisect.bisect_left(ss, t), 1), len(ss) - 1)
        a, b = ss[j - 1], ss[j]
        u = 0.0 if b <= a else min(1.0, max(0.0, (t - a) / (b - a)))
        (x0, y0), (x1, y1) = D[j - 1], D[j]
        return (x0 + u * (x1 - x0), y0 + u * (y1 - y0)), t

    def mapped(q):
        w = where.get(q)
        return pos(*w[0])[0] if w else q

    out = []
    for run in runs:
        res = [mapped(run[0])]
        for p, q in zip(run, run[1:]):
            step = next(((k, i, j) for (k, i) in where.get(p, ()) for (k2, j) in where.get(q, ())
                         if k2 == k and abs(i - j) == 1), None)
            if step is None:
                res.append(mapped(q))
                continue
            k, i, j = step
            ta = pos(k, i)[1]
            pb, tb = pos(k, j)
            ss, D = s_sm[k], XY[k]
            # nur den Abschnitt zwischen den beiden Punkten anfassen (Bisektion,
            # nicht die ganze Kette - sonst quadratische Laufzeit bei langen Linien)
            if tb > ta:
                inner = range(bisect.bisect_right(ss, ta + 1e-9), bisect.bisect_left(ss, tb - 1e-9))
            else:
                inner = range(bisect.bisect_left(ss, ta - 1e-9) - 1, bisect.bisect_right(ss, tb + 1e-9) - 1, -1)
            res.extend(tuple(D[m]) for m in inner)
            res.append(pb)
        clean = [res[0]]
        for q in res[1:]:
            if math.dist(q, clean[-1]) > 1e-9:
                clean.append(q)
        out.append(clean)
    return out
