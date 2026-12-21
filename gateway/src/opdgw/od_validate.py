"""The shapes the Open Design proxy accepts and returns.

``_validate_*`` turns a request body into the exact fields the daemon may receive and refuses the
rest. ``_project_*`` reduces a daemon answer to the fields a phone may see.
"""

from __future__ import annotations

import math
import re
import urllib.parse
from collections.abc import Callable
from typing import TYPE_CHECKING, Any

from .errors import GatewayError
from .od_common import (
    _CONTROL,
    _DESIGN_SYSTEM_ID_PATTERN,
    _ID_PATTERN,
    _bad_request,
    _is_project_relative_path,
    _project_relative_path,
    _safe_id,
    _upstream_invalid,
    _version_id,
)
from .od_scrub import _sanitize_message, _scrub_url

if TYPE_CHECKING:
    from .od import OpenDesign

#: Feedback reason codes accepted by the daemon (`routes/chat.ts`).
_FEEDBACK_REASON_CODES = frozenset(
    {
        "matched_request",
        "strong_visual",
        "useful_structure",
        "easy_to_continue",
        "followed_design_system",
        "missed_request",
        "weak_visual",
        "could_not_run",
        "too_slow",
        "incomplete_output",
        "hard_to_use",
        "missed_design_system",
        "other",
    }
)
_FEEDBACK_FORBIDDEN_KEYS = ("projectId", "conversationId", "assistantMessageId")

#: Template catalogs whose list responses must never carry a prompt or template body.
_TEMPLATE_LIST_KEYS = {
    "templates": "templates",
    "designTemplates": "designTemplates",
    "promptTemplates": "promptTemplates",
}
_TEMPLATE_BODY_KEYS = frozenset({"body", "files", "html", "prompt"})


def _template_list(payload: dict[str, Any], key: str) -> dict[str, Any]:
    items = payload.get(key)
    if not isinstance(items, list):
        return payload
    projected = dict(payload)
    projected[key] = [
        {
            name: value
            for name, value in item.items()
            if name not in _TEMPLATE_BODY_KEYS
        }
        if isinstance(item, dict)
        else item
        for item in items
    ]
    return projected


_APP_CONFIG_SAFE_KEYS = (
    "privacyDecisionAt",
    "agentId",
    "customInstructions",
    "odNextStrategyMode",
)
_APP_CONFIG_UPDATE_KEYS = frozenset(
    {"telemetry", "customInstructions", "privacyDecisionAt"}
)
_APP_CONFIG_TELEMETRY_KEYS = ("metrics", "content")
_MEMORY_ENTRY_TYPES = frozenset(
    {"profile", "user", "feedback", "project", "reference", "rule"}
)
_MEMORY_UPDATE_KEYS = frozenset({"type", "name", "description", "body"})
_PROJECT_UPDATE_KEYS = frozenset({"name", "designSystemId", "skillId"})
_PROJECT_FILE_RENAME_KEYS = frozenset({"from", "to"})
_PROJECT_FOLDER_CREATE_KEYS = frozenset({"name"})
_PROJECT_FOLDER_DELETE_KEYS = frozenset({"path"})
_PROJECT_FILE_CREATE_KEYS = frozenset(
    {
        "name",
        "content",
        "encoding",
        "overwrite",
        "versionLabel",
        "versionPrompt",
        "parentVersionId",
        "versionSource",
        "source",
        "artifact",
        "artifactManifest",
    }
)
_ARCHIVE_BATCH_KEYS = frozenset({"files"})
_TABS_UPDATE_KEYS = frozenset({"tabs", "active", "browserTabs"})
_BROWSER_TAB_KEYS = frozenset(
    {"id", "label", "title", "url", "iconUrl", "insertAfter"}
)
_CREATE_CONVERSATION_KEYS = frozenset(
    {
        "title",
        "sessionMode",
        "seedFromConversationId",
        "forkAfterMessageId",
        "seedMessages",
        "forkFallbackMessage",
        "forkFallbackPredecessorMessageId",
    }
)
_UPDATE_CONVERSATION_KEYS = frozenset({"title", "sessionMode"})
_FORK_FALLBACK_KEYS = frozenset({"id", "role", "content"})

_SESSION_MODES = frozenset({"design", "chat", "plan"})
_FILE_VERSION_SOURCES = frozenset({"ai", "manual", "restore"})
_FEEDBACK_KEYS = frozenset({"rating", "reasonCodes", "hasCustomReason", "customReason"})
_STEER_KEYS = frozenset({"text"})
_RESTORE_VERSION_KEYS = frozenset({"prompt"})

_VELA_AUTH_STAGE_RE = re.compile(r"^[A-Za-z0-9_.:-]{1,64}$")


def _unknown_fields_error(what: str, unknown: list[str]) -> GatewayError:
    fields = _sanitize_message(", ".join(unknown))
    return _bad_request(f"{what} does not accept field(s): {fields}")


def _project_app_config(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("config"), dict):
        raise _upstream_invalid("Open Design app-config response is invalid")
    config = payload["config"]
    projected: dict[str, Any] = {}
    telemetry = config.get("telemetry")
    if isinstance(telemetry, dict):
        projected["telemetry"] = {
            key: telemetry[key]
            for key in _APP_CONFIG_TELEMETRY_KEYS
            if isinstance(telemetry.get(key), bool)
        }
    for key in _APP_CONFIG_SAFE_KEYS:
        if key not in config:
            continue
        value = config[key]
        if value is None or (
            isinstance(value, (str, int, float)) and not isinstance(value, bool)
        ):
            projected[key] = value
    return {"config": projected}


def _check_app_config_telemetry(value: Any) -> dict[str, bool]:
    if not isinstance(value, dict):
        raise _bad_request("app-config telemetry must be a JSON object")
    unknown = sorted(set(value) - set(_APP_CONFIG_TELEMETRY_KEYS))
    if unknown:
        raise _unknown_fields_error("app-config telemetry", unknown)
    cleaned: dict[str, bool] = {}
    for key in _APP_CONFIG_TELEMETRY_KEYS:
        if key not in value:
            continue
        if not isinstance(value[key], bool):
            raise _bad_request(f"app-config telemetry.{key} must be a boolean")
        cleaned[key] = value[key]
    return cleaned


def _validate_app_config_update(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _APP_CONFIG_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("app-config", unknown)
    forwarded: dict[str, Any] = {}
    if "telemetry" in data:
        forwarded["telemetry"] = _check_app_config_telemetry(data["telemetry"])
    if "customInstructions" in data:
        value = data["customInstructions"]
        if not isinstance(value, str) or len(value) > 16000:
            raise _bad_request(
                "app-config customInstructions must be a string of at most 16000 characters"
            )
        forwarded["customInstructions"] = value
    if "privacyDecisionAt" in data:
        value = data["privacyDecisionAt"]
        if isinstance(value, str):
            valid = len(value) <= 64
        elif isinstance(value, bool):
            valid = False
        elif isinstance(value, int):
            valid = abs(value) < 10**64
        elif isinstance(value, float):
            valid = math.isfinite(value) and abs(value) < 1e64
        else:
            valid = False
        if not valid:
            raise _bad_request(
                "app-config privacyDecisionAt must be a string or number of at most 64"
            )
        forwarded["privacyDecisionAt"] = value
    return forwarded


def _project_vela_status(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design vela status response is invalid")
    projected: dict[str, Any] = {}
    for key in ("loggedIn", "loginInFlight"):
        if isinstance(payload.get(key), bool):
            projected[key] = payload[key]
    if "sessionState" in payload and (
        payload["sessionState"] is None or isinstance(payload["sessionState"], str)
    ):
        projected["sessionState"] = payload["sessionState"]
    if "profile" in payload and (
        payload["profile"] is None or isinstance(payload["profile"], str)
    ):
        projected["profile"] = payload["profile"]
    if "user" in payload:
        user = payload["user"]
        if user is None:
            projected["user"] = None
        elif isinstance(user, dict):
            projected["user"] = {
                key: user[key]
                for key in ("plan", "balanceUsd")
                if key in user
                and (
                    user[key] is None
                    or isinstance(user[key], (str, int, float))
                )
            }
    if "account" in payload:
        account = payload["account"]
        if account is None:
            projected["account"] = None
        elif isinstance(account, dict):
            projected["account"] = {
                key: account[key]
                for key in ("plan", "balanceUsd")
                if key in account
                and (
                    account[key] is None
                    or isinstance(account[key], (str, int, float))
                )
            }
    stages = payload.get("authStages")
    if isinstance(stages, list):
        safe_stages: list[str] = []
        for stage in stages:
            if isinstance(stage, dict):
                stage = stage.get("stage")
            if isinstance(stage, str) and _VELA_AUTH_STAGE_RE.fullmatch(stage):
                safe_stages.append(stage)
        if safe_stages:
            projected["authStages"] = safe_stages
    if "loginError" in payload:
        error = payload["loginError"]
        if isinstance(error, str):
            projected["loginError"] = _sanitize_message(
                error, od._token, od.daemon_url
            )
        elif error is None:
            projected["loginError"] = None
    return projected


def _project_media_config(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design media config response is invalid")
    providers_out: dict[str, Any] = {}
    providers = payload.get("providers")
    if isinstance(providers, dict):
        for provider_id, entry in providers.items():
            if not isinstance(provider_id, str) or not isinstance(entry, dict):
                continue
            projected: dict[str, Any] = {}
            if isinstance(entry.get("configured"), bool):
                projected["configured"] = entry["configured"]
            if isinstance(entry.get("source"), str):
                projected["source"] = entry["source"]
            if isinstance(entry.get("apiKeyTail"), str):
                projected["apiKeyTail"] = entry["apiKeyTail"]
            if isinstance(entry.get("baseUrl"), str):
                projected["baseUrl"] = _scrub_url(entry["baseUrl"])
            if isinstance(entry.get("model"), str):
                projected["model"] = entry["model"]
            providers_out[provider_id] = projected
    aliases = payload.get("aliases")
    aliases_out = {
        key: aliases[key]
        if isinstance(aliases, dict) and isinstance(aliases.get(key), dict)
        else {}
        for key in ("effective", "env", "stored")
    }
    return {"providers": providers_out, "aliases": aliases_out}


def _project_orbit_status(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict):
        raise _upstream_invalid("Open Design orbit status response is invalid")
    config_in = payload.get("config")
    config_out: dict[str, Any] = {}
    if isinstance(config_in, dict):
        for key in ("enabled", "time", "templateSkillId"):
            if key in config_in and (
                config_in[key] is None or isinstance(config_in[key], (str, bool))
            ):
                config_out[key] = config_in[key]
    out: dict[str, Any] = {"config": config_out}
    for key in ("running", "nextRunAt", "lastRun", "lastRunsByTemplate"):
        if key in payload:
            out[key] = payload[key]
    return out


def _project_connector_statuses(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("statuses"), dict):
        return payload
    cleaned: dict[str, Any] = {}
    for connector_id, status in payload["statuses"].items():
        if not isinstance(connector_id, str):
            continue
        if isinstance(status, dict):
            item = dict(status)
            if isinstance(item.get("lastError"), str):
                item["lastError"] = _sanitize_message(
                    item["lastError"], od._token, od.daemon_url
                )
            cleaned[connector_id] = item
        else:
            cleaned[connector_id] = status
    projected = dict(payload)
    projected["statuses"] = cleaned
    return projected


def _project_connectors(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(
        payload.get("connectors"), list
    ):
        raise _upstream_invalid("Open Design connector list response is invalid")
    connectors: list[dict[str, Any]] = []
    for item in payload["connectors"]:
        if not isinstance(item, dict):
            continue
        projected: dict[str, Any] = {}
        for key in ("id", "name", "provider", "category", "status"):
            if isinstance(item.get(key), str):
                projected[key] = item[key]
        if isinstance(item.get("description"), str):
            projected["description"] = item["description"]
        tools = item.get("tools")
        if isinstance(tools, list):
            projected["toolCount"] = len(tools)
        elif isinstance(item.get("toolCount"), int) and not isinstance(
            item.get("toolCount"), bool
        ):
            projected["toolCount"] = item["toolCount"]
        else:
            projected["toolCount"] = 0
        if isinstance(item.get("accountLabel"), str):
            projected["accountLabel"] = item["accountLabel"]
        if isinstance(item.get("lastError"), str):
            projected["lastError"] = _sanitize_message(
                item["lastError"], od._token, od.daemon_url
            )
        connectors.append(projected)
    return {"connectors": connectors}


def _project_mcp_servers(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("servers"), list):
        raise _upstream_invalid("Open Design MCP server response is invalid")
    servers: list[dict[str, Any]] = []
    for item in payload["servers"]:
        if not isinstance(item, dict):
            continue
        projected: dict[str, Any] = {}
        for key in ("id", "label", "templateId", "transport", "authMode"):
            if isinstance(item.get(key), str):
                projected[key] = item[key]
        if isinstance(item.get("enabled"), bool):
            projected["enabled"] = item["enabled"]
        if isinstance(item.get("url"), str):
            projected["url"] = _scrub_url(item["url"])
        servers.append(projected)
    return {"servers": servers}


def _drop_key_recursive(value: Any, key: str) -> Any:
    if isinstance(value, dict):
        return {
            name: _drop_key_recursive(item, key)
            for name, item in value.items()
            if isinstance(name, str) and name.lower() != key
        }
    if isinstance(value, list):
        return [_drop_key_recursive(item, key) for item in value]
    return value


def _project_memory(payload: Any, od: OpenDesign) -> Any:
    return _drop_key_recursive(payload, "rootdir")


def _validate_memory_update(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _MEMORY_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("memory entry", unknown)
    entry_type = data.get("type")
    if not isinstance(entry_type, str) or entry_type not in _MEMORY_ENTRY_TYPES:
        raise _bad_request(
            "memory entry type must be one of "
            + ", ".join(sorted(_MEMORY_ENTRY_TYPES))
        )
    name = data.get("name")
    if not isinstance(name, str) or not name.strip() or len(name) > 200:
        raise _bad_request(
            "memory entry name must be a non-empty string of at most 200 characters"
        )
    forwarded: dict[str, Any] = {"type": entry_type, "name": name}
    if "description" in data:
        description = data["description"]
        if not isinstance(description, str) or len(description) > 2000:
            raise _bad_request(
                "memory entry description must be a string of at most 2000 characters"
            )
        forwarded["description"] = description
    if "body" in data:
        body = data["body"]
        if not isinstance(body, str):
            raise _bad_request("memory entry body must be a string")
        forwarded["body"] = body
    return forwarded


def _project_binding_id(value: Any, field: str, *, allow_colon: bool) -> str | None:
    if value is None or value == "":
        return None
    pattern = _DESIGN_SYSTEM_ID_PATTERN if allow_colon else _ID_PATTERN
    if (
        not isinstance(value, str)
        or not 1 <= len(value) <= 128
        or any(part.strip(".") == "" for part in value.split(":"))
        or not pattern.fullmatch(value)
    ):
        raise _bad_request(f"project {field} must be a valid id or null")
    return value


def _validate_project_update(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project update", unknown)
    if not data:
        raise _bad_request("project update requires name, designSystemId or skillId")
    forwarded: dict[str, Any] = {}
    if "name" in data:
        name = data["name"]
        if not isinstance(name, str):
            raise _bad_request(
                "project name must be a non-empty string of at most 200 characters"
            )
        trimmed = name.strip()
        if not trimmed or len(trimmed) > 200:
            raise _bad_request(
                "project name must be a non-empty string of at most 200 characters"
            )
        forwarded["name"] = trimmed
    if "designSystemId" in data:
        forwarded["designSystemId"] = _project_binding_id(
            data["designSystemId"], "designSystemId", allow_colon=True
        )
    if "skillId" in data:
        forwarded["skillId"] = _project_binding_id(
            data["skillId"], "skillId", allow_colon=False
        )
    return forwarded


def _validate_project_file_rename(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FILE_RENAME_KEYS)
    if unknown:
        raise _unknown_fields_error("project file rename", unknown)
    if "from" not in data or "to" not in data:
        raise _bad_request("project file rename requires from and to")
    return {
        "from": _project_relative_path(data["from"]),
        "to": _project_relative_path(data["to"]),
    }


def _validate_project_folder_create(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FOLDER_CREATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project folder", unknown)
    name = data.get("name")
    if not isinstance(name, str) or not name.strip() or not _is_project_relative_path(name):
        raise _bad_request(
            'project folder name must be a project-relative path without "." or ".." segments'
        )
    return {"name": name}


def _validate_project_folder_delete(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FOLDER_DELETE_KEYS)
    if unknown:
        raise _unknown_fields_error("project folder delete", unknown)
    if "path" not in data:
        raise _bad_request("project folder delete requires path")
    return {"path": _project_relative_path(data["path"])}


def _validate_project_file_create(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _PROJECT_FILE_CREATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project file", unknown)
    name = _project_relative_path(data.get("name"))
    content = data.get("content")
    if not isinstance(content, str):
        raise _bad_request("project file requires name and content")
    forwarded: dict[str, Any] = {"name": name, "content": content}
    if "encoding" in data and data["encoding"] is not None:
        if data["encoding"] != "base64":
            raise _bad_request("project file encoding must be base64 when present")
        forwarded["encoding"] = "base64"
    for key in ("overwrite", "artifact"):
        if key in data:
            if not isinstance(data[key], bool):
                raise _bad_request(f"project file {key} must be a boolean")
            forwarded[key] = data[key]
    if "artifactManifest" in data and data["artifactManifest"] is not None:
        if not isinstance(data["artifactManifest"], dict):
            raise _bad_request("project file artifactManifest must be a JSON object")
        forwarded["artifactManifest"] = data["artifactManifest"]
    if data.get("versionLabel") is not None:
        value = data["versionLabel"]
        if not isinstance(value, str) or len(value) > 512:
            raise _bad_request(
                "project file versionLabel must be a string of at most 512 characters"
            )
        forwarded["versionLabel"] = value
    if data.get("versionPrompt") is not None:
        value = data["versionPrompt"]
        if not isinstance(value, str) or len(value) > 16384:
            raise _bad_request(
                "project file versionPrompt must be a string of at most 16384 characters"
            )
        forwarded["versionPrompt"] = value
    if data.get("parentVersionId") is not None:
        forwarded["parentVersionId"] = _version_id(data["parentVersionId"])
    for key in ("versionSource", "source"):
        if data.get(key) is not None:
            value = data[key]
            if not isinstance(value, str) or value not in _FILE_VERSION_SOURCES:
                raise _bad_request(
                    "project file version source must be one of ai, manual, restore"
                )
            forwarded[key] = value
    return forwarded


def _validate_archive_batch(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _ARCHIVE_BATCH_KEYS)
    if unknown:
        raise _unknown_fields_error("archive batch", unknown)
    files = data.get("files")
    if not isinstance(files, list) or not files:
        raise _bad_request("archive batch files must be a non-empty array")
    if len(files) > 512:
        raise _bad_request("archive batch accepts at most 512 files")
    return {"files": [_project_relative_path(item) for item in files]}


def _safe_tab_string(value: Any, what: str) -> str:
    if (
        not isinstance(value, str)
        or not 1 <= len(value) <= 512
        or _CONTROL.search(value)
    ):
        raise _bad_request(
            f"{what} must be a non-empty string of at most 512 characters"
        )
    if (
        value.startswith(("/", "~", "//"))
        or "\\" in value
        or "://" in value
        or re.match(r"^[A-Za-z]:", value)
        or any(segment == ".." for segment in value.split("/"))
        or re.search(r"%(?:2f|5c)", value, re.IGNORECASE)
    ):
        raise _bad_request(f"{what} must not be an absolute or host path")
    return value


def _tab_url(value: Any, what: str, *, limit: int = 2048) -> str:
    if not isinstance(value, str) or not value.strip():
        raise _bad_request(f"{what} must be an absolute http(s) URL")
    trimmed = value.strip()
    if len(trimmed) > limit or _CONTROL.search(trimmed):
        raise _bad_request(f"{what} must be an absolute http(s) URL")
    try:
        parsed = urllib.parse.urlsplit(trimmed)
    except ValueError:
        raise _bad_request(f"{what} must be an absolute http(s) URL") from None
    if parsed.scheme not in {"http", "https"} or not parsed.netloc:
        raise _bad_request(f"{what} must be an absolute http(s) URL")
    return urllib.parse.urlunsplit(parsed)


def _validate_browser_tabs(raw: Any) -> list[dict[str, Any]]:
    if not isinstance(raw, list) or len(raw) > 32:
        raise _bad_request("browserTabs must be an array of at most 32 objects")
    cleaned: list[dict[str, Any]] = []
    for entry in raw:
        if not isinstance(entry, dict):
            raise _bad_request("each browserTabs entry must be a JSON object")
        unknown = sorted(set(entry) - _BROWSER_TAB_KEYS)
        if unknown:
            raise _unknown_fields_error("browser tab", unknown)
        identifier = entry.get("id")
        label = entry.get("label")
        if (
            not isinstance(identifier, str)
            or not identifier.strip()
            or len(identifier) > 128
            or _CONTROL.search(identifier)
        ):
            raise _bad_request("browser tab id must be a non-empty string of at most 128 characters")
        if (
            not isinstance(label, str)
            or not label.strip()
            or len(label) > 512
            or _CONTROL.search(label)
        ):
            raise _bad_request(
                "browser tab label must be a non-empty string of at most 512 characters"
            )
        item: dict[str, Any] = {"id": identifier, "label": label}
        if "title" in entry:
            title = entry["title"]
            if (
                not isinstance(title, str)
                or not title.strip()
                or len(title) > 512
                or _CONTROL.search(title)
            ):
                raise _bad_request(
                    "browser tab title must be a non-empty string of at most 512 characters"
                )
            item["title"] = title
        if "url" in entry:
            item["url"] = _tab_url(entry["url"], "browser tab url")
        if "iconUrl" in entry:
            item["iconUrl"] = _tab_url(entry["iconUrl"], "browser tab iconUrl")
        if "insertAfter" in entry:
            insert_after = entry["insertAfter"]
            if insert_after is not None:
                if (
                    not isinstance(insert_after, str)
                    or len(insert_after) > 128
                    or _CONTROL.search(insert_after)
                ):
                    raise _bad_request(
                        "browser tab insertAfter must be a tab id or null"
                    )
            item["insertAfter"] = insert_after
        cleaned.append(item)
    return cleaned


def _validate_update_tabs(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _TABS_UPDATE_KEYS)
    if unknown:
        raise _unknown_fields_error("project tabs", unknown)
    forwarded: dict[str, Any] = {}
    if "tabs" in data:
        tabs = data["tabs"]
        if not isinstance(tabs, list) or len(tabs) > 64:
            raise _bad_request("tabs must be an array of at most 64 strings")
        forwarded["tabs"] = [_safe_tab_string(item, "tab") for item in tabs]
    if "active" in data:
        active = data["active"]
        if active is None:
            forwarded["active"] = None
        else:
            forwarded["active"] = _safe_tab_string(active, "active tab")
    if "browserTabs" in data:
        forwarded["browserTabs"] = _validate_browser_tabs(data["browserTabs"])
    return forwarded


def _validate_create_conversation(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _CREATE_CONVERSATION_KEYS)
    if unknown:
        raise _unknown_fields_error("conversation", unknown)
    forwarded: dict[str, Any] = {}
    if "title" in data:
        title = data["title"]
        if title is not None and (not isinstance(title, str) or len(title) > 400):
            raise _bad_request(
                "conversation title must be a string of at most 400 characters"
            )
        forwarded["title"] = title
    if "sessionMode" in data:
        mode = data["sessionMode"]
        if not isinstance(mode, str) or mode not in _SESSION_MODES:
            raise _bad_request("sessionMode must be one of design, chat, or plan")
        forwarded["sessionMode"] = mode
    if "seedFromConversationId" in data:
        forwarded["seedFromConversationId"] = _safe_id(
            data["seedFromConversationId"]
        )
    if "forkAfterMessageId" in data:
        forwarded["forkAfterMessageId"] = _safe_id(data["forkAfterMessageId"])
    if "seedMessages" in data:
        messages = data["seedMessages"]
        if not isinstance(messages, list) or len(messages) > 200:
            raise _bad_request("seedMessages must be an array of at most 200 objects")
        if not all(isinstance(item, dict) for item in messages):
            raise _bad_request("seedMessages entries must be JSON objects")
        forwarded["seedMessages"] = messages
    if "forkFallbackMessage" in data:
        fallback = data["forkFallbackMessage"]
        if not isinstance(fallback, dict):
            raise _bad_request("forkFallbackMessage must be a JSON object")
        unknown = sorted(set(fallback) - _FORK_FALLBACK_KEYS)
        if unknown:
            raise _unknown_fields_error("forkFallbackMessage", unknown)
        for key in ("id", "role", "content"):
            if not isinstance(fallback.get(key), str):
                raise _bad_request(
                    "forkFallbackMessage requires string id, role and content"
                )
        message_id = _safe_id(fallback["id"])
        forwarded["forkFallbackMessage"] = {
            "id": message_id,
            "role": fallback["role"],
            "content": fallback["content"],
        }
    if "forkFallbackPredecessorMessageId" in data:
        predecessor = data["forkFallbackPredecessorMessageId"]
        forwarded["forkFallbackPredecessorMessageId"] = (
            None if predecessor is None else _safe_id(predecessor)
        )
    return forwarded


def _validate_update_conversation(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _UPDATE_CONVERSATION_KEYS)
    if unknown:
        raise _unknown_fields_error("conversation update", unknown)
    if not data:
        raise _bad_request("conversation update requires title or sessionMode")
    forwarded: dict[str, Any] = {}
    if "title" in data:
        title = data["title"]
        if title is not None and (not isinstance(title, str) or len(title) > 400):
            raise _bad_request(
                "conversation title must be a string of at most 400 characters or null"
            )
        forwarded["title"] = title
    if "sessionMode" in data:
        mode = data["sessionMode"]
        if not isinstance(mode, str) or mode not in _SESSION_MODES:
            raise _bad_request("sessionMode must be one of design, chat, or plan")
        forwarded["sessionMode"] = mode
    return forwarded


def _validate_file_version_restore(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _RESTORE_VERSION_KEYS)
    if unknown:
        raise _unknown_fields_error("file version restore", unknown)
    prompt = data.get("prompt")
    if prompt is None:
        return {}
    if not isinstance(prompt, str):
        raise _bad_request("file version restore prompt must be a string")
    trimmed = prompt.strip()
    if not trimmed:
        return {}
    if len(trimmed.encode("utf-8")) > 2048:
        raise _bad_request(
            "file version restore prompt must be at most 2048 bytes"
        )
    return {"prompt": trimmed}


def _validate_run_feedback(data: dict[str, Any]) -> dict[str, Any]:
    for key in _FEEDBACK_FORBIDDEN_KEYS:
        if key in data:
            raise GatewayError(
                "invalid_request",
                "feedback project, conversation, and message identity are derived from the run",
                detail={"daemonCode": "INVALID_FEEDBACK_CONTEXT"},
                retryable=False,
                status=400,
            )
    unknown = sorted(set(data) - _FEEDBACK_KEYS)
    if unknown:
        raise _unknown_fields_error("feedback", unknown)
    rating = data.get("rating")
    if rating not in {"positive", "negative"}:
        raise _bad_request("rating must be positive or negative")
    forwarded: dict[str, Any] = {"rating": rating}
    if "reasonCodes" in data:
        codes = data["reasonCodes"]
        if not isinstance(codes, list) or len(codes) > 16:
            raise _bad_request("feedback reasonCodes must be an array of at most 16 strings")
        cleaned: list[str] = []
        for code in codes:
            if not isinstance(code, str) or len(code) > 64 or code not in _FEEDBACK_REASON_CODES:
                raise _bad_request("feedback reasonCodes contains an unsupported reason code")
            if code not in cleaned:
                cleaned.append(code)
        forwarded["reasonCodes"] = cleaned
    if "hasCustomReason" in data:
        if not isinstance(data["hasCustomReason"], bool):
            raise _bad_request("feedback hasCustomReason must be a boolean")
        forwarded["hasCustomReason"] = data["hasCustomReason"]
    if "customReason" in data:
        reason = data["customReason"]
        if not isinstance(reason, str) or len(reason) > 2000:
            raise _bad_request(
                "feedback customReason must be a string of at most 2000 characters"
            )
        forwarded["customReason"] = reason
    return forwarded


def _validate_steer_run(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - _STEER_KEYS)
    if unknown:
        raise _unknown_fields_error("run steer", unknown)
    text = data.get("text")
    if not isinstance(text, str):
        raise _bad_request("text is required and must be a non-empty string")
    trimmed = text.strip()
    if not trimmed:
        raise _bad_request("text is required and must be a non-empty string")
    if len(trimmed.encode("utf-8")) > 16384:
        raise _bad_request("run steer text must be at most 16 KiB")
    return {"text": trimmed}


def _validate_automation_rejection(data: dict[str, Any]) -> dict[str, Any]:
    unknown = sorted(set(data) - {"reason"})
    if unknown:
        raise _unknown_fields_error("automation rejection", unknown)
    if "reason" not in data:
        return {}
    reason = data["reason"]
    if not isinstance(reason, str) or len(reason) > 2000:
        raise _bad_request(
            "automation rejection reason must be a string of at most 2000 characters"
        )
    return {"reason": reason}


def _project_marketplace_row(row: Any) -> Any:
    if not isinstance(row, dict):
        raise _upstream_invalid("Open Design marketplace response is invalid")
    manifest_in = row.get("manifest")
    manifest_out: dict[str, Any] = {}
    plugin_count = 0
    if isinstance(manifest_in, dict):
        for key in ("name", "title", "description"):
            if isinstance(manifest_in.get(key), str):
                manifest_out[key] = manifest_in[key]
        plugins = manifest_in.get("plugins")
        if isinstance(plugins, list):
            plugin_count = len(plugins)
    projected: dict[str, Any] = {}
    for key in (
        "id",
        "url",
        "specVersion",
        "version",
        "trust",
        "addedAt",
        "refreshedAt",
    ):
        if key not in row:
            continue
        value = row[key]
        if key == "url" and isinstance(value, str):
            projected[key] = _scrub_url(value)
        elif value is None or isinstance(value, (str, int, float, bool)):
            projected[key] = value
    projected["pluginCount"] = plugin_count
    projected["manifest"] = manifest_out
    return projected


def _project_marketplaces(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(
        payload.get("marketplaces"), list
    ):
        raise _upstream_invalid("Open Design marketplace list response is invalid")
    return {
        "marketplaces": [
            _project_marketplace_row(row) for row in payload["marketplaces"]
        ]
    }


def _project_marketplace(payload: Any, od: OpenDesign) -> Any:
    if isinstance(payload, dict) and isinstance(payload.get("marketplace"), dict):
        payload = payload["marketplace"]
    return _project_marketplace_row(payload)


def _project_marketplace_plugins(payload: Any, od: OpenDesign) -> Any:
    if not isinstance(payload, dict) or not isinstance(payload.get("plugins"), list):
        raise _upstream_invalid("Open Design marketplace plugins response is invalid")
    return {"plugins": payload["plugins"]}


_RESPONSE_PROJECTORS: dict[str, Callable[[Any, OpenDesign], Any]] = {
    "appConfig": _project_app_config,
    "updateAppConfig": _project_app_config,
    "velaStatus": _project_vela_status,
    "mediaConfig": _project_media_config,
    "orbitStatus": _project_orbit_status,
    "connectors": _project_connectors,
    "connectorStatuses": _project_connector_statuses,
    "mcpServers": _project_mcp_servers,
    "memories": _project_memory,
    "memoryTree": _project_memory,
    "memory": _project_memory,
    "marketplaces": _project_marketplaces,
    "marketplace": _project_marketplace,
    "marketplacePlugins": _project_marketplace_plugins,
}


def _check_plugin_source(body: Any) -> None:
    """Refuse a plugin folder source a Windows daemon would read as a network share.

    The daemon installs from a folder on its own computer when the source starts
    with ``/``, ``./``, ``../`` or ``~``; such a source follows the folder-import
    rule (no leading ``//``, no backslash). Marketplace names and URLs pass.
    """
    source = body.get("source") if isinstance(body, dict) else None
    if not isinstance(source, str) or not source.startswith(("/", "./", "../", "~")):
        return
    if source.startswith("//") or "\\" in source or _CONTROL.search(source):
        raise _bad_request(
            "a plugin folder source must not start with // or contain a backslash"
        )
