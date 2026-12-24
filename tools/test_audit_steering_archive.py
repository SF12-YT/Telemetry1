import math
import unittest

from audit_steering_archive import audit


def telemetry(times=None, xs=None, ys=None, distances=None):
    return {
        "tel": {
            "time": times if times is not None else [0, .1, .2, .3, .4, .5],
            "x": xs if xs is not None else [0, 10, 20, 30, 40, 50],
            "y": ys if ys is not None else [0, 0, 0, 0, 0, 0],
            "distance": distances if distances is not None else [0, 1, 2, 3, 4, 5],
            "speed": [100] * 6,
            "acc_y": [0.0] * 6,
        }
    }


class SteeringArchiveAuditTests(unittest.TestCase):
    def test_clean_aligned_data_passes_diagnostic_gates_but_not_full_lap_claim(self):
        report = audit(telemetry())
        self.assertEqual(report["aligned_sample_count"], 6)
        self.assertEqual(report["valid_geometry_sample_count"], 6)
        self.assertFalse(report["length_mismatch_detected"])
        self.assertTrue(report["quality"]["curvature_allowed"])
        self.assertEqual(report["coverage"]["classification"], "unknown_coverage")
        self.assertFalse(report["coverage"]["full_lap_verified"])
        full_lap = audit(telemetry(), expected_lap_length_m=5.0)
        self.assertEqual(
            full_lap["coverage"]["classification"], "verified_continuous_full_lap"
        )
        self.assertTrue(full_lap["coverage"]["full_lap_verified"])
        self.assertFalse(report["steering_estimation_enabled"])
        self.assertFalse(report["steering_calibration_enabled"])

    def test_channel_length_mismatch_is_explicitly_disqualified(self):
        report = audit(telemetry(xs=[0, 10, 20, 30, 40]))
        self.assertTrue(report["length_mismatch_detected"])
        self.assertEqual(report["aligned_sample_count"], 5)
        report_with_length = audit(
            telemetry(xs=[0, 10, 20, 30, 40]), expected_lap_length_m=5.0
        )
        self.assertEqual(
            report_with_length["coverage"]["classification"],
            "disqualified_channel_length_mismatch",
        )
        self.assertFalse(report["quality"]["curvature_allowed"])

    def test_non_finite_geometry_sample_is_reported_and_blocks_curvature(self):
        report = audit(telemetry(xs=[0, 10, float("nan"), 30, 40, 50]))
        self.assertEqual(report["channel_coverage"]["x"]["non_finite_count"], 1)
        self.assertEqual(report["valid_geometry_sample_count"], 5)
        self.assertGreater(
            report["continuity"]["data_boundaries"]["invalid_endpoint_sample"], 0
        )
        self.assertFalse(report["quality"]["curvature_allowed"])

    def test_temporal_gap_splits_runs_and_jump_is_still_reported(self):
        report = audit(telemetry(times=[0, .1, .2, 1.0, 1.1, 1.2]))
        self.assertEqual(
            report["continuity"]["temporal_boundaries"]["gap_exceeds_threshold"], 1
        )
        self.assertFalse(report["quality"]["curvature_allowed"])
        self.assertTrue(any(
            item["dt_s"] > .5
            for item in report["distance_jump_diagnostics"]["samples"]
        ))

    def test_non_positive_time_interval_blocks_curvature(self):
        report = audit(telemetry(times=[0, .1, .1, .2, .3, .4]))
        self.assertEqual(
            report["continuity"]["temporal_boundaries"]["non_positive_dt"], 1
        )
        self.assertFalse(report["quality"]["curvature_allowed"])


    def test_small_edge_gaps_can_be_reported_as_edge_tolerated(self):
        report = audit(
            telemetry(
                times=[0, .1, .2, .3, .4, .5],
                xs=[.2, 10.28, 20.36, 30.44, 40.52, 50.6],
                distances=[.02, 1.028, 2.036, 3.044, 4.052, 5.06],
            ),
            expected_lap_length_m=5.08,
            edge_tolerance_m=.05,
        )
        self.assertEqual(
            report["coverage"]["classification"],
            "verified_full_lap_with_edge_tolerance",
        )
        self.assertTrue(report["coverage"]["full_lap_verified"])

    def test_internal_gap_prevents_continuous_full_lap_verification(self):
        distances = [i * .05 for i in range(101)]
        times = []
        current = 0.0
        for i in range(101):
            if i:
                current += .8 if i == 50 else .01
            times.append(current)
        report = audit(
            telemetry(
                times=times,
                xs=[d * 10 for d in distances],
                ys=[0.0] * len(distances),
                distances=distances,
            ),
            expected_lap_length_m=5.0,
        )
        self.assertEqual(
            report["coverage"]["classification"],
            "non_continuous_full_lap_with_temporal_breaks",
        )
        self.assertFalse(report["coverage"]["full_lap_verified"])
        self.assertTrue(report["continuity"]["internal_missing_ranges"])

    def test_multi_window_curvature_is_reported_for_clean_long_run(self):
        radius = 100.0
        distances = [float(i) for i in range(251)]
        xs = [10.0 * radius * math.sin(d / radius) for d in distances]
        ys = [10.0 * radius * (1.0 - math.cos(d / radius)) for d in distances]
        report = audit(telemetry(times=[i * 0.1 for i in range(251)], xs=xs, ys=ys, distances=distances), expected_lap_length_m=250.0)
        windows = report["curvature_multi_window_diagnostic_only"]["windows"]
        for window in ("25", "50", "100"):
            self.assertGreater(windows[window]["valid_estimates"], 0)
            self.assertEqual(windows[window]["status"], "computed_within_contiguous_runs")
        self.assertGreater(windows["25"]["abs_curvature_p50_per_m"], 0.0)

    def test_curvature_uses_valid_sections_on_either_side_of_temporal_gap(self):
        radius = 100.0
        distances = [float(i) for i in range(251)]
        times = [i * 0.1 for i in range(251)]
        for i in range(126, len(times)):
            times[i] += 1.0
        xs = [10.0 * radius * math.sin(d / radius) for d in distances]
        ys = [10.0 * radius * (1.0 - math.cos(d / radius)) for d in distances]
        report = audit(telemetry(times=times, xs=xs, ys=ys, distances=distances), expected_lap_length_m=250.0)
        self.assertFalse(report["quality"]["curvature_allowed"])
        windows = report["curvature_multi_window_diagnostic_only"]["windows"]
        self.assertGreater(windows["25"]["valid_estimates"], 0)
        self.assertGreater(windows["50"]["valid_estimates"], 0)
        self.assertEqual(report["curvature_diagnostic_only"]["scope"], "eligible_contiguous_runs_only")

    def test_distance_regression_is_a_data_boundary(self):
        report = audit(telemetry(distances=[0, 1, 2, 1, 2, 3]))
        self.assertEqual(
            report["continuity"]["data_boundaries"]["distance_regression"], 1
        )
        self.assertFalse(report["quality"]["curvature_allowed"])


if __name__ == "__main__":
    unittest.main()
