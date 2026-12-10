from pydantic_ai.messages import ModelMessage


def this_turn(messages: list[ModelMessage]) -> list[ModelMessage]:
    """The messages after the latest user prompt."""
    latest_prompt = max(
        (i for i, m in enumerate(messages) if any(p.part_kind == "user-prompt" for p in m.parts)), default=-1
    )
    return messages[latest_prompt + 1:]


def called(messages: list[ModelMessage], tool_names: set[str]) -> bool:
    return any(
        part.part_kind == "tool-call" and part.tool_name in tool_names
        for message in messages
        for part in message.parts
    )


def returned(part) -> bool:
    """A result the tool produced. A call the model was told to make again is a tool return too (outcome `retried`),
    and a turn stored by pydantic-ai before 2.6x holds it as a `retry-prompt` part: neither is a result."""
    return part.part_kind == "tool-return" and getattr(part, "outcome", "success") == "success"


def sent_back(part) -> bool:
    """A tool call or an answer the model was told to redo, in either the current or the stored older shape."""
    if part.part_kind in ("retry-prompt", "retry-feedback"):
        return True
    return part.part_kind == "tool-return" and getattr(part, "outcome", "success") != "success"


def succeeded(messages: list[ModelMessage], tool_name: str) -> bool:
    """Whether a call to tool_name returned normally (not sent back to the model)."""
    return any(
        returned(part) and part.tool_name == tool_name
        for message in messages
        for part in message.parts
    )
