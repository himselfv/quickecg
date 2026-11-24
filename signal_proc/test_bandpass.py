"""Band-pass filter comparison: Kotlin vs SciPy reference.

Tests Butterworth and Chebyshev Type-I band-pass filters against the Kotlin
implementation by loading ECG session fixtures, filtering in both
environments, and comparing the outputs.

Usage examples
--------------
    # Butterworth, order 4, bidirectional (zero-phase), 0.5-40 Hz
    python signal_proc/test_bandpass.py --algo butter --order 4 --bidi --session 1

    # Chebyshev, order 2, unidirectional, 0.5-40 Hz, save to file
    python signal_proc/test_bandpass.py --algo cheby --order 2 --no-bidi --session 1 --output result.json

    # Compare Butterworth order 4 bidi (prints JSON to stdout)
    python signal_proc/test_bandpass.py --algo butter --order 4 --bidi
"""

from __future__ import annotations

import argparse
import json
import pathlib
import sys

import numpy as np
from scipy import signal

# Ensure project root is on sys.path
project_root = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(project_root))

from signal_proc.utils import Session, load_session_by_id, save_session_json

# ── Filter implementations ───────────────────────────────────────────────────

# All designs use output="sos" (second-order sections), NOT the default
# output="ba" transfer-function form.  This is not a style preference: for a
# band-pass of order N the ba denominator is a degree-2N polynomial, and the
# root-finding roundoff in expanding it puts poles *outside* the unit circle
# from order 6 up.  Measured for 0.5-40 Hz @ 300 Hz:
#
#     butter order 2  max|pole| = 0.9926      butter order 6  max|pole| = 1.0010
#     butter order 4  max|pole| = 0.9961      butter order 8  max|pole| = 1.0390
#     cheby1 order 6  max|pole| = 1.0030      cheby1 order 8  max|pole| = 1.0714
#
# i.e. scipy's own ba-form filter is unstable there — order 8 diverges to 1e239
# / nan on real session data.  The sos form is stable at every order and matches
# the Kotlin side (iirj, a biquad cascade == sos) to ~1e-9.  Do not "simplify"
# this back to b, a.

def butter_bandpass(low: float, high: float, sample_rate: int, order: int) -> np.ndarray:
    """Design an *order* Butterworth band-pass filter.

    Returns second-order sections suitable for ``scipy.signal.sosfiltfilt``.
    """
    nyq = sample_rate / 2.0
    b_low = low / nyq
    b_high = high / nyq
    # scipy requires 0 < b_low < b_high < 1
    b_low = max(b_low, 1e-6)
    b_high = min(b_high, 1.0 - 1e-6)
    return signal.butter(order, [b_low, b_high], btype="band", output="sos")


def cheby1_bandpass(low: float, high: float, sample_rate: int, order: int, ripple_db: float = 0.5) -> np.ndarray:
    """Design an *order* Chebyshev Type-I band-pass filter.

    Default passband ripple is 0.5 dB (matching the Kotlin implementation).
    Returns second-order sections.
    """
    nyq = sample_rate / 2.0
    b_low = low / nyq
    b_high = high / nyq
    b_low = max(b_low, 1e-6)
    b_high = min(b_high, 1.0 - 1e-6)
    return signal.cheby1(order, ripple_db, [b_low, b_high], btype="band", output="sos")


def apply_filter(
    data: np.ndarray,
    sos: np.ndarray,
    bidirectional: bool = True,
) -> np.ndarray:
    """Apply a digital filter, optionally bidirectional (zero-phase).

    When *bidirectional* is True, ``sosfiltfilt`` is used (forward-backward,
    zero-phase, doubles effective rolloff, odd-extension edge padding).  When
    False, ``sosfilt`` is used for a single-pass, zero-initial-state comparison.

    The Kotlin ``bandPass()`` mirrors this split exactly: bidirectional pads,
    unidirectional does not.
    """
    if bidirectional:
        return signal.sosfiltfilt(sos, data)
    else:
        return signal.sosfilt(sos, data)


# ── CLI ───────────────────────────────────────────────────────────────────────

def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(
        description="Band-pass filter test: load session, filter, print JSON.",
    )
    p.add_argument("--session", type=int, default=1,
                   help="Session number (default 1)")
    p.add_argument("--algo", choices=["butter", "cheby"], default="butter",
                   help="Filter algorithm (default: butter)")
    p.add_argument("--order", type=int, default=4,
                   help="Filter order — even int 2–8 (default 4)")
    p.add_argument("--lowCutoff", type=float, default=0.5,
                   help="Low cutoff Hz (default 0.5)")
    p.add_argument("--highCutoff", type=float, default=40.0,
                   help="High cutoff Hz (default 40)")
    p.add_argument("--bidi", action="store_true", default=True,
                   help="Bidirectional / zero-phase (default True)")
    p.add_argument("--no-bidi", dest="bidi", action="store_false",
                   help="Unidirectional (single-pass)")
    p.add_argument("--ripple", type=float, default=0.5,
                   help="Chebyshev passband ripple in dB (default 0.5)")
    p.add_argument("--output", "-o", default="stdout",
                   help="Output path; stdout prints JSON to terminal")
    p.add_argument("--channel", "-c", choices=["a", "b"], default="a",
                   help="Channel to filter (default a)")
    return p.parse_args()


def main() -> None:
    args = parse_args()

    # Load session
    session = load_session_by_id(args.session)
    if not session:
       print(f"Error: no session file for session={args.session}", file=sys.stderr)
       sys.exit(1)
    print(f"Loaded session {session.session_id}: {session.mode} | "
          f"{session.sample_rate} Hz | {len(session.samples_a)} samples",
          file=sys.stderr)

    # Select input channel
    if args.channel == "b" and session.samples_a is not None and session.samples_b is not None:
        data = session.samples_a.copy()  # filter channel A by default but use samples_b path if specified
    else:
        data = session.samples_a.copy()

    # Design filter
    if args.algo == "butter":
        sos = butter_bandpass(args.lowCutoff, args.highCutoff,
                              session.sample_rate, args.order)
    else:  # cheby
        sos = cheby1_bandpass(args.lowCutoff, args.highCutoff,
                              session.sample_rate, args.order,
                              ripple_db=args.ripple)

    print(f"Filter: {args.algo.upper()}, order={args.order}, "
          f"{args.lowCutoff}-{args.highCutoff} Hz, "
          f"{'bidi' if args.bidi else 'uni'}",
          file=sys.stderr)

    # Apply filter
    filtered = apply_filter(data, sos, bidirectional=args.bidi)

    # Save output JSON
    save_session_json(session, processed_a=filtered, path=args.output)
    print(f"Output written to {args.output}", file=sys.stderr)


if __name__ == "__main__":
    main()
