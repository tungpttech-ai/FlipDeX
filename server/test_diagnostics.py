import unittest

import receiver
from lookup import findings
from test_receiver import REPORT


class DiagnosticsTest(unittest.TestCase):
    def setUp(self):
        self.details = dict(
            model="SM-F731B",
            settings=dict(dict.fromkeys(receiver.SWITCHES, True), resolution="FHD",
                          cover="FLOATING", os="WINDOWS_11", dpi=180, sensitivity=180),
            route={**dict.fromkeys(receiver.ROUTE, 0), **dict.fromkeys(receiver.STATES, True),
                   "monitor": 2, "window": 1, "virtual": 5, "selected": 2},
            displays=[dict(dict.fromkeys(receiver.DISPLAY, 0), presentation=True, own=False)],
            events=[["HOME_RESUMED", 250, 1, 5]],
        )
        self.report = dict(REPORT, kind="MANUAL", diagnostics=self.details)

    def test_route(self):
        self.assertTrue(receiver.valid(self.report))
        self.assertEqual(len(list(findings(self.details))), 3)
        self.details["route"]["window"] = 2
        self.details["events"][0][2] = 5
        self.assertEqual(list(findings(self.details)), [])

    def test_private_fields_rejected(self):
        for field in ("settings", "route", "displays"):
            obj = self.details[field]
            if isinstance(obj, list):
                obj = obj[0]
            obj["private"] = "sensitive"
            self.assertFalse(receiver.valid(self.report))
            del obj["private"]
        self.details["events"].append(["INPUT", 1, 2, 3])
        self.assertFalse(receiver.valid(self.report))

    def test_boundaries(self):
        self.details["events"] *= 33
        self.assertFalse(receiver.valid(self.report))
        self.details["events"] = []
        self.details["displays"] *= 13
        self.assertFalse(receiver.valid(self.report))
