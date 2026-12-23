"""Chat language and server-written replies. Never infer language from retrieved content."""
import re
import unicodedata
from dataclasses import dataclass
from typing import Literal

Language = Literal["vi", "en"]
_NAMES = {"vi": "Vietnamese", "en": "English"}

# A requested language for a deliverable does not change the conversation.
_ARTIFACT = re.compile(
    r"\b(?:soạn|viết|tạo|dựng|thiết kế|biên soạn|dịch|write|draft|create|translate|generate)\b"
    r"[^.!?\n]{0,80}\b(?:bài|khóa|khoá|chương|giáo trình|nội dung|mô tả|kịch bản|slide[s]?|video|"
    r"lesson|article|course|chapter|script|outline|quiz|assignment|email|code)\b")
_REQUEST = re.compile(
    r"\b(?:(?P<chat>trả lời|phản hồi|nói chuyện|reply|answer|respond|chat|speak)\b[^.!?,\n]{0,35}?)?"
    r"(?:bằng|sang|dùng|in|use|switch to)\s+(?P<name>tiếng (?:anh|việt)|english|vietnamese)\b")
_SHORT = re.compile(r"(?:ok(?:ay)?[, ]*)?(?:yes|no|continue|go on|next|sure|more|please|done|thanks|retry)?")
_VI = re.compile(r"[ăâđêôơưạ-ỹàáèéìíòóùúýãõ]|\b(?:toi|minh|giup|hoc|bai|khong|lam|nao|sao|gi|cho|tiep tuc)\b")
_EN = re.compile(r"\b(?:what|when|where|why|how|who|which|can|could|would|please|explain|help|show|give|"
                 r"continue|describe|example|about|certificate|payment|support|access|login|course|lesson|"
                 r"write|summari[sz]e|rewrite|shorten|tell|find|create|does|did|is|are|do|the|this|that|my|me|"
                 r"i|your|you|refund|policy|hello|hi|thanks|compare|list|teach|build|make|draft|translate)\b")


def detect(message: str) -> Language | None:
    text = unicodedata.normalize("NFC", message).casefold()
    if text.startswith("[the instructor approved outline "):
        return None  # The confirmation button uses the UI language, not the author’s words.
    text = re.sub(r"```[\s\S]*?```|https?://\S+|`[^`\n]*`",
                  " ", text).strip(" .!?,\n")
    if _SHORT.fullmatch(text):
        return None
    for match in reversed(list(_REQUEST.finditer(text))):
        if not match["chat"] and _ARTIFACT.search(text[:match.start()]):
            continue
        return "en" if match["name"] in ("english", "tiếng anh") else "vi"
    if text in ("english", "english please", "tiếng anh"):
        return "en"
    if text in ("vietnamese", "vietnamese please", "tiếng việt"):
        return "vi"
    # Weigh actual words so a quoted course title or a technical term rarely decides a turn.
    vi = sum(bool(_VI.search(word)) for word in text.split())
    en = len(_EN.findall(text))
    if vi or en:
        return "vi" if vi >= en else "en"
    return None


def resolve(message: str, history, ui: Language | None) -> Language:
    current = detect(message)
    if current:
        return current
    for row in reversed(history):
        for part in reversed(row.parts):
            if part.part_kind == "user-prompt" and isinstance(part.content, str):
                previous = detect(part.content.split("<data", 1)[0])
                if previous:
                    return previous
    return ui or "vi"


def instruction(language: Language) -> str:
    return (f"Use {_NAMES[language]} for the chat reply, questions, progress and explanations. "
            "Honor explicit reply-language requests and clear language changes. For short acknowledgments "
            "continue in the conversation language. A requested output language for a lesson or other artifact "
            "applies only to that artifact. Preserve proper names, technical terms, API names and code.")


@dataclass(frozen=True)
class Reply:
    vi: str
    en: str

    def formatted(self, **values: str) -> "Reply":
        return Reply(self.vi.format(**values), self.en.format(**values))

    def text(self, language: Language, **values: str) -> str:
        template = self.en if language == "en" else self.vi
        return template.format(**values) if values else template


POLICY_MISSING = Reply(
    "Mình chưa tìm thấy quy định phù hợp trong chính sách CINX. Bạn có thể nói rõ trường hợp của mình hoặc liên hệ bộ phận hỗ trợ để xác nhận.",
    "I couldn't find a matching CINX policy. Could you describe your situation or contact support to confirm?")
POLICY_UNAVAILABLE = Reply(
    "Hiện mình chưa tra cứu được chính sách CINX. Bạn thử lại sau hoặc liên hệ bộ phận hỗ trợ nhé.",
    "I can't access CINX policies right now. Please try again later or contact support.")
LESSON_MISSING = Reply(
    "Mình chưa đọc được nội dung bài này. Bạn gửi đoạn cần giải thích hoặc nêu chủ đề để mình giải thích theo kiến thức chung nhé.",
    "I couldn't access this lesson. Send the passage you'd like explained or name a topic for a general explanation.")
LESSON_OF_KIND = {
    "QUIZ": Reply(
        "Bài này là quiz nên không có nội dung để tóm tắt, và mình không đưa trước câu hỏi hay đáp án. Bạn hỏi một khái niệm trong chương, mình giải thích nhé.",
        "This lesson is a quiz, so there is nothing to summarise, and I don't give its questions or answers away. Ask me about a concept from the section."),
    "ASSIGNMENT": Reply(
        "Bài này là bài tập nộp tệp nên không có video hay bài đọc để tóm tắt. Bạn nêu khái niệm còn vướng, mình giải thích để bạn tự làm.",
        "This lesson is an assignment, so there is no video or reading to summarise. Name the concept you're stuck on and I'll explain it so you can do the work."),
    "LAB": Reply(
        "Bài này là bài lab nên không có video hay bài đọc để tóm tắt. Bạn nêu khái niệm còn vướng, mình giải thích để bạn tự làm.",
        "This lesson is a lab, so there is no video or reading to summarise. Name the concept you're stuck on and I'll explain it so you can do the work."),
}
GENERAL_NOTE = Reply(
    "Phần giải thích dưới đây dựa trên kiến thức chung, không trích từ bài học.",
    "This explanation is based on general knowledge and isn't quoted from the lesson.")
GUIDE_MISSING = Reply(
    "Mình chưa tìm thấy hướng dẫn phù hợp. Bạn đang dùng màn hình nào và trên thiết bị nào?",
    "I couldn't find a matching guide. Which screen and device are you using?")
LAB_MISSING = Reply(
    "Mình chưa đọc được bài lab. Bạn kiểm tra quyền truy cập và mở lại bài nhé.",
    "I couldn't access this lab. Please check your access and reopen it.")
LAB_OFF = Reply(
    "Giảng viên đã tắt CozX ở bài lab này nên mình không hỗ trợ được.",
    "The instructor turned CozX off for this lab, so I can't help with it.")
LAB_LINES = Reply(
    "Bạn gửi đoạn mã cần giải thích để mình đối chiếu số dòng nhé.",
    "Please share the code you'd like explained so I can check the line numbers.")
ELIGIBILITY = Reply("Mình chưa xác minh được điều kiện trong chính sách hiện hành.",
                    "I couldn't verify the eligibility requirements in the current policy.")
POLICY_LINK = Reply("Bạn có thể đối chiếu chính sách tại {url}", "You can check the policy at {url}")
CUT_SHORT = Reply(
    "Câu trả lời dài quá nên bị dừng ở đây. Bạn nhắn \"viết tiếp\" để mình làm nốt nhé.",
    "This answer was too long and stopped here. Reply \"continue\" and I will finish it.")
PARTIAL_PATH = Reply(
    "Bản nháp mới lưu được một phần, các giai đoạn còn trống: {names}. Bạn nhắn mình làm tiếp để điền nốt nhé.",
    "Only part of the draft was saved. These phases are still empty: {names}. Ask me to continue and I will fill them.")

EDIT_UNCONFIRMED = Reply(
    "Mình chưa xác nhận được thay đổi đã lưu. Bạn kiểm tra bản nháp trước khi thử lại nhé.",
    "I couldn't confirm that the changes were saved. Please check the draft before trying again.")
