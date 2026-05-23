import json
import pickle
import subprocess
import sys
import tempfile
import unittest
import zlib
from pathlib import Path
from types import SimpleNamespace

REPO = Path(__file__).resolve().parents[1]
SCRIPT = REPO / "src" / "main" / "resources" / "scripts" / "location_details.py"


class LocationDetailsTest(unittest.TestCase):
    def test_reads_checked_locations_from_current_json_save_format(self):
        multidata = {
            "slot_info": {1: SimpleNamespace(game="Manual_TestGame")},
            "locations": {1: {100: 0, 101: 0, 102: 0}},
            "datapackage": {
                "Manual_TestGame": {
                    "location_name_to_id": {
                        "Location A": 100,
                        "Location B": 101,
                        "Location C": 102,
                    }
                }
            },
        }
        save = {
            "formatVersion": 1,
            "state": {
                "type": "dict",
                "items": [
                    [
                        "location_checks",
                        {
                            "type": "dict",
                            "items": [
                                [
                                    {"type": "tuple", "items": [0, 1]},
                                    {"type": "set", "items": [101]},
                                ]
                            ],
                        },
                    ]
                ],
            },
            "tracker": {"players": []},
        }

        with tempfile.TemporaryDirectory() as temporary_directory:
            temporary_path = Path(temporary_directory)
            archipelago_dir = temporary_path / "archipelago"
            archipelago_dir.mkdir()
            # This subprocess stub only deserializes bytes created from this test's fixture.
            (archipelago_dir / "Utils.py").write_text(
                "import pickle\n\ndef restricted_loads(data):\n    return pickle.loads(data)\n",
                encoding="utf-8",
            )
            multidata_path = temporary_path / "game.archipelago"
            save_path = temporary_path / "game.json"
            multidata_path.write_bytes(b"\x03" + zlib.compress(pickle.dumps(multidata), 9))
            save_path.write_text(json.dumps(save), encoding="utf-8")

            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    str(archipelago_dir),
                    str(multidata_path),
                    str(save_path),
                    "1",
                ],
                capture_output=True,
                text=True,
                check=False,
            )

        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        output = json.loads(result.stdout.strip().splitlines()[-1])
        self.assertEqual(output["slot"], 1)
        self.assertEqual(output["game"], "Manual_TestGame")
        self.assertEqual(
            output["locations"],
            [
                {"id": 100, "name": "Location A", "checked": False},
                {"id": 101, "name": "Location B", "checked": True},
                {"id": 102, "name": "Location C", "checked": False},
            ],
        )


if __name__ == "__main__":
    unittest.main()
