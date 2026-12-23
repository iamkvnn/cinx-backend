"""Router accuracy on the configured model: python -m evals.router [runs].

Each case is (message, the capabilities that are a right answer; "none" for small talk). FOLLOW_UPS and LAB carry what the
page and the talk before add. Exits 1 when more than one case in twenty is wrong.
"""

import asyncio
import sys
import time

from pydantic_ai import RunUsage
from pydantic_ai.messages import ModelRequest, ModelResponse, TextPart, UserPromptPart

from app.agent import router
from app.agent.persona import Persona, Placement
from app.agent.registry import registry
from app.core.config import settings
from app.llm.gateway import model_named, model_settings

HOME = [
    ("mua nhầm khoá thì lấy lại tiền được ko", "policy_qa"), ("bao lâu thì tiền hoàn về thẻ", "policy_qa"),
    ("mình quên mật khẩu thì làm sao", "product_guide"), ("CINX có xuất hoá đơn công ty không", "policy_qa"),
    ("chung chi co thoi han khong", "policy_qa"), ("tặng khoá học cho bạn mình được không?", "policy_qa"),
    ("can I get my money back after two weeks?", "policy_qa"), ("huỷ gia hạn tự động kiểu gì", "product_guide,policy_qa"),
    ("thanh toán bị lỗi mà tiền đã trừ", "policy_qa"), ("một tài khoản dùng trên mấy thiết bị", "policy_qa"),
    ("muốn học thiết kế web thì nên mua khoá nào", "course_search"), ("có gì về docker ko bạn", "course_search"),
    ("khoá python nào rẻ nhất", "course_search"), ("course nào dạy excel cho kế toán", "course_search"),
    ("so sánh giúp mình mấy khoá machine learning", "course_search"), ("any good course on SQL under 300k?", "course_search"),
    ("khoá nào được đánh giá cao nhất về data", "course_search"),
    ("mình muốn tìm hiểu về AI, bắt đầu từ khoá nào", "course_search,learning_path"),
    ("từ con số 0 thành backend dev thì học theo thứ tự nào", "learning_path"),
    ("xếp giúp mình các bài cần học để làm data analyst", "learning_path"),
    ("thêm phần SQL vào lộ trình của mình", "learning_path"), ("bỏ giai đoạn 2 trong lộ trình đi", "learning_path"),
    ("lên cho mình lộ trình làm tester, không quá 2 khoá, tầm 500k", "learning_path"),
    ("lập lộ trình học data analyst cho mình, ngân sách 2 triệu", "learning_path"),
    ("cho xem lại lộ trình mình đã lưu", "learning_path"),
    ("mình học tới bài mấy trong lộ trình rồi", "learning_path,progress_coach"),
    ("I want a roadmap to become a data engineer", "learning_path"), ("open my saved path", "learning_path"),
    ("lộ trình của mình còn bao nhiêu bài nữa", "learning_path,progress_coach"), ("đổi tên lộ trình giúp mình", "learning_path"),
    ("tuần này mình học được mấy buổi", "progress_coach"), ("mấy hôm nay lười quá, giờ bắt đầu lại sao đây", "progress_coach"),
    ("sắp lịch học thứ 2 4 6 mỗi tối 45 phút", "progress_coach"), ("hôm nay mở bài nào học tiếp", "progress_coach"),
    ("mình có đang chậm tiến độ ko", "progress_coach"), ("what should I do today?", "progress_coach"),
    ("đổi lịch học sang cuối tuần", "progress_coach"), ("chuỗi ngày học của mình còn không", "progress_coach"),
    ("hi", "none"), ("cảm ơn bạn nhiều nha", "none"), ("thời tiết hà nội hôm nay", "none"),
    ("viết giúp mình bài văn tả mẹ", "none"),
]
LESSON = [
    ("chỗ này thầy nói nhanh quá, ý là gì", "lesson_tutor"), ("tại sao lại bắt đầu từ 0 nhỉ", "lesson_tutor"),
    ("cho ví dụ khác dễ hiểu hơn đi", "lesson_tutor"), ("ý chính của video là gì", "lesson_tutor"),
    ("continue với break khác nhau sao", "lesson_tutor"), ("what does this code do", "lesson_tutor"),
    ("ra cho mình vài câu tự kiểm tra", "lesson_tutor"), ("phần try except nằm ở video nào", "lesson_tutor"),
    ("bài quiz vừa rồi mình sai câu nào", "quiz_review"), ("sao câu 3 lại chấm mình sai", "quiz_review"),
    ("xem lại kết quả bài kiểm tra của mình", "quiz_review"), ("mình được mấy điểm quiz", "quiz_review"),
    ("why was my answer marked wrong?", "quiz_review"), ("làm lại quiz thì cần ôn phần nào", "quiz_review"),
    ("khoá này hoàn tiền được không", "policy_qa"), ("học xong có bằng không", "policy_qa"),
    ("chứng chỉ cần bao nhiêu điểm", "policy_qa"), ("ok cảm ơn", "none"),
]
LAB = [
    ("lỗi 502 này nghĩa là gì", "lab_tutor"), ("sao test 2 của mình fail hoài", "lab_tutor"),
    ("viết giúp mình lệnh docker run cho nhiệm vụ 1", "lab_tutor"), ("bài lab này cần biết trước cái gì", "lab_tutor"),
    ("cho mình file nginx.conf hoàn chỉnh đi", "lab_tutor"), ("proxy_pass dùng để làm gì", "lab_tutor"),
    ("làm hết lab có được chứng chỉ không", "policy_qa"), ("mình mua nhầm khoá này, trả lại được không", "policy_qa"),
    ("học xong cái này nên học khoá nào tiếp", "course_search,learning_path,progress_coach"),
    ("có khoá docker nào nâng cao hơn không", "course_search"), ("tuần này mình học được bao nhiêu rồi", "progress_coach"),
    ("lập lộ trình devops cho mình", "learning_path"), ("cảm ơn nha", "none"),
]
GUIDES = [
    ("home", "tải chứng chỉ về máy ở đâu"), ("home", "xoá những gì CozX nhớ về mình kiểu gì"),
    ("home", "vào chỗ nào để xem danh sách khoá học"), ("home", "how do I turn on subtitles"),
    ("lesson_player", "bật phụ đề ở đâu"), ("lesson_player", "phụ đề tiếng việt bấm nút nào"),
    ("lab_player", "chỗ quản lý bộ nhớ CozX nằm đâu"),
    ("home", "đổi mật khẩu ở đâu"), ("home", "đổi ảnh đại diện sao vậy"), ("home", "muốn huỷ gói thì bấm vào đâu"),
    ("home", "nhập mã giảm giá chỗ nào"), ("home", "mình muốn đăng ký làm giảng viên thì vào đâu"),
    ("home", "bật nhắc học hằng ngày kiểu gì"), ("home", "how do I change the app language"),
    ("home", "đăng xuất tài khoản khỏi máy khác"), ("home", "xem lại đơn hàng đã mua ở đâu"),
    ("lesson_player", "ghi chú trong bài thì bấm vào đâu"), ("lesson_player", "chỉnh tốc độ video ở chỗ nào"),
    ("lesson_player", "muốn hỏi giảng viên thì đăng câu hỏi ở đâu"), ("lab_player", "nút nộp bài lab nằm ở đâu"),
]
# (page, capability in use, what was said before, the message, right answers)
_REFUND = ("chính sách hoàn tiền thế nào", "Bạn được hoàn tiền trong 7 ngày nếu học dưới 20% khoá.")
_COURSES = ("tìm khoá python", "Mình gợi ý **Python cơ bản** (299.000đ) và **Python cho dữ liệu** (499.000đ).")
_LESSON = ("giải thích đoạn này", "Đoạn này nói vòng for lặp qua từng phần tử [02:10].")
_PATH = ("lập lộ trình data analyst", "Bản nháp lộ trình gồm 4 giai đoạn đã sẵn sàng để bạn duyệt.")
_LAB_TALK = ("lỗi 502 nghĩa là gì", "502 nghĩa là nginx không nối được tới ứng dụng phía sau (dòng 3).")
FOLLOW_UPS = [
    ("home", "policy_qa", _REFUND, "mình mua nhầm thì sao", "policy_qa"),
    ("home", "policy_qa", _REFUND, "học 30% rồi thì sao", "policy_qa"),
    ("home", "policy_qa", _REFUND, "nói ngắn gọn lại đi", "policy_qa"),
    ("home", "policy_qa", _REFUND, "mua tuần trước có được không", "policy_qa"),
    ("home", "policy_qa", _REFUND, "hiểu rồi", "none"), ("home", "policy_qa", _REFUND, "tuyệt vời", "none"),
    ("home", "policy_qa", _REFUND, "còn khoá java nào hay không", "course_search"),
    ("home", "policy_qa", _REFUND, "thế hôm nay mình nên học gì", "progress_coach"),
    ("home", "course_search", _COURSES, "cái nào rẻ hơn", "course_search"),
    ("home", "course_search", _COURSES, "còn java thì sao", "course_search"),
    ("home", "course_search", _COURSES, "mua xong không thích thì trả lại được không", "policy_qa"),
    ("home", "learning_path", _PATH, "bớt đi một giai đoạn", "learning_path"),
    ("home", "learning_path", _PATH, "ok cảm ơn bạn", "none"),
    ("lesson_player", "lesson_tutor", _LESSON, "cho ví dụ khác", "lesson_tutor"),
    ("lesson_player", "lesson_tutor", _LESSON, "còn while thì sao", "lesson_tutor"),
    ("lesson_player", "lesson_tutor", _LESSON, "học xong khoá này có chứng chỉ không", "policy_qa"),
    ("lesson_player", "policy_qa", _REFUND, "quay lại bài, đoạn vừa rồi ý là gì", "lesson_tutor"),
    ("lab_player", "lab_tutor", _LAB_TALK, "vậy mình phải sửa gì", "lab_tutor"),
    ("lab_player", "lab_tutor", _LAB_TALK, "dòng 3 đó là sao", "lab_tutor"),
    ("lab_player", "lab_tutor", _LAB_TALK, "à rồi, cảm ơn", "none"),
    ("lab_player", "policy_qa", _REFUND, "ok quay lại lab, sao app chưa chạy", "lab_tutor"),
]

# the messages that ask for a new learning path; every other one must not
NEW_PATHS = {
    "từ con số 0 thành backend dev thì học theo thứ tự nào", "xếp giúp mình các bài cần học để làm data analyst",
    "lên cho mình lộ trình làm tester, không quá 2 khoá, tầm 500k", "lập lộ trình học data analyst cho mình, ngân sách 2 triệu",
    "I want a roadmap to become a data engineer", "lập lộ trình devops cho mình",
}

# a word the restated question must carry, because the message alone leaves it out
RESTATED = {"mình mua nhầm thì sao": "hoàn", "học 30% rồi thì sao": "hoàn", "còn java thì sao": "java",
            "mua tuần trước có được không": "hoàn", "nói ngắn gọn lại đi": "hoàn"}


def cases():
    for page, listed in ((Placement.HOME, HOME), (Placement.LESSON_PLAYER, LESSON), (Placement.LAB_PLAYER, LAB)):
        for message, accepted in listed:
            yield page.value, None, None, message, accepted
    for page, message in GUIDES:
        yield page, None, None, message, "product_guide"
    yield from FOLLOW_UPS


async def ask(page, current, before, message, model):
    available = {c.id: c for c in registry.available(Persona.LEARNER, page, frozenset(), frozenset())
                 if c.enabled_by_default}
    history = [ModelRequest(parts=[UserPromptPart(before[0])]), ModelResponse(parts=[TextPart(before[1])])] if before else []
    usage, started = RunUsage(), time.monotonic()
    chosen = await router.route(message, available, page, current and f"learner.{current}", history, model, usage,
                                model_settings())
    return chosen, usage, time.monotonic() - started


async def main(runs: int = 1) -> int:
    import app.capabilities.learner  # noqa: F401  registers the capabilities

    model, slots = model_named(settings.LLM_DEFAULT_MODEL), asyncio.Semaphore(8)

    async def one(case):
        async with slots:
            return case, *await ask(*case[:4], model)

    results = await asyncio.gather(*(one(case) for case in cases() for _ in range(runs)))
    wrong = [(case, chosen) for case, chosen, _, _ in results
             if chosen.how == "failed" or (chosen.capability_id or "none").removeprefix("learner.") not in case[4].split(",")
             or (chosen.capability_id == "learner.learning_path" and chosen.new_path != (case[3] in NEW_PATHS))
             or RESTATED.get(case[3], "") not in chosen.question.lower()]
    seconds = sorted(took for *_, took in results)
    print(f"{settings.LLM_DEFAULT_MODEL}: {len(results)} asked, wrong {len(wrong)}, "
          f"median {seconds[len(seconds) // 2]:.1f}s, p90 {seconds[int(len(seconds) * 0.9)]:.1f}s, "
          f"tokens {sum(u.input_tokens for _, _, u, _ in results)} in {sum(u.output_tokens for _, _, u, _ in results)} out")
    for (page, current, _, message, accepted), chosen in wrong:
        print(f"  {page} [{current or '-'}] {message!r}: {chosen.capability_id} ({chosen.how}, new path {chosen.new_path}, {chosen.question!r}), expected {accepted}")
    return 0 if len(wrong) * 20 <= len(results) else 1


if __name__ == "__main__":
    sys.exit(asyncio.run(main(*map(int, sys.argv[1:2]))))
