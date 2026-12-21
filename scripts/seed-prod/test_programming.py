import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock

import yaml

import seed_prod as sp
import timeline


class ProgrammingTests(unittest.TestCase):
    def test_programming_catalog(self):
        courses = sp.load_courses(timeline.PROGRAMMING)
        self.assertEqual(len(courses), 8)
        kinds = []
        for c in courses:
            lessons = [x for s in c["sections"] for x in s["lessons"]]
            self.assertTrue(c["requires_lab"])
            self.assertEqual(set(x["type"] for x in lessons), {"article", "lab", "quiz", "assignment"})
            for item in lessons:
                if item["type"] != "lab":
                    continue
                package = yaml.safe_load(sp.package_path(item["template"]).read_text(encoding="utf-8"))
                kinds.append(package["kind"])
                self.assertEqual(item["minutes"], package["lab"]["estimatedMinutes"])
                if package["kind"] == "PROJECT":
                    roles = {f["role"] for f in package["lab"]["files"]}
                    self.assertTrue({"EDITABLE", "VISIBLE_TEST", "HIDDEN_TEST"} <= roles)
                if package["kind"] == "ENVIRONMENT":
                    self.assertEqual(package["lab"]["profile"], "STANDARD")
                    for step in package["lab"]["steps"]:
                        self.assertTrue(step["checkScript"] and step["solveScript"])
        self.assertCountEqual(kinds, ["CODE"]*4 + ["PROJECT"]*5 + ["ENVIRONMENT"]*3)

    def test_lab_release_protocol(self):
        for template, kind in [("java-stock", "CODE"), ("project-react-counter", "PROJECT"),
                               ("env-postgres-backup", "ENVIRONMENT")]:
            with self.subTest(kind=kind):
                api = Mock()
                draft = {"draft": {"kind": kind, ("contentHash" if kind == "CODE" else "draftHash"): "digest"}}
                api.call.side_effect = [draft, draft, dict(contentHash="digest", status="PASSED"),
                                        dict(status="PUBLISHED", contentHash="digest")]
                sp._lab(api, "cid", "lid", template)
                second = api.call.call_args_list[1].args
                if kind == "ENVIRONMENT":
                    self.assertTrue(second[1].endswith("/checks"))
                else:
                    self.assertEqual(second[0], "PUT")
                self.assertTrue(api.call.call_args.args[1].endswith("/releases"))

    def test_failed_check_never_publishes(self):
        api = Mock()
        api.call.side_effect = [{}, {"draft": {"contentHash": "v1"}}, dict(status="FAILED", contentHash="v1")]
        with self.assertRaises(RuntimeError):
            sp._lab(api, "c", "l", "java-window")
        self.assertEqual(api.call.call_count, 3)

    @unittest.skipUnless(shutil.which("javac") and shutil.which("java") and shutil.which("node"), "Needs Java and Node")
    def test_reference_programs(self):
        for key in ("java-stock", "java-window", "js-cart", "code-js-word-count"):
            lab = yaml.safe_load(sp.package_path(key).read_text(encoding="utf-8"))["lab"]
            lang = lab["languages"][0]
            with tempfile.TemporaryDirectory() as tmp:
                if lang["runtimeId"] == "java-21":
                    Path(tmp, "Main.java").write_text(lang["solutionCode"], encoding="utf-8")
                    subprocess.run(["javac", "--release", "21", "-encoding", "UTF-8", "Main.java"],
                                   cwd=tmp, check=True, timeout=30)
                    cmd = ["java", "-cp", tmp, "Main"]
                else:
                    cmd = ["node", "-e", lang["solutionCode"]]
                for case in lab["cases"]:
                    with self.subTest(key=key, name=case["name"]):
                        result = subprocess.run(cmd, cwd=tmp, check=True, timeout=10,
                                                input=case["input"].encode(), stdout=subprocess.PIPE)
                        self.assertEqual(result.stdout.decode().split(), case["expected"].split())
