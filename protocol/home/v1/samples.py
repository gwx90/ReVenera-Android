"""Offline P4 reference host. Only the two bundled examples are read, never installed."""

import argparse
from io import BytesIO
import json
from pathlib import Path
from zipfile import ZipFile, ZipInfo

from actions import ActionHost, Permission
from presentation import plan
from validate import ContractError, EXAMPLE_HOST, read_json, validate

ROOT = Path(__file__).with_name("samples")
PACKAGES = {
    "continue-reading.rvp": ROOT / "continue-reading.json",
    "weekly-ranking.rvp": ROOT.parent / "examples" / "manifest.json",
}
ERRORS = {"missing-source": "未找到该漫画源", "no-week": "该源没有周榜", "denied": "未授权"}


def bundle(source):
    manifest = read_json(source)
    validate([manifest])
    return zip_files({"manifest.json": json.dumps(manifest, ensure_ascii=False, sort_keys=True, indent=2) + "\n"})


def zip_files(files):
    """Store fixed timestamps, permissions and entry order on every host."""
    output = BytesIO()
    with ZipFile(output, "w") as archive:
        for name, content in sorted(files.items()):
            entry = ZipInfo(name)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, content)
    return output.getvalue()


def samples():
    return read_json(ROOT / "cases.json")


def _rejected(reason):
    return dict(state="error", error=reason, commands=[], items=[], query=None)


def _panel(manifests, instance, kind, data, grants, supported, request):
    host = ActionHost(manifests, instance, request, grants)
    identity = dict(instanceId=instance["instanceId"], providerId=instance["providerId"])
    event = dict(identity, requestId=request)
    source = instance["sourceKey"]
    query = error = None
    items = []
    try:
        host.authorize_load(request)
    except ContractError:
        error = "denied"
    else:
        if kind == "data.recent-reading":
            items = data["history"]
        else:
            periods = data["sources"].get(source)
            if periods is None:
                error = "missing-source"
            elif "week" not in periods:
                error = "no-week"
            else:
                query = host.dispatch(dict(event, action="query-ranking", sourceKey=source))
                if query["filters"].get("period") != ["week"]:
                    raise ContractError("expected a weekly query")
                items = periods["week"]

    snapshot = dict(identity, kind=kind, state="empty")
    if error:
        snapshot.update(state="error", error=dict(code=error, message=ERRORS[error], retryable=False))
    elif items:
        snapshot.update(state="ready", items=items)
    if not error:
        host.accept(request, snapshot)
    view = plan(manifests, instance, snapshot, 440, "keyboard", supported)
    # Replay a click on each displayed row. The host alone supplies title, chapter and page.
    commands = []
    for item in view["snapshot"].get("items", []):
        action = "resume" if kind == "data.recent-reading" else "open-details"
        commands.append(host.dispatch(dict(event, action=action, sourceKey=item["sourceKey"], comicId=item["comicId"])))
    return dict(component=view["component"], sourceKey=source, state=snapshot["state"],
                error=error, query=query, items=items, commands=commands)


def run(case, root=ROOT):
    manifests = []
    rejected = set()
    for name in PACKAGES:
        with ZipFile(root / name) as archive:
            manifest = json.loads(archive.read("manifest.json"))
        if name == "weekly-ranking.rvp" and "manifestVersion" in case:
            manifest["manifestVersion"] = case["manifestVersion"]
        try:
            validate([manifest])
        except ContractError:
            if manifest["manifestVersion"] <= 1:
                raise
            rejected.add(manifest["pluginId"])
        else:
            manifests.append(manifest)
    layout = read_json(root / "layout.json")
    for instance in layout["instances"]:
        instance.update(case.get("instances", {}).get(instance["instanceId"], {}))
    if "layoutVersion" in case:
        layout["layoutVersion"] = case["layoutVersion"]
    supported = EXAMPLE_HOST.difference(case.get("unsupported", []))
    # Exclude incompatible packages from resolution only. Preserve the device's layout and positions.
    compatible = [i for i in layout["instances"] if i["pluginId"] not in rejected]
    try:
        bindings = validate(manifests, dict(layout, instances=compatible), supported)
    except ContractError:
        if layout["layoutVersion"] > 2:
            return {"host": _rejected("future-layout")}
        raise

    data = read_json(root / "host.json")
    data["sources"].update(case.get("sources", {}))
    if "history" in case:
        data["history"] = case["history"]
    grants = {Permission(g["pluginId"], g["version"], g["instanceId"], g["providerId"], g["name"], g["sourceKey"])
              for g in data["grants"] + case.get("grant", []) if g["instanceId"] not in case.get("deny", [])}
    panels = {}
    for instance in layout["instances"]:
        if instance["hidden"]:
            continue
        key = instance["instanceId"]
        if instance["pluginId"] in rejected:
            panels[key] = dict(_rejected("future-manifest"), sourceKey=instance["sourceKey"])
        else:
            panels[key] = _panel(manifests, instance, bindings[key][0], data, grants, supported, case["id"] + "." + key)
    return panels


def preview(cases):
    # Only pass the resolved view and commands into the page, never the host's grant table.
    data = [dict(id=c["id"], label=c["label"], panels=run(c)) for c in cases]
    payload = json.dumps(data, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
    return (ROOT / "preview.html.in").read_text(encoding="utf-8").replace("__SAMPLES__", payload)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    cases = {c["id"]: c for c in samples()}
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--pack", action="store_true", help="rebuild both example archives")
    mode.add_argument("--preview", type=Path, help="write a standalone interactive HTML preview")
    mode.add_argument("--case", choices=cases, default="home")
    args = parser.parse_args()
    if args.pack:
        for filename, path in PACKAGES.items():
            (ROOT / filename).write_bytes(bundle(path))
    elif args.preview:
        args.preview.parent.mkdir(parents=True, exist_ok=True)
        args.preview.write_text(preview(cases.values()), encoding="utf-8")
    else:
        print(json.dumps(run(cases[args.case]), ensure_ascii=False, indent=2))
