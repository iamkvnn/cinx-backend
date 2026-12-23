"""Read-only Prometheus and Loki queries with hard limits; every result is redacted before it leaves here."""

import time
from typing import Any, Literal

import httpx

from app.core.http_clients import client_for
from app.core.config import settings
from app.ops.redact import redact, redact_labels
from app.tools.http import ToolHttpError


Language = Literal["PROMQL", "LOGQL"]
MAX_SERIES = 50
MAX_QUERY_CHARS = 1000


def check_query(language: Language, query: str, range_minutes: int) -> None:
    """The limits a model-written query must meet before anyone can approve it."""
    if not query.strip() or len(query) > MAX_QUERY_CHARS:
        raise ValueError(f"A query is 1 to {MAX_QUERY_CHARS} characters")
    if not 1 <= range_minutes <= settings.OPS_MAX_RANGE_HOURS * 60:
        raise ValueError(f"The range is 1 minute to {settings.OPS_MAX_RANGE_HOURS} hours")
    if language == "LOGQL" and not query.lstrip().startswith("{"):
        # a stream selector bounds the scan to some services; a bare filter would read every log
        raise ValueError("A LogQL query starts with a stream selector such as {service=\"learning\"}")


async def run(language: Language, query: str, range_minutes: int, limit: int | None = None,
              transport: httpx.AsyncBaseTransport | None = None) -> dict[str, Any]:
    check_query(language, query, range_minutes)
    source = "Prometheus" if language == "PROMQL" else "Loki"
    end = time.time()
    start = end - range_minutes * 60
    async with client_for(transport=transport) as client:
        try:
            if language == "PROMQL":
                step = max(15, range_minutes * 60 // 120)
                response = await client.get(f"{settings.PROMETHEUS_URL}/api/v1/query_range",
                                            params={"query": query, "start": start, "end": end, "step": step},
                                            timeout=settings.OPS_QUERY_TIMEOUT_SECONDS)
            else:
                response = await client.get(f"{settings.LOKI_URL}/loki/api/v1/query_range",
                                            params={"query": query, "start": int(start * 1e9), "end": int(end * 1e9),
                                                    "limit": min(limit or settings.OPS_MAX_LOG_LINES, settings.OPS_MAX_LOG_LINES),
                                                    "direction": "backward"},
                                            timeout=settings.OPS_QUERY_TIMEOUT_SECONDS)
        except httpx.TimeoutException as exc:
            raise ToolHttpError(504, "OBSERVABILITY_TIMEOUT", f"{source} timed out", True) from exc
        except httpx.HTTPError as exc:
            raise ToolHttpError(503, "OBSERVABILITY_UNAVAILABLE", f"{source} is unreachable", True) from exc
    if not response.is_success:
        detail = redact(response.text[:300])
        if response.status_code in (502, 503, 504):
            raise ToolHttpError(response.status_code, "OBSERVABILITY_UNAVAILABLE", f"{source} is unavailable", True)
        raise ToolHttpError(response.status_code, "QUERY_REJECTED", f"{source}: {detail}", False)
    try:
        payload = response.json()
        data = payload["data"]
        if payload.get("status", "success") != "success" or not isinstance(data.get("result"), list):
            raise ValueError("Missing results")
        return _summarise(language, data)
    except (KeyError, AttributeError, TypeError, IndexError, ValueError) as exc:
        raise ToolHttpError(502, "OBSERVABILITY_INVALID_RESPONSE", f"{source} returned invalid data", False) from exc


def _summarise(language: Language, data: dict[str, Any]) -> dict[str, Any]:
    result = data.get("result") or []
    if language == "PROMQL" or data.get("resultType") == "matrix":
        series = []
        for item in result[:MAX_SERIES]:
            values = [float(v[1]) for v in item.get("values") or [] if v[1] not in ("NaN", "+Inf", "-Inf")]
            series.append({"labels": redact_labels(item.get("metric") or {}),
                           "last": values[-1] if values else None,
                           "min": min(values) if values else None, "max": max(values) if values else None})
        return {"series": series, "truncated": len(result) > MAX_SERIES}
    lines = []
    for stream in result:
        labels = {k: v for k, v in (stream.get("stream") or {}).items() if k in ("service", "container", "stream")}
        for timestamp, line in stream.get("values") or []:
            lines.append({"at": int(int(timestamp) / 1e6), "labels": redact_labels(labels), "line": redact(line)[:500]})
    lines.sort(key=lambda row: row["at"], reverse=True)
    return {"lines": lines[:settings.OPS_MAX_LOG_LINES], "truncated": len(lines) > settings.OPS_MAX_LOG_LINES}
