"""Text other users wrote (a learner's question or submission, a reporter's reason), fenced off as data for the model."""

import re

from app.ops.redact import redact


# any spelling of the fence itself; removed so the text cannot close its fence and talk outside it
_FENCE = re.compile(r"<\s*/?\s*untrusted\b[^>]*>", re.IGNORECASE)
_SOURCE = re.compile(r"[^\w.-]")


def untrusted(text: str | None, source: str, max_chars: int | None = None, *, mask: bool = True) -> str | None:
    """Personal data masked, fence look-alikes removed, then wrapped in <untrusted source="...">.

    Args:
        source: A fixed name from code saying whose text it is, such as learner_question.
        max_chars: Cut the text to this length after masking, so a cut never splits a phone number open.
        mask: False only for the asker's own lab code, where an address such as 127.0.0.1 is part of the work.
    """
    if not text:
        return text
    cleaned = redact(text) if mask else text
    if max_chars is not None:
        cleaned = cleaned[:max_chars]
    # removing one fence can join the pieces around it into another
    while True:
        cleaned, removed = _FENCE.subn("", cleaned)
        if not removed:
            break
    return f'<untrusted source="{_SOURCE.sub("", source)}">{cleaned}</untrusted>'
