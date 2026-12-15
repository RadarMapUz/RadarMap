"""lane_ml: подходы к перекрёсткам, стрелки по ответам модератора."""
import json
import os
import shutil
import tempfile
import unittest

import lane_ml


def line(coords, **props):
    return {"type": "Feature", "properties": props,
            "geometry": {"type": "LineString", "coordinates": coords}}


class TurnLanesTests(unittest.TestCase):
    def test_parse_and_back(self):
        self.assertEqual(lane_ml.parse_turn_lanes("left;through|through|through;right|"), ["LT", "T", "TR", "T"])
        self.assertEqual(lane_ml.parse_turn_lanes("reverse;left|slight_right"), ["LU", "R"])
        self.assertIsNone(lane_ml.parse_turn_lanes(""))
        self.assertEqual(lane_ml.to_osm(["LT", "T", "R"]), "left;through|through|right")


class ApproachTests(unittest.TestCase):
    """Перекрёсток: одностороннее с юга на север пересекает двустороннюю улицу."""

    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir, True)
        features = [
            line([[69.25, 41.299], [69.25, 41.300]], highway="primary", oneway="yes", lanes="3",
                 name="Север", **{"turn:lanes": "left|through|through;right"}),
            line([[69.25, 41.300], [69.25, 41.301]], highway="primary", oneway="yes", name="Север"),
            line([[69.249, 41.300], [69.25, 41.300], [69.251, 41.300]], highway="secondary", name="Поперёк"),
        ]
        self.path = os.path.join(self.dir, "roads.geojsonl")
        with open(self.path, "w", encoding="utf-8") as handle:
            for feature in features:
                handle.write(json.dumps(feature) + "\n")

    def test_moves_and_label_from_geometry(self):
        rows = lane_ml.approaches(lane_ml.read_ways(self.path, (41.0, 69.0, 42.0, 70.0)))
        north = [r for r in rows if r["name"] == "Север"]
        self.assertEqual(len(north), 1)
        self.assertEqual(north[0]["moves"], "LTR")
        self.assertEqual(north[0]["label"], ["L", "T", "TR"])
        self.assertEqual(north[0]["lanes"], 3)


class ModelTests(unittest.TestCase):
    def model(self):
        item = {"cls": 2, "left_major": True, "oneway": True}
        examples = [(item, ["LT", "T", "T"]), (item, ["L", "T", "TR"]), (item, ["LT", "T", "TR"]),
                    (item, ["L", "T", "T", "R"]), (item, ["LU", "T", "T"])] * 3
        return lane_ml.LaneModel().fit(examples), item

    def test_answers_bind_turn_lanes(self):
        model, item = self.model()
        lanes, sure = model.predict(item, {"n": 4, "moves": "LTR", "left": 2, "right": 1})
        self.assertEqual(len(lanes), 4)
        self.assertEqual([("L" in x) for x in lanes], [True, True, False, False])
        self.assertTrue("R" in lanes[3] and "R" not in lanes[2])
        self.assertTrue(all("T" in x for x in lanes[1:3]) or "T" in lanes[2])
        self.assertTrue(0.0 <= sure <= 1.0)

    def test_forbidden_moves_never_drawn(self):
        model, item = self.model()
        lanes, _ = model.predict(item, {"n": 3, "moves": "T", "left": 2, "right": 1})
        self.assertEqual(lanes, ["T", "T", "T"])

    def test_uturn_lands_on_the_leftmost_lane(self):
        model, item = self.model()
        lanes, _ = model.predict(item, {"n": 3, "moves": "LTU", "left": 1, "right": 0})
        self.assertIn("U", lanes[0])
        self.assertFalse(any("U" in x for x in lanes[1:]))

    def test_answers_of_round_trips_counts(self):
        self.assertEqual(lane_ml.answers_of(["LT", "T", "TR"]),
                         {"n": 3, "moves": "LTR", "left": 1, "right": 1})

    def test_default_answers_follow_geometry(self):
        self.assertEqual(lane_ml.default_answers({"cls": 2, "moves": "TR", "lanes": None}),
                         {"n": 3, "moves": "TR", "left": 0, "right": 1})


class DrawableTests(unittest.TestCase):
    """Только сочетания со значком: иначе сборка рисует «прямо» и теряет поворот."""

    def test_combinations(self):
        self.assertEqual(lane_ml.drawable("LTU", 3), "LU")
        self.assertEqual(lane_ml.drawable("LTU", 1), "LT")
        self.assertEqual(lane_ml.drawable("TU", 3), "T")
        self.assertEqual(lane_ml.drawable("LTR", 1), "LR")
        self.assertEqual(lane_ml.drawable("TR", 2), "TR")

    def test_model_never_returns_undrawable(self):
        item = {"cls": 3, "left_major": True, "oneway": True}
        model = lane_ml.LaneModel().fit([(item, ["LTU", "T", "TR"])] * 6)
        lanes, _ = model.predict(item, {"n": 3, "moves": "LTRU", "left": 1, "right": 1})
        self.assertTrue(all(lane in lane_ml.DRAWABLE for lane in lanes), lanes)


class ServiceExitTests(unittest.TestCase):
    """Выезд с парковки посреди квартала — не перекрёсток для стрелок."""

    def test_service_road_does_not_make_an_approach(self):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp, True)
        path = os.path.join(tmp, "roads.geojsonl")
        with open(path, "w", encoding="utf-8") as handle:
            for feature in (
                line([[69.25, 41.299], [69.25, 41.300]], highway="primary", oneway="yes", lanes="3", name="Проспект"),
                line([[69.25, 41.300], [69.25, 41.301]], highway="primary", oneway="yes", lanes="3", name="Проспект"),
                line([[69.25, 41.300], [69.249, 41.300]], highway="service", service="parking_aisle"),
            ):
                handle.write(json.dumps(feature) + "\n")
        rows = lane_ml.approaches(lane_ml.read_ways(path, (41.0, 69.0, 42.0, 70.0)))
        self.assertFalse([r for r in rows if r["name"] == "Проспект"], rows)


class LabelledNeighbourTests(unittest.TestCase):
    """Кусок без стрелок рядом с куском со стрелками того же подхода — не в очередь."""

    def test_neighbour_piece_with_arrows_keeps_the_approach_out(self):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp, True)
        path = os.path.join(tmp, "roads.geojsonl")
        with open(path, "w", encoding="utf-8") as handle:
            for feature in (
                # Два параллельных куска одного подхода, у одного стрелки.
                line([[69.25, 41.299], [69.25, 41.300]], highway="primary", oneway="yes", lanes="3",
                     name="Север", **{"turn:lanes": "left|through|right"}),
                line([[69.2501, 41.299], [69.2501, 41.300]], highway="primary", oneway="yes", lanes="3", name="Север"),
                line([[69.249, 41.300], [69.25, 41.300], [69.2501, 41.300], [69.251, 41.300]],
                     highway="secondary", name="Поперёк"),
            ):
                handle.write(json.dumps(feature) + "\n")
        payload = lane_ml.build(path, None, (41.0, 69.0, 42.0, 70.0))
        self.assertEqual([r["name"] for r in payload["queue"] if r["name"] == "Север"], [])
        self.assertEqual(len([r for r in payload["labels"] if r["name"] == "Север"]), 1)
