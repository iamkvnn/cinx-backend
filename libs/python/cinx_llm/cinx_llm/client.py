import threading
from typing import Any

_lock = threading.Lock()
_clients: dict[tuple, Any] = {}


def shared_openai_client(base_url: str, api_key: str, timeout: float, max_retries: int):
    """One OpenAI-compatible client per configuration, so connections are reused across calls."""
    key = (base_url, api_key, timeout, max_retries)
    with _lock:
        client = _clients.get(key)
        if client is None:
            try:
                from openai import OpenAI
            except ImportError as exc:
                raise RuntimeError("openai is not installed") from exc
            client = OpenAI(base_url=base_url, api_key=api_key, timeout=timeout, max_retries=max_retries)
            _clients[key] = client
        return client
