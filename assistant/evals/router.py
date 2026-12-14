"""Router accuracy on phrases that are not among any capability's examples: python -m evals.router.

Needs the configured embedding server and no chat model: a case code cannot decide counts as undecided.
Exits 1 when code decides more than one phrase wrongly.
"""

import asyncio
import sys

from app.agent import router
from app.agent.registry import registry
from app.knowledge.embedder import Embedder

HOME_IDS = ("policy_qa", "course_search", "learning_path", "progress_coach")
LESSON_IDS = ("lesson_tutor", "policy_qa", "quiz_review")
# (message, the capabilities that are a right answer; "none" means code should not be sure)
HOME = [
    ("mua nhầm khoá thì lấy lại tiền được ko", "policy_qa"), ("bao lâu thì tiền hoàn về thẻ", "policy_qa"),
    ("mình quên mật khẩu thì làm sao", "policy_qa"), ("CINX có xuất hoá đơn công ty không", "policy_qa"),
    ("chung chi co thoi han khong", "policy_qa"), ("tặng khoá học cho bạn mình được không?", "policy_qa"),
    ("can I get my money back after two weeks?", "policy_qa"), ("huỷ gia hạn tự động kiểu gì", "policy_qa"),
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


async def main() -> int:
    import app.capabilities.learner  # noqa: F401  registers the capabilities

    embedder = Embedder()
    decided, wrong = 0, []
    for ids, cases in ((HOME_IDS, HOME), (LESSON_IDS, LESSON)):
        capabilities = [registry.get(f"learner.{name}") for name in ids]
        for message, accepted in cases:
            ranked = await router.scores(message, capabilities, embedder)
            (top, best, _), second = ranked[0], ranked[1][0]
            if top - second < router.MARGIN:
                continue
            decided += 1
            if best.removeprefix("learner.") not in accepted.split(","):
                wrong.append((message, best, accepted, round(top, 2), round(top - second, 2)))
    print(f"margin {router.MARGIN}: code decides {decided}/{len(HOME) + len(LESSON)}, wrong {len(wrong)}")
    for row in wrong:
        print("  ", row)
    return 0 if len(wrong) <= 1 else 1


if __name__ == "__main__":
    sys.exit(asyncio.run(main()))
