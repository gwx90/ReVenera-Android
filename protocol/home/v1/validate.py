"""Check external manifests and, optionally, one device's instance references offline."""

import argparse
import json
from pathlib import Path

from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parent
DECLARATIONS = (("providers", "providerId"), ("components", "componentId"))
NO_LAYOUT = object()


class ContractError(ValueError):
    pass


def _unique_keys(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ContractError(f"duplicate JSON key {key!r}")
        result[key] = value
    return result


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=_unique_keys)


def _schema(name):
    schema = read_json(ROOT / name)
    Draft202012Validator.check_schema(schema)
    return Draft202012Validator(schema)


MANIFEST = _schema("manifest.schema.json")
LAYOUT = _schema("layout.schema.json")
PRESENTATION = read_json(ROOT / "presentation.json")
ACTIONS = read_json(ROOT / "actions.json")
EXAMPLE_HOST = frozenset(PRESENTATION["providers"]) | frozenset(PRESENTATION["components"])


def _check(validator, document, label):
    error = next(validator.iter_errors(document), None)
    if error:
        raise ContractError(f"{label} {error.json_path}: {error.message}")


def validate(manifests, layout=NO_LAYOUT, supported=EXAMPLE_HOST):
    """Return each instance's (data, view) capabilities. A missing optional view resolves to None."""
    catalog = {}
    ids = set()
    for index, manifest in enumerate(manifests):
        _check(MANIFEST, manifest, f"manifest[{index}]")
        plugin = manifest["pluginId"]
        if plugin in ids:
            raise ContractError(f"duplicate pluginId {plugin}")
        ids.add(plugin)
        required = set(manifest["requiredCapabilities"])
        optional = set(manifest.get("optionalCapabilities", []))
        if required & optional:
            raise ContractError(f"{plugin}: both required and optional: {sorted(required & optional)}")
        if required - supported:
            raise ContractError(f"{plugin}: unsupported required capabilities: {sorted(required - supported)}")

        declared = required | optional
        catalog[plugin] = {}
        for collection, key in DECLARATIONS:
            entries = {}
            for entry in manifest[collection]:
                identity, capability = entry[key], entry["capability"]
                if identity.rpartition(".")[0] != plugin:
                    raise ContractError(f"{key} {identity} does not belong to {plugin}")
                if identity in ids:
                    raise ContractError(f"duplicate {key} {identity}")
                if capability not in declared:
                    raise ContractError(f"{identity}: undeclared capability {capability}")
                allowed = ACTIONS.get(capability, {}).get("actions", [])
                if set(entry.get("actions", ())).difference(allowed):
                    raise ContractError(f"{identity}: action not registered for {capability}")
                ids.add(identity)
                entries[identity] = capability
            catalog[plugin][key] = entries

    if layout is NO_LAYOUT:
        return
    _check(LAYOUT, layout, "layout")
    bindings = {}
    for item in layout["instances"]:
        instance, plugin = item["instanceId"], item["pluginId"]
        if instance in bindings:
            raise ContractError(f"duplicate instanceId {instance}")
        if plugin not in catalog:
            raise ContractError(f"{instance}: missing pluginId {plugin}")
        try:
            kind = catalog[plugin]["providerId"][item["providerId"]]
            view = catalog[plugin]["componentId"][item["componentId"]]
        except KeyError as error:
            raise ContractError(f"{instance}: unknown declaration {error} in {plugin}") from error
        if kind not in supported:
            raise ContractError(f"{instance}: unavailable capability {kind}")
        component = PRESENTATION["components"].get(view)
        if component and kind not in component["accepts"]:
            raise ContractError(f"{instance}: {view} cannot display {kind}")
        # All required capabilities were checked above. Only the view can fall back.
        bindings[instance] = (kind, view if view in supported else None)
    return bindings


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifests", type=Path, nargs="+")
    parser.add_argument("--layout", type=Path)
    args = parser.parse_args()
    try:
        validate([read_json(path) for path in args.manifests],
                 read_json(args.layout) if args.layout else NO_LAYOUT)
    except (ValueError, OSError) as error:
        parser.error(str(error))
    print("Home contract OK")
