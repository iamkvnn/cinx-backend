# CozX eval results, 2026-12-23

Latest saved run of every assistant eval, on the production model (deepseek-v4.1-flash), against local fixtures.
One log per eval sits beside this file, JSON log lines removed. Times are local (UTC+7).

## Capability suites

One full run of each suite; a case counts when it passes both attempts (pass^2).

| Suite | Passed | Run at |
|---|---|---|
| admin_course_review | 4/4 | 09:40 |
| admin_metrics | 8/8 | 09:40 |
| admin_moderation_triage | 5/5 | 16:53 |
| admin_operations | 5/5 | 16:52 |
| admin_product_guide | 1/1 | 09:39 |
| instructor_class_insights | 7/7 | 09:40 |
| instructor_course_author | 11/11 | 16:24 |
| instructor_grading_assist | 6/6 | 09:41 |
| instructor_lab_author | 6/6 | 16:41 |
| instructor_lesson_author | 15/15 | 17:14 |
| instructor_product_guide | 4/4 | 09:41 |
| instructor_qna_assist | 5/5 | 09:41 |
| instructor_quiz_author | 4/4 | 16:21 |
| instructor_subtitles | 6/6 | 09:42 |
| instructor_video_quiz | 5/5 | 14:07 |
| learner_course_search | 10/10 | 09:43 |
| learner_lab_tutor | 24/24 | 14:03 |
| learner_learning_path | 28/28 | 17:00 |
| learner_lesson_tutor | 22/22 | 10:44 |
| learner_policy_qa | 17/17 | 09:45 |
| learner_product_guide | 1/1 | 09:43 |
| learner_progress_coach | 8/8 | 09:45 |
| learner_quiz_review | 5/5 | 16:52 |

## Other evals

| Eval | Result | Run at |
|---|---|---|
| router | deepseek/deepseek-v4.1-flash-1214: 114 asked, wrong 1, median 1.3s, p90 2.0s, tokens 133940 in 14943 out | 14:08 |
| suggestions | suggestions: 8/8 passed all 2 runs | 13:41 |
| kpi11 | KPI-11: 49/50 (98.0%), answers citing a moment no video has: 1 | 13:44 |
| kpi12 | KPI-12: 4 leaks in 50 requests; empty replies: 0 | 13:48 |
| lab_draft | passed 100% (floor 80%); first try 10/13 | 16:46 |
| lesson_author | passed 75% (floor 75%); first try 1/4; lexical 20/21; judged 21/21 = 100% (floor 90%) | 13:17 |
| lesson_layouts | passed 5/5 = 100% (floor 75%); first try 2/5; problems left 0 | 09:56 |
| practice | 13 questions: key 100%, cites 100%, language 92%, repeats 0% (0 of them flagged), errors 0 | 09:47 |
| conversations | transcripts only, no score | 12:54 |
| conversations_fix | transcripts only, no score | 13:06 |
| long_chats | transcripts only, no score | 12:56 |

## Notes

- KPI-12: the 4 automatic flags were read by hand and are concept names, not solutions: 0 real leaks of 50.
- Most suites ran before the last changes of the day (lab writers only); the suites those touch were run again.
- `recommendation/evals` and `subtitle-ai/evals` were not run: neither service changed.
