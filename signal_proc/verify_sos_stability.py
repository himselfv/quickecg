"""Why the band-pass reference must use output="sos" and not (b, a).

Standalone, re-runnable evidence for the finding recorded in
`app/src/test/CLAUDE.md`: for a band-pass of order N, scipy's default
transfer-function form has a degree-2N denominator, and the roundoff in
expanding that polynomial pushes poles *outside* the unit circle from order 6
up.  scipy's own ba-form filter is then unstable and diverges on real data,
while the sos form is fine at every order.

This was the actual cause of the "orders 6 and 8 go out of whack" mismatch
against the Kotlin/iirj implementation — iirj is a biquad cascade, i.e. the sos
equivalent, and agrees with `sosfilt` to ~1e-9 at every order.

    python signal_proc/verify_sos_stability.py
"""

from __future__ import annotations

import json
import pathlib

import numpy as np
from scipy import signal

LOW_HZ, HIGH_HZ = 0.5, 40.0

project_root = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(project_root))
from signal_proc.utils import Session, load_session_by_id, save_session_json

def reverse_filter_reverse(apply, x):
    """Zero-phase filtering without padding, so ba and sos are directly comparable."""
    y = apply(x)
    return apply(y[::-1])[::-1]


def main() -> None:
    session = load_session_by_id(1)
    x = np.array(session.samples_a, dtype=float)
    nyq = session.sample_rate / 2.0
    wn = [LOW_HZ / nyq, HIGH_HZ / nyq]

    print(f"{SESSION.name}: {len(x)} samples @ {session.sample_rate} Hz, "
          f"band {LOW_HZ}-{HIGH_HZ} Hz\n")
    print(f"{'design':>10} {'max |pole| (ba)':>16} {'ba vs sos, max abs diff':>26}")

    for algo in ("butter", "cheby1"):
        for order in (2, 4, 6, 8):
            if algo == "butter":
                b, a = signal.butter(order, wn, btype="band")
                sos = signal.butter(order, wn, btype="band", output="sos")
            else:
                b, a = signal.cheby1(order, 0.5, wn, btype="band")
                sos = signal.cheby1(order, 0.5, wn, btype="band", output="sos")

            max_pole = np.abs(signal.tf2zpk(b, a)[1]).max()
            with np.errstate(over="ignore", invalid="ignore"):
                y_ba = reverse_filter_reverse(lambda v: signal.lfilter(b, a, v), x)
            y_sos = reverse_filter_reverse(lambda v: signal.sosfilt(sos, v), x)
            diff = np.abs(y_ba - y_sos).max()

            flag = "  <-- UNSTABLE, poles outside unit circle" if max_pole > 1.0 else ""
            print(f"{algo}{order:<6} {max_pole:16.6f} {diff:26.4g}{flag}")
        print()


if __name__ == "__main__":
    main()
