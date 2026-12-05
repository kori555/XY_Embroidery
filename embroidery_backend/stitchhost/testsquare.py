"""Kleines Testquadrat zur Kontrolle der Fadenspannung vor dem eigentlichen
Auftrag - wird in eine Ecke des Rahmens gelegt, damit es nicht mit dem
spaeteren Muster kollidiert."""
from __future__ import annotations

import math
from typing import Optional

from . import config
from .pattern import STITCH, Pattern, Stitch


def build(
    limit_x_steps: int,
    limit_y_steps: int,
    size_mm: float = 10.0,
    margin_mm: float = 6.0,
    density_mm: float = 0.4,
    steps_per_mm: Optional[float] = None,
    stitch_mm: float = 2.5,
) -> Pattern:
    steps_per_mm = steps_per_mm if steps_per_mm is not None else config.STEPS_PER_MM
    limit_x_mm = limit_x_steps / steps_per_mm
    limit_y_mm = limit_y_steps / steps_per_mm
    size_mm = min(size_mm, limit_x_mm - margin_mm, limit_y_mm - margin_mm)
    if size_mm <= 0:
        raise ValueError("Rahmen ist zu klein fuer ein Testquadrat mit diesem Rand")

    # untere linke Ecke, mit Sicherheitsrand zum Anschlag
    ox = -limit_x_mm + margin_mm
    oy = -limit_y_mm + margin_mm

    stitches: list[Stitch] = []
    rows = max(2, round(size_mm / density_mm))
    for i in range(rows + 1):
        y = oy + i * (size_mm / rows)
        x0, x1 = (ox, ox + size_mm) if i % 2 == 0 else (ox + size_mm, ox)
        # Jede Reihe in Stiche von hoechstens stitch_mm: ein 10-mm-Stich schafft
        # der Rahmen nicht zwischen zwei Nadeleinstichen (3,75 mm bei 600/min).
        n = max(1, math.ceil(size_mm / stitch_mm))
        for k in range(n + 1):
            stitches.append(Stitch(x0 + (x1 - x0) * k / n, y, STITCH))

    return Pattern(name="testquadrat", stitches=stitches)
