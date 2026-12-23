"""The kinds of background suggestion: which event starts one, what gates it and how its result is made.

A kind reads its inputs in code (learning's /internal API, with the service token) and makes one structured model
call. No tool loop runs in the background, so text a learner wrote has nothing to steer.
"""

from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any

from pydantic import BaseModel
from pydantic_ai.models import Model
from pydantic_ai.usage import RunUsage


class SkipSuggestion(Exception):
    """The inputs say no suggestion should be made (the subject is gone, already answered, too large)."""

    def __init__(self, reason: str):
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class Subject:
    """What an event names: the thing the suggestion is about, its course, and who caused it."""

    subject_type: str
    subject_id: str
    course_id: str
    actor_id: str | None = None
    # the scope of the kind's switch, when it has one (the assignment of a submission)
    scope_id: str | None = None


@dataclass(frozen=True)
class Inputs:
    """What the kind read before any model call; owner_id is whose quota pays."""

    owner_id: str
    data: dict[str, Any]


@dataclass(frozen=True)
class Kind:
    id: str
    routing_key: str
    # the governance switch an admin turns off; a capability registered with no placement
    capability_id: str
    quota_key: str
    # who reads it on a business screen: ADMIN (course review permission) or EDITOR (an editor of its course)
    viewer: str
    # COURSE or ASSIGNMENT when the kind has a switch, with its default; None when only the quota gates it
    setting_scope: str | None
    default_on: bool
    # anti-spam: suggestions per subject ever, per course and per actor in one UTC day (None: no limit)
    max_per_subject: int
    max_per_course_day: int | None
    max_per_actor_day: int | None
    subject: Callable[[dict[str, Any]], Subject]
    read: Callable[[Subject], Awaitable[Inputs]]
    produce: Callable[[Inputs, Model], Awaitable[tuple[BaseModel, RunUsage]]]
    # Outcome is reported after the instructor submits the grade or answer.
    read_outcome: Callable[[Subject], Awaitable[Inputs]] | None = None


KINDS: dict[str, Kind] = {}


def register(kind: Kind) -> Kind:
    if kind.id in KINDS:
        raise ValueError(f"Suggestion kind {kind.id} is already registered")
    if any(k.routing_key == kind.routing_key for k in KINDS.values()):
        raise ValueError(f"Routing key {kind.routing_key} already starts another kind")
    KINDS[kind.id] = kind
    return kind


def for_routing_key(routing_key: str) -> Kind | None:
    return next((kind for kind in KINDS.values() if kind.routing_key == routing_key), None)
