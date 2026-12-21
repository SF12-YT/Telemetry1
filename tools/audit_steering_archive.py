#!/usr/bin/env python3
"""Diagnostic-only audit for TracingInsights per-lap telemetry JSON.

Expected archive shape:
  {"tel": {"time": [...], "x": [...], "y": [...], "distance": [...], ...}}

This tool does not modify production telemetry or estimate steering input.
It only reports coordinate scale, coverage, sampling quality, and provisional
track-curvature diagnostics. Python standard library only.
"""
from __future__ import annotations

import argparse
import bisect
import json
import math
import statistics
from pathlib import Path
from typing import Any


CHANNELS = (
    "time", "x", "y", "distance", "rel_distance", "steering",
    "acc_x", "acc_y", "acc_z", "speed",
)


def number(value: Any) -> float | None:
    if isinstance(value, bool):
        return None
    try:
        result = float(value)
    except (TypeError, ValueError):
        return None
    return result if math.isfinite(result) else None


def values(data: dict[str, Any], key: str) -> list[float | None]:
    raw = data.get(key)
    if not isinstance(raw, list):
        return []
    return [number(item) for item in raw]


def percentile(items: list[float], p: float) -> float | None:
    if not items:
        return None
    ordered = sorted(items)
    index = (len(ordered) - 1) * p
    lo = math.floor(index)
    hi = math.ceil(index)
    if lo == hi:
        return ordered[lo]
    return ordered[lo] + (ordered[hi] - ordered[lo]) * (index - lo)


def channel_coverage(data: dict[str, Any], sample_count: int) -> dict[str, Any]:
    report: dict[str, Any] = {}
    for key in CHANNELS:
        raw = data.get(key)
        if not isinstance(raw, list):
            report[key] = {"present": False, "raw_sample_count": 0,
                           "non_null_count": 0, "coverage_pct": 0.0}
            continue
        valid = [number(item) for item in raw]
        count = sum(item is not None for item in valid)
        denominator = len(raw) if raw else sample_count
        report[key] = {
            "present": True,
            "raw_sample_count": len(raw),
            "non_null_count": count,
            "coverage_pct": round(100.0 * count / denominator, 2) if denominator else 0.0,
            "min": min((x for x in valid if x is not None), default=None),
            "max": max((x for x in valid if x is not None), default=None),
        }
    return report


def interpolate_xy(distance: list[float], xs: list[float], ys: list[float],
                   target: float) -> tuple[float, float] | None:
    index = bisect.bisect_left(distance, target)
    if index <= 0 or index >= len(distance):
        return None
    d0, d1 = distance[index - 1], distance[index]
    if d1 <= d0:
        return None
    fraction = (target - d0) / (d1 - d0)
    return (xs[index - 1] + (xs[index] - xs[index - 1]) * fraction,
            ys[index - 1] + (ys[index] - ys[index - 1]) * fraction)


def centred_curvature(distance: list[float], xs: list[float], ys: list[float],
                      half_window_m: float) -> list[float]:
    """Three-point curvature on a truly centred, fixed arc-length window."""
    result: list[float] = []
    if len(distance) < 3:
        return result
    for centre in distance:
        before = interpolate_xy(distance, xs, ys, centre - half_window_m)
        after = interpolate_xy(distance, xs, ys, centre + half_window_m)
        if before is None or after is None:
            continue
        middle = interpolate_xy(distance, xs, ys, centre)
        if middle is None:
            continue
        ax, ay = before
        bx, by = middle
        cx, cy = after
        ab = math.hypot(bx - ax, by - ay)
        bc = math.hypot(cx - bx, cy - by)
        ca = math.hypot(ax - cx, ay - cy)
        denominator = ab * bc * ca
        if denominator <= 1e-9:
            continue
        cross = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        result.append(2.0 * cross / denominator)
    return result


def audit(root: dict[str, Any], max_gap_s: float = 0.5,
          window_m: float = 25.0) -> dict[str, Any]:
    data = root.get("tel", root)
    if not isinstance(data, dict):
        raise ValueError("Expected a telemetry object or {'tel': telemetry}.")

    times = values(data, "time")
    xs = values(data, "x")
    ys = values(data, "y")
    distances = values(data, "distance")
    sample_count = len(times)
    coverage = channel_coverage(data, sample_count)

    dts: list[float] = []
    distance_regressions = 0
    duplicate_xy = 0
    valid_pairs = 0
    chord_sum = 0.0
    positive_distance_sum = 0.0
    contiguous_segments: list[tuple[list[float], list[float], list[float]]] = []
    current_d: list[float] = []
    current_x: list[float] = []
    current_y: list[float] = []

    def finish_segment() -> None:
        nonlocal current_d, current_x, current_y
        if len(current_d) >= 3:
            contiguous_segments.append((current_d, current_x, current_y))
        current_d, current_x, current_y = [], [], []

    n = min(len(times), len(xs), len(ys), len(distances))
    for i in range(n):
        t, x, y, d = times[i], xs[i], ys[i], distances[i]
        if None in (t, x, y, d):
            finish_segment()
            continue
        assert t is not None and x is not None and y is not None and d is not None
        if i > 0:
            previous_time = times[i - 1]
            previous_x = xs[i - 1]
            previous_y = ys[i - 1]
            previous_distance = distances[i - 1]
            pair_ok = all(v is not None for v in (
                previous_time, previous_x, previous_y, previous_distance
            ))
            if pair_ok:
                dt = t - previous_time  # type: ignore[operator]
                dd = d - previous_distance  # type: ignore[operator]
                if dt > 0:
                    dts.append(dt)
                if dd < -0.5:
                    distance_regressions += 1
                pair_ok = 0 < dt <= max_gap_s and dd >= -0.5
                if pair_ok:
                    positive_distance_sum += max(0.0, dd)
                    chord = math.hypot(x - previous_x, y - previous_y)  # type: ignore[operator]
                    valid_pairs += 1
                    if chord <= 1e-9:
                        duplicate_xy += 1
                    else:
                        chord_sum += chord
            if not pair_ok:
                finish_segment()
        current_d.append(d)
        current_x.append(x)
        current_y.append(y)
    finish_segment()

    ratio = chord_sum / positive_distance_sum if positive_distance_sum > 0 else None
    duplicate_pct = 100.0 * duplicate_xy / valid_pairs if valid_pairs else 0.0
    dt_median = statistics.median(dts) if dts else None
    dt_p95 = percentile(dts, 0.95)
    dt_max = max(dts) if dts else None

    coverage_ok = all(
        coverage[k]["present"] and coverage[k]["coverage_pct"] >= 95.0
        for k in ("time", "x", "y", "distance")
    )
    timing_ok = dt_max is not None and dt_max <= max_gap_s and (dt_p95 or 0) <= 0.30
    geometry_ok = (
        ratio is not None and 8.0 <= ratio <= 12.0
        and distance_regressions == 0
        and duplicate_pct <= 2.0
    )
    quality_ok = coverage_ok and timing_ok and geometry_ok

    curvature: list[float] = []
    if quality_ok:
        for segment_d, segment_x, segment_y in contiguous_segments:
            # Only analyse contiguous, monotonic distance segments. Convert
            # archive XY tenths-of-a-metre to metres after the scale audit.
            raw = centred_curvature(segment_d, segment_x, segment_y, window_m / 2.0)
            curvature.extend(value * 10.0 for value in raw)

    acc_y = [x for x in values(data, "acc_y") if x is not None]
    curvature_abs = [abs(x) for x in curvature]
    return {
        "sample_count": sample_count,
        "channel_coverage": coverage,
        "sampling": {
            "median_dt_s": dt_median,
            "p95_dt_s": dt_p95,
            "max_dt_s": dt_max,
            "max_allowed_gap_s": max_gap_s,
        },
        "geometry": {
            "xy_chord_sum_raw_units": chord_sum,
            "positive_distance_delta_m": positive_distance_sum,
            "xy_to_distance_ratio": ratio,
            "tenths_of_metre_scale_supported": geometry_ok,
            "duplicate_xy_pairs": duplicate_xy,
            "duplicate_xy_pct": round(duplicate_pct, 3),
            "distance_regressions": distance_regressions,
            "contiguous_segments": len(contiguous_segments),
        },
        "quality": {
            "curvature_allowed": quality_ok,
            "coverage_ok": coverage_ok,
            "timing_ok": timing_ok,
            "geometry_ok": geometry_ok,
            "reason": "all gates passed" if quality_ok else
                      "one or more coverage, timing, or geometry gates failed",
        },
        "curvature_diagnostic_only": {
            "window_length_m": window_m,
            "window_is_centred": True,
            "valid_estimates": len(curvature),
            "abs_curvature_p50_per_m": percentile(curvature_abs, 0.50),
            "abs_curvature_p95_per_m": percentile(curvature_abs, 0.95),
            "abs_curvature_max_per_m": max(curvature_abs) if curvature_abs else None,
            "computed": quality_ok,
        },
        "acc_y_provisional_only": {
            "count": len(acc_y),
            "min": min(acc_y) if acc_y else None,
            "p01": percentile(acc_y, 0.01),
            "median": percentile(acc_y, 0.50),
            "p99": percentile(acc_y, 0.99),
            "max": max(acc_y) if acc_y else None,
            "unit_or_physical_meaning_inferred": False,
        },
        "production_steering_changed": False,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="Path to *_tel.json")
    parser.add_argument("--year", type=int)
    parser.add_argument("--session", default="")
    parser.add_argument("--driver", default="")
    parser.add_argument("--lap", type=int)
    parser.add_argument("--max-gap-s", type=float, default=0.5)
    parser.add_argument("--window-m", type=float, default=25.0)
    args = parser.parse_args()

    root = json.loads(args.input.read_text(encoding="utf-8"))
    report = audit(root, max_gap_s=args.max_gap_s, window_m=args.window_m)
    report["source"] = {
        "file": str(args.input),
        "year": args.year,
        "session": args.session,
        "driver": args.driver,
        "lap": args.lap,
    }
    print(json.dumps(report, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
