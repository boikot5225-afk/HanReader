import unittest
from paired import summarize


def sample():
    return dict(page=1, grades=dict(flash="ABCU", selective="AABU", full="AABU"),
                calls=dict(flash=["x", 90, 10], selective=["y", 20, 5], full=["y", 20, 5]))


class PairedTest(unittest.TestCase):
    def test_shared_replies_are_counted_once(self):
        result = summarize([sample()])
        self.assertEqual(result["actual"], dict(calls=2, prompt=110, completion=15, tokens=125))
        self.assertEqual(result["strategies"]["selective"]["tokens"], 125)
        self.assertEqual(result["transitions"]["flash_to_full"], dict(AA=1, BA=1, CB=1, UU=1))

    def test_same_price_does_not_mean_same_request(self):
        p = sample()
        p["calls"]["full"][0] = "z"
        self.assertEqual(summarize([p])["actual"]["tokens"], 150)

    def test_page_can_skip_review(self):
        p = sample()
        p["calls"]["selective"] = None
        with self.assertRaises(ValueError):
            summarize([p])
        p["grades"]["selective"] = p["grades"]["flash"]
        self.assertEqual(summarize([p])["strategies"]["selective"]["calls"], 1)

    def test_reject_bad_ledger_or_unpaired_results(self):
        for invalid in ([], [sample(), sample()], [sample(), dict(sample(), page=2)]):
            with self.assertRaises(ValueError):
                summarize(invalid)
        for field, value in (("grades", "AA"), ("grades", "ABCU"), ("grades", "AABX"),
                             ("calls", ["x", 90, 10]), ("calls", ["y", 25, 5]), ("calls", ["z", 8, -4])):
            p = sample()
            p[field]["full"] = value
            with self.assertRaises(ValueError):
                summarize([p])

    def test_diagnostics_keep_fallback_and_review_separate(self):
        p = dict(sample(), routes="SFDMXR")
        p["grades"] = dict(flash="CCACCB", selective="ACACCB", full="BAACCB")
        p["calls"]["full"][0] = "z"
        r = summarize([p])["routes"]
        self.assertEqual(r["selected"]["grades"]["selective"], {"A": 1})
        self.assertEqual(r["full_only"]["grades"]["full"], {"A": 1})
        for name in ("missing", "duplicate"):
            self.assertEqual(r[name]["grades"]["flash"], {"C": 1})
        self.assertEqual(r["rejected"]["grades"]["full"], {"B": 1})
        self.assertEqual(sum(group["targets"] for group in r.values()), 6)

    def test_inconsistent_routes_fail_closed(self):
        for routes in ("SSS", "DSS?", "SSFS", "DDSM", "SSXS", "DDDD", None):
            with self.subTest(routes=routes), self.assertRaises(ValueError):
                summarize([dict(sample(), routes=routes)])
        first = dict(sample(), routes="DSSM")
        self.assertEqual(summarize([first])["routes"]["selected"]["targets"], 2)
        other = dict(sample(), page=2, calls=dict(flash=["a", 1, 1], selective=["b", 2, 2], full=["b", 2, 2]))
        with self.assertRaises(ValueError):
            summarize([first, other])

    def test_unreviewed_grades_are_stable_with_different_pro_calls(self):
        p = dict(sample(), routes="SFDM")
        p["calls"]["full"][0] = "z"
        with self.assertRaisesRegex(ValueError, "Selective grade"):
            summarize([p])
        p["grades"]["selective"] = p["grades"]["flash"]
        with self.assertRaisesRegex(ValueError, "Full grade"):
            summarize([p])

    def test_incomplete_input_cannot_silently_undercount(self):
        for item in (None, {}, dict(sample(), grades=None), dict(sample(), calls=None),
                     dict(sample(), calls=dict(flash=None, full=None, selective=None))):
            with self.assertRaises(ValueError):
                summarize([item])
