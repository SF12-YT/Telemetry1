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
    """Report each channel independently; never hide unequal source lengths."""
    report: dict[str, Any] = {}
    for key in CHANNELS:
        raw = data.get(key)
        if not isinstance(raw, list):
            report[key] = {
                "present": False, "raw_sample_count": 0, "non_null_count": 0,
                "null_count": 0, "malformed_count": 0, "non_finite_count": 0,
                "coverage_pct": 0.0,
            }
            continue
        valid = [number(item) for item in raw]
        null_count = sum(item is None for item in raw)
        malformed_count = 0
        non_finite_count = 0
        for item, parsed in zip(raw, valid):
            if parsed is not None:
                continue
            if item is None:
                continue
            if isinstance(item, bool):
                malformed_count += 1
                continue
            try:
                converted = float(item)
            except (TypeError, ValueError):
                malformed_count += 1
            else:
                if not math.isfinite(converted):
                    non_finite_count += 1
                else:
                    malformed_count += 1
        count = sum(item is not None for item in valid)
        report[key] = {
            "present": True,
            "raw_sample_count": len(raw),
            "non_null_count": count,
            "null_count": null_count,
            "malformed_count": malformed_count,
            "non_finite_count": non_finite_count,
            "coverage_pct": round(100.0 * count / len(raw), 2) if raw else 0.0,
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



def curvature_window_diagnostics(
    segments: list[tuple[list[float], list[float], list[float]]],
    window_lengths_m: tuple[float, ...],
) -> dict[str, Any]:
    """Summarise curvature independently inside each contiguous valid run.

    Windows are full spatial lengths; centred_curvature receives half the
    requested length. No estimate is allowed to interpolate across a run edge.
    Values are multiplied by ten to convert the archive's supported 0.1 m XY
    units to metres. Results remain diagnostic, not steering-angle estimates.
    """
    report: dict[str, Any] = {}
    for window_m in window_lengths_m:
        all_values: list[float] = []
        run_reports: list[dict[str, Any]] = []
        for run_index, (run_d, run_x, run_y) in enumerate(segments):
            span_m = run_d[-1] - run_d[0] if len(run_d) > 1 else 0.0
            if span_m < window_m:
                continue
            estimates = [
                value * 10.0
                for value in centred_curvature(run_d, run_x, run_y, window_m / 2.0)
            ]
            if not estimates:
                continue
            all_values.extend(estimates)
            run_reports.append({
                "run_index": run_index,
                "sample_count": len(run_d),
                "distance_span_m": span_m,
                "estimate_count": len(estimates),
                "abs_curvature_p50_per_m": percentile(
                    [abs(value) for value in estimates], 0.50
                ),
                "abs_curvature_p95_per_m": percentile(
                    [abs(value) for value in estimates], 0.95
                ),
            })
        absolute = [abs(value) for value in all_values]
        report[str(int(window_m) if window_m.is_integer() else window_m)] = {
            "window_length_m": window_m,
            "valid_estimates": len(all_values),
            "eligible_run_count": len(run_reports),
            "abs_curvature_p50_per_m": percentile(absolute, 0.50),
            "abs_curvature_p95_per_m": percentile(absolute, 0.95),
            "abs_curvature_max_per_m": max(absolute) if absolute else None,
            "runs": run_reports,
            "status": "computed_within_contiguous_runs" if all_values
                      else "no_run_long_enough_for_window",
        }
    return report


def audit(root: dict[str, Any], max_gap_s: float = 0.5,
          window_m: float = 25.0,
          expected_lap_length_m: float | None = None,
          edge_tolerance_m: float | None = None) -> dict[str, Any]:
    data = root.get("tel", root)
    if not isinstance(data, dict):
        raise ValueError("Expected a telemetry object or {'tel': telemetry}.")

    times = values(data, "time")
    xs = values(data, "x")
    ys = values(data, "y")
    distances = values(data, "distance")
    required = {"time": times, "x": xs, "y": ys, "distance": distances}
    channel_lengths = {key: len(items) for key, items in required.items()}
    length_mismatch = len(set(channel_lengths.values())) > 1
    aligned_sample_count = min(channel_lengths.values(), default=0)
    sample_count = len(times)
    coverage = channel_coverage(data, sample_count)

    # Build one index-aligned view. A malformed/missing field invalidates that
    # row; a length mismatch is separately disqualifying and is never hidden.
    rows: list[tuple[float, float, float, float] | None] = []
    for i in range(aligned_sample_count):
        row = (times[i], xs[i], ys[i], distances[i])
        rows.append(row if all(value is not None for value in row) else None)  # type: ignore[arg-type]

    valid_geometry_sample_count = sum(row is not None for row in rows)
    dts: list[float] = []
    temporal_boundaries = {"non_positive_dt": 0, "gap_exceeds_threshold": 0}
    data_boundaries = {
        "invalid_endpoint_sample": 0,
        "distance_regression": 0,
        "non_positive_distance_delta": 0,
    }
    duplicate_xy = 0
    valid_pairs = 0
    chord_sum = 0.0
    positive_distance_sum = 0.0
    covered_intervals: list[tuple[float, float]] = []
    contiguous_segments: list[tuple[list[float], list[float], list[float]]] = []
    current_d: list[float] = []
    current_x: list[float] = []
    current_y: list[float] = []
    distance_jumps: list[dict[str, float | str]] = []

    def finish_segment() -> None:
        nonlocal current_d, current_x, current_y
        if len(current_d) >= 3:
            contiguous_segments.append((current_d, current_x, current_y))
        current_d, current_x, current_y = [], [], []

    previous: tuple[float, float, float, float] | None = None
    for row in rows:
        if row is None:
            if previous is not None:
                data_boundaries["invalid_endpoint_sample"] += 1
            finish_segment()
            previous = None
            continue
        t, x, y, d = row
        if previous is None:
            current_d.append(d)
            current_x.append(x)
            current_y.append(y)
            previous = row
            continue

        pt, px, py, pd = previous
        dt = t - pt
        dd = d - pd
        if dt > 0:
            dts.append(dt)
        if dt <= 0:
            temporal_boundaries["non_positive_dt"] += 1
            finish_segment()
        elif dt > max_gap_s:
            temporal_boundaries["gap_exceeds_threshold"] += 1
            finish_segment()

        if dd < -0.5:
            data_boundaries["distance_regression"] += 1
            finish_segment()
        elif dd <= 0:
            data_boundaries["non_positive_distance_delta"] += 1
            finish_segment()

        if dt > 0 and dd > 0:
            distance_jumps.append({
                "dt_s": dt, "distance_delta_m": dd,
                "implied_distance_rate_mps": dd / dt,
                "speed_comparison_status": "unverified_units",
            })

        pair_valid = dt > 0 and dt <= max_gap_s and dd > 0
        chord = math.hypot(x - px, y - py)
        if pair_valid:
            valid_pairs += 1
            positive_distance_sum += max(0.0, dd)
            if chord <= 1e-9:
                duplicate_xy += 1
            else:
                chord_sum += chord
            if dd > 0:
                covered_intervals.append((pd, d))

        # Curvature runs require a valid temporal pair, strictly increasing
        # distance, and a non-duplicate XY endpoint. A rejected pair closes
        # the current run; the current sample may start the next one.
        curvature_pair_valid = pair_valid and dd > 0 and chord > 1e-9
        if curvature_pair_valid:
            current_d.append(d)
            current_x.append(x)
            current_y.append(y)
        else:
            finish_segment()
            current_d.append(d)
            current_x.append(x)
            current_y.append(y)
        previous = row

    finish_segment()

    ratio = chord_sum / positive_distance_sum if positive_distance_sum > 0 else None
    duplicate_pct = 100.0 * duplicate_xy / valid_pairs if valid_pairs else 0.0
    dt_median = statistics.median(dts) if dts else None
    dt_p95 = percentile(dts, 0.95)
    dt_max = max(dts) if dts else None

    # Clip intervals to the expected lap domain when one is supplied, then
    # merge overlaps so coverage is an interval union rather than a raw sum.
    clipped_intervals: list[tuple[float, float]] = []
    clipped_out_of_range_spans_m = 0.0
    for start, end in covered_intervals:
        if expected_lap_length_m is not None and expected_lap_length_m > 0:
            if start < 0:
                clipped_out_of_range_spans_m += max(0.0, min(end, 0.0) - start)
            if end > expected_lap_length_m:
                clipped_out_of_range_spans_m += max(
                    0.0, end - max(start, expected_lap_length_m)
                )
            start = max(0.0, start)
            end = min(expected_lap_length_m, end)
        if end > start:
            clipped_intervals.append((start, end))

    merged: list[list[float]] = []
    for start, end in sorted(clipped_intervals):
        if not merged or start > merged[-1][1]:
            merged.append([start, end])
        else:
            merged[-1][1] = max(merged[-1][1], end)
    interval_union_covered_m = sum(end - start for start, end in merged)

    leading_missing_range = None
    trailing_missing_range = None
    internal_missing_ranges: list[list[float]] = []
    coverage_fraction = None
    underlying_coverage_class = "unknown_coverage"
    effective_edge_tolerance_m = (
        edge_tolerance_m if edge_tolerance_m is not None
        else expected_lap_length_m * 0.025
        if expected_lap_length_m is not None and expected_lap_length_m > 0
        else None
    )
    if expected_lap_length_m is not None and expected_lap_length_m > 0:
        first = merged[0][0] if merged else expected_lap_length_m
        last = merged[-1][1] if merged else 0.0
        if first > 0:
            leading_missing_range = [0.0, first]
        for left, right in zip(merged, merged[1:]):
            if right[0] > left[1]:
                internal_missing_ranges.append([left[1], right[0]])
        if last < expected_lap_length_m:
            trailing_missing_range = [last, expected_lap_length_m]
        coverage_fraction = interval_union_covered_m / expected_lap_length_m

        temporal_break_count = sum(temporal_boundaries.values())
        data_break_count = sum(data_boundaries.values())
        has_internal_gap = bool(internal_missing_ranges)
        if coverage_fraction >= 0.95 and (
            has_internal_gap or temporal_break_count or data_break_count
        ):
            if temporal_break_count and data_break_count:
                underlying_coverage_class = "non_continuous_full_lap_with_mixed_breaks"
            elif temporal_break_count:
                underlying_coverage_class = "non_continuous_full_lap_with_temporal_breaks"
            else:
                underlying_coverage_class = "non_continuous_full_lap_with_data_breaks"
        elif (
            coverage_fraction >= 0.95
            and not has_internal_gap
            and (leading_missing_range is None or leading_missing_range[1] <= effective_edge_tolerance_m)
            and (trailing_missing_range is None or expected_lap_length_m - trailing_missing_range[0] <= effective_edge_tolerance_m)
        ):
            if leading_missing_range is None and trailing_missing_range is None:
                underlying_coverage_class = "verified_continuous_full_lap"
            else:
                underlying_coverage_class = "verified_full_lap_with_edge_tolerance"
        else:
            underlying_coverage_class = "partial_lap"

    coverage_class = (
        "disqualified_channel_length_mismatch"
        if length_mismatch else underlying_coverage_class
    )
    full_lap_verified = underlying_coverage_class in (
        "verified_continuous_full_lap",
        "verified_full_lap_with_edge_tolerance",
    ) and not length_mismatch

    coverage_ok = all(
        coverage[k]["present"] and coverage[k]["coverage_pct"] >= 95.0
        for k in ("time", "x", "y", "distance")
    )
    timing_ok = (
        dt_max is not None and dt_max <= max_gap_s and (dt_p95 or 0) <= 0.30
        and sum(temporal_boundaries.values()) == 0
    )
    geometry_ok = (
        ratio is not None and 8.0 <= ratio <= 12.0
        and data_boundaries["distance_regression"] == 0
        and data_boundaries["non_positive_distance_delta"] == 0
        and data_boundaries["invalid_endpoint_sample"] == 0
        and duplicate_pct <= 2.0
    )
    quality_ok = coverage_ok and timing_ok and geometry_ok and not length_mismatch

    # Curvature is now evaluated per eligible continuous run, rather than
    # requiring the entire lap to pass global timing gates. This preserves
    # usable sections on laps with isolated sampling gaps without bridging them.
    requested_curvature: list[float] = []
    for segment_d, segment_x, segment_y in contiguous_segments:
        if len(segment_d) >= 3 and segment_d[-1] - segment_d[0] >= window_m:
            raw = centred_curvature(
                segment_d, segment_x, segment_y, window_m / 2.0
            )
            requested_curvature.extend(value * 10.0 for value in raw)

    multi_window_curvature = curvature_window_diagnostics(
        contiguous_segments, (25.0, 50.0, 100.0)
    )

    acc_y = [x for x in values(data, "acc_y") if x is not None]
    curvature_abs = [abs(x) for x in requested_curvature]
    distance_span = (
        max((row[3] for row in rows if row is not None), default=0.0)
        - min((row[3] for row in rows if row is not None), default=0.0)
    )
    valid_samples_per_km = (
        valid_geometry_sample_count * 1000.0 / interval_union_covered_m
        if interval_union_covered_m > 0 else None
    )


    return {
        "sample_count": sample_count,
        "channel_coverage": coverage,
        "channel_lengths": channel_lengths,
        "length_mismatch_detected": length_mismatch,
        "aligned_sample_count": aligned_sample_count,
        "valid_geometry_sample_count": valid_geometry_sample_count,
        "sampling": {
            "median_dt_s": dt_median,
            "p95_dt_s": dt_p95,
            "max_dt_s": dt_max,
            "max_allowed_gap_s": max_gap_s,
            "valid_geometry_samples_per_km": valid_samples_per_km,
        },
        "continuity": {
            "temporal_boundaries": temporal_boundaries,
            "data_boundaries": data_boundaries,
            "boundary_count": sum(temporal_boundaries.values()) + sum(data_boundaries.values()),
            "valid_distance_interval_union_m": interval_union_covered_m,
            "distance_span_m": distance_span,
            "expected_lap_length_m": expected_lap_length_m,
            "coverage_fraction": coverage_fraction,
            "edge_tolerance_m": effective_edge_tolerance_m,
            "full_lap_coverage_threshold_fraction": 0.95,
            "leading_missing_range": leading_missing_range,
            "internal_missing_ranges": internal_missing_ranges,
            "trailing_missing_range": trailing_missing_range,
            "clipped_out_of_range_spans_m": clipped_out_of_range_spans_m,
            "missing_ranges_status": "evaluated" if expected_lap_length_m else "not_evaluable_without_expected_lap_length",
        },
        "distance_jump_diagnostics": {
            "count": len(distance_jumps),
            "speed_comparison_status": "unverified_units",
            "samples": distance_jumps,
        },
        "geometry": {
            "xy_chord_sum_raw_units": chord_sum,
            "positive_distance_delta_m": positive_distance_sum,
            "xy_to_distance_ratio": ratio,
            "tenths_of_metre_scale_supported": geometry_ok,
            "duplicate_xy_pairs": duplicate_xy,
            "duplicate_xy_pct": round(duplicate_pct, 3),
            "distance_regressions": data_boundaries["distance_regression"],
            "contiguous_segments": len(contiguous_segments),
        },
        "coverage": {
            "classification": coverage_class,
            "underlying_coverage_class": underlying_coverage_class,
            "expected_lap_length_m": expected_lap_length_m,
            "full_lap_verified": full_lap_verified,
            "minimum_sample_floor": None,
            "minimum_sample_floor_applied": False,
            "reason": (
                "required channel arrays have unequal lengths"
                if length_mismatch else
                "expected lap length is not supplied; full-lap coverage cannot be verified"
                if expected_lap_length_m is None else
                "coverage classification derived from interval union and continuity evidence"
            ),
        },
        "quality": {
            "curvature_allowed": quality_ok,
            "coverage_ok": coverage_ok,
            "timing_ok": timing_ok,
            "geometry_ok": geometry_ok,
            "length_mismatch_disqualified": length_mismatch,
            "reason": "all diagnostic gates passed" if quality_ok else
                      "one or more coverage, timing, geometry, or alignment gates failed",
        },
        "curvature_diagnostic_only": {
            "window_length_m": window_m,
            "window_is_centred": True,
            "valid_estimates": len(requested_curvature),
            "abs_curvature_p50_per_m": percentile(curvature_abs, 0.50),
            "abs_curvature_p95_per_m": percentile(curvature_abs, 0.95),
            "abs_curvature_max_per_m": max(curvature_abs) if curvature_abs else None,
            "computed": bool(requested_curvature),
            "lap_wide_quality_gate_passed": quality_ok,
            "scope": "eligible_contiguous_runs_only",
        },
        "curvature_multi_window_diagnostic_only": {
            "windows": multi_window_curvature,
            "interpretation": "Compare spatial-window distributions and run coverage; no steering angle or vehicle calibration is inferred.",
            "computed_per_contiguous_run": True,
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
        "steering_estimation_enabled": False,
        "steering_calibration_enabled": False,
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
    parser.add_argument("--expected-lap-length-m", type=float)
    parser.add_argument("--edge-tolerance-m", type=float,
                        help="Override default edge tolerance (2.5%% of lap length)")
    args = parser.parse_args()

    root = json.loads(args.input.read_text(encoding="utf-8"))
    report = audit(
        root, max_gap_s=args.max_gap_s, window_m=args.window_m,
        expected_lap_length_m=args.expected_lap_length_m,
        edge_tolerance_m=args.edge_tolerance_m,
    )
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
