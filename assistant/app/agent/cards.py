"""What the instructor-side cards are: their tool names, the shape of their arguments and the question budget."""

from collections.abc import Sequence
from typing import Any, Literal

from pydantic import AliasChoices, BaseModel, Field, field_validator
from pydantic_ai import ToolReturn
from pydantic_ai.messages import ModelMessage

from app.lesson_drafts.schemas import SceneKind

# the cards CozX draws beside the lesson editor; each tool's result carries its SSE event as metadata, so the model
# is not sent the card's content again
CARD_TOOLS = frozenset({"ask_user", "propose_scene_outline", "report_progress", "request_build",
                        "propose_course_styles", "update_course_style"})
CONTROL_TOOLS = {"select_capability", "share_plan", *CARD_TOOLS}
# the cards that wait for the instructor: the turn ends when one is shown
WAITING_CARDS = frozenset({"ask_user", "propose_scene_outline", "propose_course_styles"})



class QuestionOption(BaseModel):
    # long text is cut rather than refused: a small model that overshoots should still get its card on screen
    # small models often name the label "title" or "option", and the hint "description"
    label: str = Field(min_length=1, validation_alias=AliasChoices("label", "title", "option"))
    hint: str | None = Field(default=None, validation_alias=AliasChoices("hint", "description"))

    @field_validator("label")
    @classmethod
    def _short_label(cls, value: str) -> str:
        return value.strip()[:80]

    @field_validator("hint")
    @classmethod
    def _short_hint(cls, value: str | None) -> str | None:
        return value.strip()[:120] or None if value else None


class QuestionStep(BaseModel):
    n: int = Field(ge=1)
    total: int = Field(ge=1)


class OutlineItem(BaseModel):
    kind: SceneKind
    title: str = Field(min_length=1, max_length=160)
    seconds: int = Field(ge=1, le=600)


class TodoItem(BaseModel):
    label: str = Field(min_length=1, max_length=120)
    state: Literal["todo", "doing", "done", "failed"]
    note: str | None = Field(default=None, max_length=200)


def card_return(note: str, name: str, data: dict[str, Any]) -> ToolReturn:
    return ToolReturn(return_value=note, metadata={"events": [(name, data)]})


# a card's arguments are bigger than most tools': a small model gets more tries before the turn gives up
CARD_RETRIES = 4



def questions_asked(messages: Sequence[ModelMessage]) -> int:
    """The ask_user calls of this request: the current turn plus the earlier turns it answers, one chain of questions."""
    groups: list[list[ModelMessage]] = []
    for message in messages:
        if not groups or any(part.part_kind == "user-prompt" for part in message.parts):
            groups.append([])
        groups[-1].append(message)

    def asks(group: list[ModelMessage]) -> int:
        return len({part.tool_call_id for message in group for part in message.parts
                    if part.part_kind == "tool-call" and part.tool_name == "ask_user"})

    total = 0
    for i in range(len(groups) - 1, -1, -1):
        total += asks(groups[i])
        # a turn that follows a question answers it: the request began with the turn before
        if i == 0 or not asks(groups[i - 1]):
            break
    return total
