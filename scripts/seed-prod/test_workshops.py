import datetime as dt
import tempfile
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

import seed_activity
import seed_policies
import workshops as w
import cohort
from reconciliation import write_checks


class WorkshopTests(unittest.TestCase):
    def test_catalog(self):
        specs = w.sp.load_courses(w.GROUPS)
        self.assertEqual({c["key"] for c in specs}, set(w.GROUPS))
        self.assertTrue(seed_activity.right_answers())
        seed_policies.validate(seed_policies.load())
        self.assertEqual(len(list(w.daily_pool())), 12)
        for course in specs:
            self.assertTrue(course["certificate"])
            lessons = [x for s in course["sections"] for x in s["lessons"]]
            self.assertEqual(["article"] * 3 + ["quiz"], [x["type"] for x in lessons])
            self.assertEqual(8, len(course["discussion"]))

    def test_full_courses_and_submissions(self):
        for course in w.sp.load_courses(["python", cohort.SALES]):
            items = [x for s in course["sections"] for x in s["lessons"]]
            self.assertEqual({"article", "lab", "video", "assignment", "quiz"}, {x["type"] for x in items})
        self.assertEqual("assignment", items[-1]["type"])
        for text, body, _, _ in cohort.WORK.values():
            self.assertTrue(cohort.assets.article_pdf(text, body).startswith(b"%PDF"))

    def test_grades_only_targeted_submissions(self):
        api = Mock()
        users = {h: h for h in cohort.WORK}
        rows = [dict(userId=h, content=x[0], id=h, version=2, score=None) for h, x in cohort.WORK.items()]
        api.call.side_effect = [dict(criteria=[], submissions=rows + [{"userId": "unrelated"}]),
            [dict(id=i, title=t, maxPoints=p) for i, (t, p) in enumerate([
                ("Đọc và tổng hợp", 4), ("Kết quả và mẫu số", 3), ("Kiểm thử ngoại lệ", 3)])], {}, {}]
        cohort.grade(api, users, "lab-report")
        grades = [c.args[2] for c in api.call.call_args_list if c.args[1].endswith("/grade")]
        self.assertEqual([9, 3], [g["total"] for g in grades])
        self.assertTrue(all(g["expectedVersion"] == 2 for g in grades))

    def test_quiz_handles_shuffled_options(self):
        api = Mock()
        api.call.side_effect = [[], {"id": "session"}, [
            dict(questionId="q", questionText="Sum", options=[
                dict(id="four", optionText="4"), dict(id="two", optionText="2")])], {}]
        cohort.quiz(api, "cid", "lid", {"questions": [dict(q="Sum", options=["2", "4"], answer=1)]})
        self.assertEqual('["four"]', api.call.call_args.args[2]["answers"][0]["userAnswer"])

    def test_social_graph(self):
        api = Mock()
        api.call.side_effect = lambda method, *a, **kw: {} if method == "GET" else {"id": "r"}
        cohort.friends(api, Mock(), {h: h for h, *_ in w.plan()})
        posts = [c.args[1] for c in api.call.call_args_list if c.args[0] == "POST"]
        self.assertEqual(20, sum(x.endswith("friend-requests") for x in posts))
        self.assertEqual(10, sum(x.endswith("accept") for x in posts))

    def test_reconciliation(self):
        specs = {c["key"]: c for c in w.sp.load_courses([cohort.SALES, *w.GROUPS, *w.timeline.PROGRAMMING])}
        ids = {k: k for k in specs}
        catalog = {k: [dict(id=f"{k}-{i}", lessonType=x["type"].upper())
                       for i, x in enumerate([x for s in c["sections"] for x in s["lessons"]])]
                   for k, c in specs.items()}
        orders = [(h + "-" + k, h, k) for h, key, extra, *_ in w.plan()
                  for k in w.targets_for(h, key, extra)]
        self.assertEqual(len(orders), 48)
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            users = {h: h for h, *_ in w.plan()}
            write_checks(folder, ids, catalog, specs, orders, users, w.plan(), dt.date.today())
            self.assertEqual(len(list(folder.glob("check-*.sql"))), 6)
            self.assertEqual((folder / "check-reportingdb.sql").read_text().count(" oid,"), 48)
            self.assertEqual((folder / "check-assistant.sql").read_text().count(" lid"), 2)
            with self.assertRaises(ValueError):
                write_checks(folder, ids, catalog, specs, [(None, "uid", "charts")], users, w.plan(), dt.date.today())

    def test_work_queue_and_history(self):
        rows = list(w.plan())
        self.assertEqual(len(set(r[0] for r in rows)), 10)
        self.assertEqual(set(r[4] for r in rows), {1, 3, 6, 7, 14, 29, 30, 45, 99, 100})
        for key in w.GROUPS:
            self.assertEqual([True, False], [r[3] for r in rows if r[1] == key])
            self.assertEqual(2, sum(r[2] == key for r in rows))
        dates = set()
        for handle, key, extra, _, days in rows:
            self.assertNotEqual(key, extra)
            targets = w.targets_for(handle, key, extra)
            ids = {k: k for k in targets}
            catalog = {k: [{"id": "l1"}] for k in targets}
            today = dt.date(2026, 1, 2)
            ages = {k: w.timeline.age(handle, i) for i, k in enumerate(targets)}
            dates.update(ages.values())
            active = set()
            for cid, _, date, *_ in w.timeline.sessions(handle, ids, catalog, targets, today):
                ago = (today-date).days
                self.assertLessEqual(ago, ages[cid])
                active.add(ago)
            self.assertTrue(set(range(min(days, 30))) <= active)
            self.assertNotIn(days, active)
        self.assertEqual(dates, set(range(30)))
        with self.assertRaises(ValueError):
            list(w.timeline.activity(handle, "live-user", ids, catalog, targets, today))

    def test_checkout_guards(self):
        for cart, preview in [([{"courseId": "other"}], {}), ([{"courseId": "course"}], {"finalAmount": 1})]:
            api = Mock()
            api.call.side_effect = [[], cart, preview]
            with self.assertRaises(RuntimeError):
                w.checkout(api, "course", "voucher")
            self.assertTrue(all(c.args[0] == "GET" for c in api.call.call_args_list))

    @patch.object(w, "user_id", return_value="sample")
    def test_rerun_preserves_handled_items(self, _):
        api = Mock()
        copy = w.sp.load_courses(["charts"])[0]["discussion"]
        api.call.side_effect = [
            [dict(userId="sample", title=copy["title"], answersCount=1)],
            [dict(userId="sample", content="[Đánh giá mẫu] " + copy["review"], reply={"id": "reply"})],
            dict(status="APPROVED")]
        w.respond(api, copy, *w.discussion(api, "cid", [], copy, True))
        self.assertEqual(3, api.call.call_count)
        self.assertTrue(all(c.args[0] == "GET" for c in api.call.call_args_list))

    def test_feature_rerun(self):
        api = Mock()
        pool = list(w.daily_pool())
        api.call.side_effect = [[{"course": {"id": "c"}}], [{"reviewId": "r"}], pool]
        w.curate(api, ["c"], ["r"], pool)
        self.assertEqual(3, api.call.call_count)


if __name__ == "__main__":
    unittest.main()
