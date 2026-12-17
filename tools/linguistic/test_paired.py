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
