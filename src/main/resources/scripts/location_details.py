"""Reads Archipelago multidata and save files, outputs per-slot location details as JSON."""
import json
import sys
import zlib

archipelago_dir = sys.argv[1]
multidata_path = sys.argv[2]
save_path = sys.argv[3]
target_slot = int(sys.argv[4])

sys.path.insert(0, archipelago_dir)
from Utils import restricted_loads

try:
    with open(multidata_path, "rb") as f:
        raw = f.read()
    multidata = restricted_loads(zlib.decompress(raw[1:]))
except Exception as e:
    print(json.dumps({"error": f"Failed to read multidata: {e}"}))
    sys.exit(1)

try:
    with open(save_path, "r", encoding="utf-8") as f:
        save = json.load(f)
    if type(save) is not dict or type(save.get("formatVersion")) is not int or save["formatVersion"] != 1:
        raise ValueError("Unsupported JSON save format")

    state = save.get("state")
    if type(state) is not dict or set(state) != {"type", "items"} or state.get("type") != "dict":
        raise ValueError("Invalid encoded save state")
    if type(state["items"]) is not list:
        raise ValueError("Invalid encoded save dictionary")

    encoded_location_checks = None
    for pair in state["items"]:
        if type(pair) is not list or len(pair) != 2:
            raise ValueError("Invalid encoded save dictionary entry")
        if pair[0] == "location_checks":
            if encoded_location_checks is not None:
                raise ValueError("Duplicate location_checks save key")
            encoded_location_checks = pair[1]

    if encoded_location_checks is None:
        raise ValueError("Missing location_checks save data")

    def decode_location_checks(value):
        if type(value) is not dict:
            raise ValueError("Invalid encoded location_checks")
        kind = value.get("type")
        if kind == "dict":
            if set(value) != {"type", "items"} or type(value["items"]) is not list:
                raise ValueError("Invalid encoded location_checks dictionary")
            result = {}
            for item in value["items"]:
                if type(item) is not list or len(item) != 2:
                    raise ValueError("Invalid encoded location_checks entry")
                key, checked = item
                if type(key) is not dict or key.get("type") != "tuple" or set(key) != {"type", "items"}:
                    raise ValueError("Invalid encoded location_checks key")
                if type(key["items"]) is not list:
                    raise ValueError("Invalid encoded location_checks key")
                decoded_key = tuple(key["items"])
                if decoded_key in result:
                    raise ValueError("Duplicate encoded location_checks key")
                if type(checked) is not dict or checked.get("type") != "set" or set(checked) != {"type", "items"}:
                    raise ValueError("Invalid encoded checked locations")
                if type(checked["items"]) is not list:
                    raise ValueError("Invalid encoded checked locations")
                result[decoded_key] = set(checked["items"])
            return result
        raise ValueError("Invalid encoded location_checks")

    checked_ids = decode_location_checks(encoded_location_checks).get((0, target_slot), set())
except Exception as e:
    print(json.dumps({"error": f"Failed to read save: {e}"}))
    sys.exit(1)

slot_info = multidata.get("slot_info", {})
slot_locations = multidata.get("locations", {}).get(target_slot, {})
datapackage = multidata.get("datapackage", {})

info = slot_info.get(target_slot)
if info is None:
    print(json.dumps({"error": f"Slot {target_slot} not found"}))
    sys.exit(1)

game = info.game

id_to_name = {}
game_data = datapackage.get(game, {})
for name, loc_id in game_data.get("location_name_to_id", {}).items():
    id_to_name[loc_id] = name

locations = []
for loc_id in sorted(slot_locations.keys()):
    locations.append({
        "id": int(loc_id),
        "name": id_to_name.get(loc_id, f"Location {loc_id}"),
        "checked": loc_id in checked_ids,
    })

print(json.dumps({
    "slot": target_slot,
    "game": game,
    "locations": locations,
}))
