"""Тесты модели ширины: признаки, просвет между домами, встречная лента, деревья, width_for."""
import json
import math
import os
import tempfile
import unittest

import build_roads
import width_model as wm

LAT, LON = 41.311, 69.28
KX = 111_320 * math.cos(math.radians(LAT))


def m(dx, dy):
    return (LON + dx / KX, LAT + dy / 111_320)


def square(x0, y0, x1, y1):
    return [m(x0, y0), m(x1, y0), m(x1, y1), m(x0, y1)]


def piece(pid, code=3, oneway=False, lanes=0, name="Улица", points=None, width=None, maxspeed=0):
    return {"id": pid, "code": code, "oneway": oneway, "lanes": lanes, "name": name, "maxspeed": maxspeed,
            "points": points or [m(-100, 0), m(100, 0)], "width": width, "bridge": False}


def hood_of(*pieces):
    return wm.Neighbourhood(list(pieces))


# Дерево из одного листа-развилки: признак 0 (code) <= 4 → 2.0, иначе → -1.0.
STUMP = {"left": [1, -1, -1], "right": [2, -1, -1], "feature": [0, -2, -2],
         "threshold": [4.0, -2.0, -2.0], "value": [0.0, 2.0, -1.0]}


def model(**extra):
    base = {"features": list(wm.FEATURES), "init": 6.0, "learning_rate": 0.5, "stages": [STUMP],
            "sidewalk_meters": 3.0, "error_by_code": {"6": 1.0}, "proven_codes": [6]}
    base.update(extra)
    return base


class RuleTests(unittest.TestCase):
    def test_rule_matches_build_roads(self):
        for code in range(1, 8):
            for lanes in (0, 1, 2, 4):
                self.assertEqual(wm.rule_width(code, lanes), build_roads.road_width_meters(code, lanes))

    def test_maxspeed_parsing(self):
        self.assertEqual(wm.parse_maxspeed("60"), 60)
        self.assertEqual(wm.parse_maxspeed("40;60"), 40)
        self.assertEqual(wm.parse_maxspeed("50 km/h"), 50)
        self.assertEqual(wm.parse_maxspeed("walk"), 0)
        self.assertEqual(wm.parse_maxspeed(None), 0)
        self.assertEqual(wm.parse_maxspeed("999"), 0)


class ClearanceTests(unittest.TestCase):
    def test_distance_to_houses_each_side(self):
        clearance = wm.Clearance([square(-30, 10, 30, 20), square(-30, -22, 30, -12)])
        left, right = clearance.of([m(-20, 0), m(20, 0)])
        # Идём на восток: слева — север (дом в 10 м), справа — юг (дом в 12 м).
        self.assertAlmostEqual(left, 10.0, delta=1.0)
        self.assertAlmostEqual(right, 12.0, delta=1.0)

    def test_no_houses_is_reach(self):
        clearance = wm.Clearance([square(500, 500, 510, 510)])
        self.assertEqual(clearance.of([m(-20, 0), m(20, 0)]), (wm.CLEARANCE_REACH_METERS,) * 2)


class NeighbourhoodTests(unittest.TestCase):
    def test_twin_ribbon_found_against_course_only(self):
        east = piece(1, oneway=True, points=[m(-100, 0), m(100, 0)])
        west = piece(2, oneway=True, points=[m(100, 20), m(-100, 20)])
        same = piece(3, oneway=True, points=[m(-100, 30), m(100, 30)])
        hood = hood_of(east, west)
        self.assertAlmostEqual(hood.twin_gap(east), 20.0, delta=1.0)
        self.assertEqual(hood_of(east, same).twin_gap(east), 0.0)
        self.assertEqual(hood.twin_gap(piece(9, oneway=False)), 0.0)

    def test_street_neighbours_width_and_lanes(self):
        a = piece(1, points=[m(-50, 0), m(50, 0)])
        b = piece(2, points=[m(50, 0), m(150, 0)], width=9.0, lanes=3)
        c = piece(3, points=[m(40, 0), m(140, 0)], width=11.0, lanes=3)
        other = piece(4, points=[m(0, 5), m(100, 5)], width=40.0, name="Другая")
        width, count, lanes = hood_of(a, b, c, other).street(a)
        self.assertEqual(count, 2)
        self.assertIn(width, (9.0, 11.0))
        self.assertEqual(lanes, 3.0)

    def test_nameless_has_no_street(self):
        a = piece(1, name="")
        self.assertEqual(hood_of(a, piece(2, name="")).street(a), (0.0, 0, 0.0))


class FeatureTests(unittest.TestCase):
    def test_row_shape_and_content(self):
        p = piece(1, code=5, oneway=False, lanes=2, maxspeed=60)
        clearance = wm.Clearance([square(-120, 9, 120, 15)])
        row = wm.features(p, clearance, hood_of(p))
        self.assertEqual(len(row), len(wm.FEATURES))
        by = dict(zip(wm.FEATURES, row))
        self.assertEqual(by["code"], 5)
        self.assertEqual(by["lanes"], 2)
        self.assertEqual(by["rule_width"], 7.0)
        self.assertEqual(by["maxspeed"], 60)
        self.assertAlmostEqual(by["clear_left"], 9.0, delta=1.0)
        self.assertEqual(by["clear_right"], wm.CLEARANCE_REACH_METERS)
        self.assertEqual(by["clear_min"], by["clear_left"])
        self.assertEqual(by["clear_sum"], by["clear_left"] + by["clear_right"])

    def test_deterministic(self):
        p = piece(1, code=6)
        clearance = wm.Clearance([square(-30, 6, 30, 12)])
        hood = hood_of(p)
        self.assertEqual(wm.features(p, clearance, hood), wm.features(p, clearance, hood))

    def test_curvature_grows_for_a_bend(self):
        straight = wm.features(piece(1), wm.Clearance([]), hood_of(piece(1)))
        bend = piece(2, points=[m(-50, 0), m(0, 40), m(50, 0)])
        curved = wm.features(bend, wm.Clearance([]), hood_of(bend))
        i = wm.FEATURES.index("sinuosity")
        self.assertAlmostEqual(straight[i], 1.0, places=2)
        self.assertGreater(curved[i], 1.2)


class TreeTests(unittest.TestCase):
    def test_predict_is_init_plus_rate_times_leaves(self):
        low, high = [3] + [0] * (len(wm.FEATURES) - 1), [6] + [0] * (len(wm.FEATURES) - 1)
        self.assertEqual(wm.predict(model(), low), 6.0 + 0.5 * 2.0)
        self.assertEqual(wm.predict(model(), high), 6.0 + 0.5 * -1.0)

    def test_load_model_rejects_foreign_features_and_missing_file(self):
        with tempfile.TemporaryDirectory() as folder:
            good, foreign = os.path.join(folder, "g.json"), os.path.join(folder, "f.json")
            json.dump(model(), open(good, "w"))
            json.dump(model(features=["x"]), open(foreign, "w"))
            self.assertIsNotNone(wm.load_model(good))
            self.assertIsNone(wm.load_model(foreign))
            self.assertIsNone(wm.load_model(os.path.join(folder, "none.json")))
            open(good, "w").write("{")
            self.assertIsNone(wm.load_model(good))

    def test_shipped_weights_change_only_proven_classes(self):
        loaded = wm.load_model()
        self.assertIsNotNone(loaded)
        row = [6, 0, 2, wm.rule_width(6, 2), 0, 120.0, 1.0, 1, 0, 0.0, 9.0, 9.0, 9.0, 18.0, 0.0, 0, 0.0]
        self.assertNotIn(6, loaded["proven_codes"])
        self.assertEqual(wm.width_for(row, loaded), wm.width_for(row))
        for code in loaded["proven_codes"]:
            proven = [code] + row[1:]
            proven[3] = wm.rule_width(code, 2)
            value, _confidence = wm.width_for(proven, loaded)
            self.assertGreaterEqual(value, wm.MIN_WIDTH_METERS)
            self.assertLessEqual(value, wm.MAX_WIDTH_METERS)

    def test_repo_has_no_weights_unless_model_beat_the_rule(self):
        loaded = wm.load_model()
        if loaded is not None:
            self.assertTrue(loaded["report"]["enabled"])
            self.assertTrue(loaded["proven_codes"])

    @unittest.skipUnless(os.environ.get("WIDTH_SKLEARN_PARITY"), "нужен scikit-learn: WIDTH_SKLEARN_PARITY=1")
    def test_export_matches_sklearn(self):
        import numpy as np
        from sklearn.ensemble import GradientBoostingRegressor
        import train_width_model as t
        rng = np.random.default_rng(1)
        X = rng.uniform(0, 30, size=(200, len(wm.FEATURES)))
        y = 3 + X[:, 0] * 0.4 + X[:, 3] * 0.2
        fit = GradientBoostingRegressor(loss="absolute_error", n_estimators=20, max_depth=3, random_state=1).fit(X, y)
        exported = t.export(fit, {"error_by_code": {}, "proven_codes": []})
        for row in X[:30]:
            self.assertAlmostEqual(wm.predict(exported, list(row)), float(fit.predict([row])[0]), delta=1e-3)


def row_for(code, lanes, gap=wm.CLEARANCE_REACH_METERS):
    row = [0] * len(wm.FEATURES)
    row[0] = code
    row[wm.FEATURES.index("lanes")] = lanes
    row[wm.FEATURES.index("rule_width")] = wm.rule_width(code, lanes)
    row[wm.FEATURES.index("clear_min")] = gap
    return row


class WidthForTests(unittest.TestCase):
    def test_without_model_arterial_is_the_rule(self):
        self.assertEqual(wm.width_for(row_for(3, 4)), (15.0, 0.0))

    def test_residential_is_capped_with_confidence(self):
        self.assertEqual(wm.width_for(row_for(6, 2)), (5.5, 0.5))
        self.assertEqual(wm.width_for(row_for(6, 1)), (3.5, 0.0))

    def test_never_wider_than_gap_between_houses(self):
        width, confidence = wm.width_for(row_for(3, 4, gap=6.0))
        self.assertEqual(width, 2 * 6.0 - wm.SIDEWALK_METERS)
        self.assertEqual(confidence, 0.5)

    def test_gap_never_shrinks_below_minimum(self):
        self.assertEqual(wm.width_for(row_for(3, 4, gap=1.0))[0], wm.MIN_WIDTH_METERS)

    def test_model_used_only_for_proven_classes(self):
        weights = model()
        proven = wm.width_for(row_for(6, 2), weights)
        self.assertEqual(proven[0], 5.5)
        self.assertAlmostEqual(proven[1], 1 - 1.0 / 5.5, places=2)
        self.assertEqual(wm.width_for(row_for(3, 4), weights), (15.0, 0.0))

    def test_model_answer_clamped_by_gap_and_bounds(self):
        weights = model(init=100.0)
        self.assertEqual(wm.width_for(row_for(6, 2), weights)[0], wm.MAX_WIDTH_METERS)
        self.assertEqual(wm.width_for(row_for(6, 2, gap=5.0), weights)[0], 2 * 5.0 - 3.0)


if __name__ == "__main__":
    unittest.main()
