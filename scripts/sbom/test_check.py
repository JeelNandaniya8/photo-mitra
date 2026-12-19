"""Exercise the CI guard against drift in a copy of the reviewed inventory."""
import copy
import json
import unittest

from check import BOM, validate


class InventoryCheck(unittest.TestCase):
    def test_rejects_drift(self):
        original = json.loads(BOM.read_text())
        validate(original)
        for case in ("model-", "sample-", "pkg:npm/", "core", "image-registration"):
            with self.subTest(case=case):
                candidate = copy.deepcopy(original)
                if case == "image-registration":
                    edge = next(x for x in candidate["dependencies"] if x["ref"] == case)
                    edge["dependsOn"].remove("authority")
                else:
                    component = next(x for x in candidate["components"]
                                     if x["bom-ref"].startswith(case) and (case == "core" or x.get("hashes")))
                    component["hashes"] = [{"alg": "SHA-256", "content": "0"*64}]
                with self.assertRaises(ValueError):
                    validate(candidate)


if __name__ == "__main__":
    unittest.main()
