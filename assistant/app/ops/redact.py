"""Personal data and secrets out of log lines and metric labels before the model or the panel sees them.

Promtail ships logs unfiltered, so this is the only filter between the logs and the admin copilot.
"""

import re


_RULES: list[tuple[re.Pattern[str], str]] = [
    # JWTs and bearer tokens first: they would otherwise be cut into pieces by the rules below
    (re.compile(r"eyJ[\w-]{8,}\.[\w-]{8,}\.[\w-]{8,}"), "[jwt]"),
    (re.compile(r"(?i)\bbearer\s+[\w\-.~+/]+=*"), "Bearer [token]"),
    # API keys recognisable by their prefix: OpenAI- and Anthropic-style sk-, Google AIza, GitHub gh?_ and github_pat_, Slack xox?-
    (re.compile(r"(?<![\w-])(?:sk-[\w-]{16,}|AIza[\w-]{30,}|gh[pousr]_\w{20,}|github_pat_\w{20,}|xox[abeposr]-[\w-]{10,})"), "[token]"),
    (re.compile(r"(?i)\b(password|passwd|secret|token|api[_-]?key|authorization|cookie)\b(\s*[=:]\s*)(\"[^\"]*\"|'[^']*'|\S+)"),
     r"\1\2[redacted]"),
    (re.compile(r"[\w.+-]+@[\w-]+\.[\w.-]+"), "[email]"),
    (re.compile(r"(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?![\w.])"), "[ip]"),
    (re.compile(r"(?i)(?<![\w:])(?:[0-9a-f]{1,4}:){4,7}[0-9a-f]{1,4}(?![\w:])"), "[ip]"),
    (re.compile(r"(?<!\d)(?:\d[\s-]?){13,19}(?!\d)"), "[card]"),
    # a prefix in parentheses: (028) 3822 1234, +84 (0) 912 345 678, (+84) 912 345 678
    (re.compile(r"(?<!\w)(?:(?:\+?84[\s.-]?)?\(\s*0\d{2,3}\s*\)|\+?84[\s.-]?\(\s*0?\d{1,3}\s*\)"
                r"|\(\s*\+?84\s*\)(?:[\s.-]?\(\s*0\s*\))?)[\s.-]?\d(?:[\s.-]?\d){6,9}(?!\d)"), "[phone]"),
    (re.compile(r"(?<!\d)(?:\+?84|0)(?:[\s.-]?\d){8,10}(?!\d)"), "[phone]"),
]


def redact(text: str) -> str:
    for pattern, replacement in _RULES:
        text = pattern.sub(replacement, text)
    return text


def redact_labels(labels: dict[str, str]) -> dict[str, str]:
    return {key: redact(str(value)) for key, value in labels.items()}
