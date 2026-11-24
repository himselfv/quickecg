"""DWT denoising reference for the Kotlin cross-validation tests (DwtTest.kt).

The transform is PyWavelets' own; only the filter bank is adjusted so that the
coefficients land on the same sampling grid as JWave's (see `jwave_sym4`).
The thresholding mirrors `thresholdCoeffs` / `applyNeighBlockCached` in Dwt.kt.
"""
from __future__ import annotations
import argparse, json, math, pathlib, sys
import numpy as np
try:
    import pywt
    HAS_PYWT = True
except ImportError:
    HAS_PYWT = False

if not HAS_PYWT:
    print("Error: pywt (PyWavelets) not found. Run with project venv:", file=sys.stderr)
    print("  .venv/Scripts/python.exe", file=sys.stderr)
    sys.exit(1)

project_root = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(project_root))
from signal_proc.utils import Session, load_session_by_id, save_session_json

LEVELS = 5
SIGMA_MODES = ["global", "local", "local_carry"]


def jwave_sym4() -> pywt.Wavelet:
    """sym4 on JWave's sampling grid.

    JWave uses the very same sym4 filters as pywt (its high-pass is pywt's
    `dec_hi` negated), but it *correlates*: a[i] = sum_j h[j] x[2i + j], while
    pywt periodization *convolves* with an L/2 offset: a[i] = sum_m f[m] x[2i + L/2 - m].
    That is a different sampling phase at every level, so no sign flip or
    shift of the pywt output reproduces JWave. Feeding pywt the reversed
    filters zero-padded to L = 14 (offset 7) makes the two sums identical.
    """
    s = pywt.Wavelet("sym4")
    h = np.asarray(s.dec_lo)
    g = -np.asarray(s.dec_hi)
    z = np.zeros(6)
    dec_lo, dec_hi = np.r_[h[::-1], z], np.r_[g[::-1], z]
    return pywt.Wavelet("jwave_sym4", filter_bank=[dec_lo, dec_hi, dec_lo[::-1], dec_hi[::-1]])


def jwave_forward(padded: np.ndarray) -> list[np.ndarray]:
    """[C5, D5, D4, D3, D2, D1], identical to JWave forward(signal, 5) split into bands."""
    return pywt.wavedec(padded, jwave_sym4(), level=LEVELS, mode="periodization")


def jwave_reverse(coeffs: list[np.ndarray]) -> np.ndarray:
    return pywt.waverec(coeffs, jwave_sym4(), mode="periodization")


def pad_pow2(signal: np.ndarray, reflective: bool = False) -> np.ndarray:
    """Pad to the next power of 2 as Dwt.kt `padPow2` does: repeat the last
    sample, or mirror the signal back from its end when reflective."""
    n = len(signal)
    pad_len = 2 ** int(math.ceil(math.log2(n)))
    padded = np.full(pad_len, float(signal[-1]))
    padded[:n] = signal
    if reflective:
        padded[n:] = signal[n - 1 - np.arange(pad_len - n)]
    return padded


def estimate_noise_sigma(coeffs: np.ndarray) -> float:
    """MAD / 0.6745, using the upper median like Kotlin's sorted[len / 2]."""
    med = np.sort(coeffs)[len(coeffs) // 2]
    dev = np.sort(np.abs(coeffs - med))
    return float(dev[len(dev) // 2] / 0.6745)


def block_thresh(coeffs: np.ndarray, aggression: float, block_size: int,
                 neighbor_weight: float, sigma: float) -> np.ndarray:
    """BlockJS/NeighBlock James-Stein shrinkage for one detail band (Kotlin `thresholdCoeffs`)."""
    n = len(coeffs)
    blocks = n // block_size
    if n < 8 or aggression <= 0.0 or blocks == 0:
        return coeffs.copy()

    noise_power = aggression * sigma * sigma * block_size
    energies = np.array([np.sum(coeffs[b * block_size:(b + 1) * block_size] ** 2) for b in range(blocks)])

    # Coefficients past the last whole block pass through untouched
    result = coeffs.copy()
    for b in range(blocks):
        combined = energies[b]
        if neighbor_weight > 0.0:
            weighted_sum = weight_sum = 0.0
            variance = neighbor_weight * neighbor_weight
            reach = int(math.ceil(2 * neighbor_weight))
            for d in range(-reach, reach + 1):
                k = b + d
                if d == 0 or k < 0 or k >= blocks:
                    continue
                w = math.exp(-0.5 * d * d / variance)
                weighted_sum += energies[k] * w
                weight_sum += w
            neighbor_avg = weighted_sum / weight_sum if weight_sum > 0 else 0.0
            combined = (energies[b] + neighbor_weight * neighbor_avg) / (1.0 + neighbor_weight)
        gamma = max(0.0, 1.0 - noise_power / combined) if combined > 1e-30 else 0.0
        result[b * block_size:(b + 1) * block_size] *= gamma
    return result


def band_sigmas(details: dict[int, np.ndarray], body_len: int, mode: str) -> dict[int, float]:
    """Noise sigma per detail level (1 = finest).

    Only coefficients of the first `body_len` input samples are used: an
    edge-padded tail is flat and its ~0 coefficients would drag the MAD down.

    global:      sigma(D1) everywhere — classic BlockJS, assumes white noise.
    local:       every band from its own coefficients — follows coloured noise,
                 but treats any stationary in-band content as noise too.
    local_carry: D1-D3 local, D4-D5 reuse sigma(D3); the coarse bands hold most
                 of the ECG itself, so their own MAD measures signal, not noise.
    """
    local = {lv: estimate_noise_sigma(details[lv][: min(body_len >> lv, len(details[lv]))])
             for lv in details}
    if mode == "global":
        return {lv: local[1] for lv in details}
    if mode == "local":
        return local
    if mode == "local_carry":
        return {lv: local[min(lv, 3)] for lv in details}
    raise ValueError(f"unknown sigma mode {mode}")


DEFAULT_CFG = {
    "d1D2": {"aggression": 3.0, "block_size": 4, "neighbor_weight": 1.0},
    "d3D4": {"aggression": 1.75, "block_size": 4, "neighbor_weight": 1.0},
    "d5": {"aggression": 1.0, "block_size": 8, "neighbor_weight": 1.0},
}
LEVEL_GROUP = {1: "d1D2", 2: "d1D2", 3: "d3D4", 4: "d3D4", 5: "d5"}


def dwt_denoise(signal: np.ndarray, cfg: dict | None = None, sigma_mode: str = "local_carry",
                reflective: bool = False) -> np.ndarray:
    """Mirror of Kotlin `dwtDenoise`."""
    cfg = cfg or DEFAULT_CFG
    n = len(signal)
    if n < 32:
        return signal.copy()
    padded = pad_pow2(signal, reflective)
    coeffs = jwave_forward(padded)
    # coeffs = [C5, D5, D4, D3, D2, D1] -> level k lives at index LEVELS + 1 - k
    details = {lv: coeffs[LEVELS + 1 - lv] for lv in range(1, LEVELS + 1)}
    sigmas = band_sigmas(details, len(padded) if reflective else n, sigma_mode)
    out = [coeffs[0].copy()]
    for lv in range(LEVELS, 0, -1):
        c = cfg[LEVEL_GROUP[lv]]
        out.append(block_thresh(details[lv], c["aggression"], c["block_size"], c["neighbor_weight"], sigmas[lv]))
    return jwave_reverse(out)[:n]


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="DWT denoising reference for DwtTest.kt.")
    p.add_argument("--session", type=int, default=1)
    p.add_argument("--sigma_mode", choices=SIGMA_MODES, default="local_carry")
    p.add_argument("--padding", choices=["edge", "reflective"], default="edge",
                   help="must match REFLECTIVE_PADDING in Dwt.kt")
    p.add_argument("--d1D2_aggression", type=float, default=3.0)
    p.add_argument("--d3D4_aggression", type=float, default=1.75)
    p.add_argument("--d5_aggression", type=float, default=1.0)
    p.add_argument("--d1D2_block_size", type=int, default=4)
    p.add_argument("--d3D4_block_size", type=int, default=4)
    p.add_argument("--d5_block_size", type=int, default=8)
    p.add_argument("--d1D2_neighbor_weight", type=float, default=1.0)
    p.add_argument("--d3D4_neighbor_weight", type=float, default=1.0)
    p.add_argument("--d5_neighbor_weight", type=float, default=1.0)
    p.add_argument("--output", "-o", default="stdout")
    p.add_argument("--coeffs", action="store_true", help="Output forward coefficients for comparison")
    return p.parse_args()


def main() -> None:
    args = parse_args()
    session = load_session_by_id(args.session)
    if not session:
        print(f"Error: no session file for session={args.session}", file=sys.stderr)
        sys.exit(1)
    print(f"Loaded session {session.session_id}: {session.mode} | "
          f"{session.sample_rate} Hz | {len(session.samples_a)} samples", file=sys.stderr)
    data = session.samples_a.copy()
    reflective = args.padding == "reflective"

    if args.coeffs:
        padded = pad_pow2(data, reflective)
        coeffs = jwave_forward(padded)
        out = {"n": len(data), "pad_len": len(padded)}
        out.update({name: c.tolist() for name, c in zip(["C5", "D5", "D4", "D3", "D2", "D1"], coeffs)})
        print(json.dumps(out))
        return

    cfg = {
        "d1D2": {"aggression": args.d1D2_aggression, "block_size": args.d1D2_block_size,
                 "neighbor_weight": args.d1D2_neighbor_weight},
        "d3D4": {"aggression": args.d3D4_aggression, "block_size": args.d3D4_block_size,
                 "neighbor_weight": args.d3D4_neighbor_weight},
        "d5": {"aggression": args.d5_aggression, "block_size": args.d5_block_size,
               "neighbor_weight": args.d5_neighbor_weight},
    }
    denoised = dwt_denoise(data, cfg, args.sigma_mode, reflective)
    print(f"Denoised {len(denoised)} samples, sigma_mode={args.sigma_mode}, padding={args.padding}", file=sys.stderr)
    save_session_json(session, processed_a=denoised, path=args.output)


if __name__ == "__main__":
    main()
