"""Seed ids: deterministic UUIDs whose first four hex digits are `5eed`, so a reset can find every seeded row."""
import uuid

PREFIX = "5eed"
_NAMESPACE = uuid.UUID("6f1c2d3e-4b5a-4c6d-8e7f-9a0b1c2d3e4f")


def sid(*parts) -> str:
    """The same parts always give the same id, so a rerun produces identical rows."""
    raw = str(uuid.uuid5(_NAMESPACE, "|".join(str(p) for p in parts)))
    return PREFIX + raw[len(PREFIX):]


def is_seed(value: str) -> bool:
    return value.startswith(PREFIX)
