"""What a question needs as its source, judged from its words. The router picks the capability; this only guards answers."""
import re


_LESSON_REFERENCE = re.compile(
    r"\b(?:bài (?:này|học|giảng|nào|vừa|trên|\d+)|video|giảng viên|thầy|cô|đoạn (?:này|đó)|"
    r"trong bài|theo bài|kh[oó][aá] học|phụ đề|phút thứ|lesson|lecture|instructor|transcript|this course)\b"
    r"|\d+:\d\d", re.I)
COURSE_WIDE = re.compile(
    r"bài nào|khoá này|khóa này|trong khoá|trong khóa|ở đâu|phút thứ|which lesson|this course", re.I)
_POLICY_TOPIC = re.compile(
    r"chính sách|quy định|hoàn (?:tiền|phí)|chứng chỉ|thanh toán|điều kiện nhận|"
    r"refund|payment|certificate|eligibility|policy", re.I)
_RULE = re.compile(
    r"điều kiện (?:nhận|để|hoàn|cấp|tham gia)|chính sách|quy định|đủ điều kiện|eligible|eligibility|requirements?|policy",
    re.I)
_EXPLANATION = re.compile(
    r"\b(?:là gì|là sao|hoạt động thế nào|khác nhau|ví dụ|khái niệm|giải thích|cách dùng|"
    r"what (?:is|are)|how (?:do|does)|explain|example|difference between)\b", re.I)


def asks_rule(message: str) -> bool:
    return bool(_RULE.search(message))


def general_question(message: str) -> bool:
    """A concept that can be explained without the lesson."""
    return bool(_EXPLANATION.search(message) and not _LESSON_REFERENCE.search(message) and not _POLICY_TOPIC.search(message))


def mentions_lesson(text: str) -> bool:
    return bool(_LESSON_REFERENCE.search(text))
