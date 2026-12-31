"""Resolve one home instance against a provider snapshot, without loading any data."""

from copy import deepcopy
import math

from validate import ContractError, EXAMPLE_HOST, PRESENTATION, _check, _schema, validate

SNAPSHOT = _schema("snapshot.schema.json")


def validate_snapshot(snapshot):
    _check(SNAPSHOT, snapshot, "snapshot")
    seen = set()
    for item in snapshot.get("items", []):
        key = item["entry"] if "entry" in item else (item["sourceKey"], item["comicId"])
        if key in seen:
            raise ContractError(f"duplicate item {key}")
        seen.add(key)
        progress = item.get("progress")
        if progress and progress.get("maxPage") is not None and progress["page"] > progress["maxPage"]:
            raise ContractError("page exceeds maxPage")


def retry(snapshot):
    """Only a retryable failure can transition to retrying. The host schedules the work."""
    validate_snapshot(snapshot)
    if not snapshot.get("error", {}).get("retryable"):
        raise ContractError("snapshot cannot be retried")
    result = dict(snapshot, state="retrying")
    del result["error"]
    return result


def _layout(component, width, device):
    if type(width) not in (float, int) or width <= 0 or (isinstance(width, float) and not math.isfinite(width)):
        raise ContractError("expected positive logical window width")
    if not isinstance(device, str) or device not in PRESENTATION["navigation"]:
        raise ContractError(f"unknown input device {device}")
    # Same inclusive thresholds as ReVeneraBreakpoints.classify.
    index = 0 if width <= 600 else 1 if width <= 1300 else 2
    columns = component.get("columns", [1, 1, 1])
    if device == "pointer":
        columns = component.get("pointerColumns", columns)
    return {"widthClass": ("compact", "medium", "expanded")[index],
            "columns": columns[index], "navigation": PRESENTATION["navigation"][device]}


def check_binding(instance, kind, snapshot):
    validate_snapshot(snapshot)
    if snapshot["kind"] != kind or any(snapshot[k] != instance[k] for k in ("instanceId", "providerId")):
        raise ContractError("snapshot does not belong to this instance and provider")
    source = instance["sourceKey"]
    if source is not None and any(item.get("sourceKey") != source for item in snapshot.get("items", [])):
        raise ContractError("comic outside the selected source")


def plan(manifests, instance, snapshot, width, device, supported=EXAMPLE_HOST):
    """Produce a native presentation plan. A hidden instance needs no snapshot."""
    bindings = validate(manifests, {"layoutVersion": 2, "instances": [instance]}, supported)
    if instance["hidden"]:
        return None
    kind, view = bindings[instance["instanceId"]]
    check_binding(instance, kind, snapshot)
    if view is None:
        component = {"name": PRESENTATION["providers"][kind]["fallback"]}
    elif view in PRESENTATION["components"]:
        component = PRESENTATION["components"][view]
    else:
        raise ContractError(f"no presentation rule for {view}")
    return {"component": component["name"], "layout": _layout(component, width, device),
            "canRetry": snapshot.get("error", {}).get("retryable", False), "snapshot": deepcopy(snapshot)}
