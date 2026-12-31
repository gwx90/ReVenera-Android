"""Offline host for v1 actions. Only the host owns grants, current items and chapter order."""
from copy import deepcopy
from typing import NamedTuple, Optional

from presentation import check_binding
from validate import ACTIONS, ContractError, _check, _schema, validate

ACTION = _schema("action.schema.json")


class Permission(NamedTuple):
    plugin_id: str
    version: str
    instance_id: str
    provider_id: str
    name: str
    source_key: Optional[str]


def _position(progress, chapters):
    """The host supplies an ordered flat ID list or an ordered list of groups, for this book."""
    chapter = progress.get("chapterId")
    group = progress.get("chapterGroup")
    episode = int(progress["episode"])
    single_volume = chapters == [] and chapter is None and group is None and episode == 1
    if chapters is not None and not single_volume:
        if not isinstance(chapters, list):
            raise ContractError("invalid chapter directory")
        grouped = bool(chapters) and isinstance(chapters[0], list)
        groups = chapters if grouped else [chapters]
        if any(not isinstance(ids, list) or any(not isinstance(i, str) or not i.strip() for i in ids)
               for ids in groups):
            raise ContractError("invalid chapter directory")
        positions = [(g if grouped else None, e, key)
                     for g, ids in enumerate(groups, 1) for e, key in enumerate(ids, 1)]
        if chapter is not None:
            matches = [p for p in positions if p[2] == chapter]
            if len(matches) > 1:
                matches = [p for p in matches if p[0] == group]
        elif group is None:
            # Legacy ungrouped ordinals refer to the whole catalog, in source order.
            matches = positions[episode - 1:episode]
        else:
            matches = [p for p in positions if p[:2] == (group, episode)]
        if len(matches) != 1:
            raise ContractError("missing or ambiguous chapter")
        group, episode, chapter = matches[0]
    return dict(chapterId=chapter, chapterGroup=group, episode=episode, page=progress["page"])


class ActionHost:
    """One visible instance. Rebind on configuration changes and supply a fresh request ID per load."""

    def __init__(self, manifests, instance, request_id, grants):
        bindings = validate(manifests, {"layoutVersion": 2, "instances": [instance]})
        if instance["hidden"]:
            raise ContractError("hidden instance")
        self._instance = deepcopy(instance)
        self._kind, _ = bindings[instance["instanceId"]]
        manifest = next(m for m in manifests if m["pluginId"] == instance["pluginId"])
        provider = next(p for p in manifest["providers"] if p["providerId"] == instance["providerId"])
        self._actions = frozenset(provider.get("actions", ()))
        source = instance["sourceKey"]
        if self._kind == "data.source-ranking" and source is None:
            raise ContractError("ranking requires a specific source")
        self.permission = Permission(manifest["pluginId"], manifest["pluginVersion"], instance["instanceId"],
                                     provider["providerId"], ACTIONS[self._kind]["permission"], source)
        self._grants = grants
        self._issued = set()
        self.refresh(request_id)

    def refresh(self, request_id):
        if not isinstance(request_id, str) or not request_id.strip() or request_id in self._issued:
            raise ContractError("expected a fresh request ID")
        self._issued.add(request_id)
        self._request_id = request_id
        self._items = []

    def authorize_load(self, request_id):
        """Check immediately before accessing a provider, again on delivery and on each action."""
        if request_id != self._request_id:
            raise ContractError("stale request")
        if self.permission not in self._grants:
            raise ContractError("permission denied")

    def accept(self, request_id, snapshot):
        self.authorize_load(request_id)
        check_binding(self._instance, self._kind, snapshot)
        self._items = deepcopy(snapshot.get("items", []))

    def dispatch(self, event, *, editing=False, chapters=None):
        """Return a host command without doing navigation, storage or network I/O."""
        _check(ACTION, event, "action")
        self.authorize_load(event["requestId"])
        if editing or any(event[key] != self._instance[key] for key in ("instanceId", "providerId")):
            raise ContractError("instance unavailable")
        action = event["action"]
        if action not in self._actions:
            raise ContractError("undeclared action")
        if action == "query-ranking":
            if event["sourceKey"] != self._instance["sourceKey"]:
                raise ContractError("wrong ranking source")
            return dict(action=action, sourceKey=self._instance["sourceKey"],
                        filters=deepcopy(self._instance["filters"]), sort=deepcopy(self._instance["sort"]))
        if action == "open-shortcut":
            if not any(item["entry"] == event["entry"] for item in self._items):
                raise ContractError("shortcut unavailable")
            return dict(action=action, entry=event["entry"])
        key = event["sourceKey"], event["comicId"]
        book = next((item for item in self._items if (item["sourceKey"], item["comicId"]) == key), None)
        if book is None:
            raise ContractError("comic unavailable")
        target = dict(action=action, sourceKey=book["sourceKey"], comicId=book["comicId"])
        if action == "open-details":
            return dict(target, title=book["title"], cover=book.get("cover"))
        if action == "resume":
            return dict(target, **_position(book["progress"], chapters))
        raise ContractError("unhandled action")
