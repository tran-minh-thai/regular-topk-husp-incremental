# SPDX-License-Identifier: MIT
"""Tests of tools/fit_hybrid_threshold.py on models with known answers, worked out by hand."""

import math
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fit_hybrid_threshold as fit  # noqa: E402


class LeastSquares(unittest.TestCase):

    def test_an_exact_line_is_recovered(self):
        slope, intercept = fit.least_squares([1, 2, 3, 4], [5, 7, 9, 11])
        self.assertAlmostEqual(2.0, slope)
        self.assertAlmostEqual(3.0, intercept)
        self.assertAlmostEqual(0.0, fit.relative_error([1, 2, 3, 4], [5, 7, 9, 11], slope, intercept))

    def test_a_constant_x_gives_slope_zero(self):
        slope, intercept = fit.least_squares([2, 2, 2], [1, 2, 3])
        self.assertEqual(0.0, slope)
        self.assertAlmostEqual(2.0, intercept)


class Threshold(unittest.TestCase):

    @staticmethod
    def model(fractions):
        # n = 100 in every round, L = 100 * fraction, T = 10: updating costs L * T * 0.001 = fraction,
        # mining from scratch costs 100 * 0.003 = 0.3; the ways cross at fraction 0.3.
        rounds = list(range(1, len(fractions) + 1))
        return {"chain": "X", "rounds": rounds,
                "L": {r: round(100 * f) for r, f in zip(rounds, fractions)},
                "T": {r: 10 for r in rounds}, "n": {r: 100 for r in rounds},
                "a": 0.001, "c": 0.0, "b": 0.003, "d": 0.0}

    def test_the_rule_takes_the_cheaper_way_each_round(self):
        m = self.model([0.1, 0.2, 0.4, 0.5])
        # tau between 0.2 and 0.4: update 0.1 + 0.2, mine 0.3 + 0.3.
        self.assertAlmostEqual(0.9, fit.predicted_cost(m, 0.2))
        self.assertAlmostEqual(1.2, fit.predicted_cost(m, math.inf))
        self.assertAlmostEqual(1.2, fit.predicted_cost(m, 0.0))
        self.assertGreater(fit.predicted_cost(m, 0.4), fit.predicted_cost(m, 0.2))


if __name__ == "__main__":
    unittest.main()
