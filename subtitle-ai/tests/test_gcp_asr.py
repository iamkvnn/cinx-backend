import os
import unittest
from datetime import timedelta
from pathlib import Path
from types import SimpleNamespace as NS
from unittest.mock import patch


os.environ.setdefault("AWS_S3_BUCKET", "test-bucket")
os.environ.setdefault("RABBITMQ_PASSWORD", "guest")
os.environ.setdefault("LLM_MODEL", "test-model")

from app.services.asr import transcribe_audio
from app.services.gcp_asr import language_tag, parse_results


def word(text, start, end, confidence=0.0):
    return NS(word=text, start_offset=timedelta(seconds=start), end_offset=timedelta(seconds=end), confidence=confidence)


def result(text, words, code="vi-vn", end=None):
    return NS(alternatives=[NS(transcript=text, words=words)], language_code=code,
              result_end_offset=timedelta(seconds=end) if end is not None else None)


class GcpParseTest(unittest.TestCase):
    def test_a_result_becomes_a_timed_segment_and_the_language_is_the_majority_code(self):
        parsed = parse_results([
            result("Xin chào các bạn", [word("Xin", 0.2, 0.5), word("chào", 0.5, 0.9), word("các", 0.9, 1.1),
                                        word("bạn", 1.1, 1.6)]),
            result("Hôm nay học Python", [word("Hôm", 2.0, 2.3), word("nay", 2.3, 2.6)]),
            result("Hello", [word("Hello", 4.0, 4.4)], code="en-us"),
        ])
        self.assertEqual(parsed["language"], "vi")
        self.assertIsNone(parsed["language_probability"])
        first, second, _ = parsed["segments"]
        self.assertEqual((first.start, first.end, len(first.words)), (0.2, 1.6, 4))
        self.assertEqual((second.id, second.start), (1, 2.0))
        self.assertEqual(parsed["duration"], 4.4)

    def test_a_word_without_confidence_has_none_so_the_quality_report_skips_it(self):
        parsed = parse_results([result("a b", [word("a", 0, 1), word("b", 1, 2, 0.8)])])
        self.assertEqual([w.probability for w in parsed["segments"][0].words], [None, 0.8])

    def test_a_result_without_words_is_timed_from_its_end_and_an_empty_one_is_skipped(self):
        parsed = parse_results([result("Câu không có từ", [], end=3.0), result("   ", []), NS(alternatives=[])])
        [segment] = parsed["segments"]
        self.assertEqual((segment.start, segment.end), (0.0, 3.0))

    def test_no_result_is_an_undetermined_empty_transcript(self):
        self.assertEqual(parse_results([]), {"language": "und", "language_probability": None, "duration": 0.0,
                                             "segments": []})

    def test_the_job_language_is_sent_as_a_region_tag_or_auto(self):
        self.assertEqual((language_tag("vi"), language_tag("en-GB"), language_tag(""), language_tag(None)),
                         ("vi-VN", "en-GB", "auto", "auto"))


class EngineChoiceTest(unittest.TestCase):
    def test_the_gcp_engine_is_used_only_when_configured(self):
        with patch("app.services.asr.settings.ASR_ENGINE", "gcp"), \
                patch("app.services.gcp_asr.transcribe_with_gcp", return_value={"language": "vi"}) as gcp:
            self.assertEqual(transcribe_audio(Path("a.wav"), "vi")["language"], "vi")
        gcp.assert_called_once()
        with patch("app.services.asr.settings.ASR_ENGINE", "whisper"), \
                patch("app.services.asr.transcribe_with_faster_whisper", return_value={"language": "en"}) as whisper:
            self.assertEqual(transcribe_audio(Path("a.wav"))["language"], "en")
        whisper.assert_called_once()

    def test_the_gcp_engine_without_a_bucket_stops_before_any_call(self):
        from app.services.gcp_asr import transcribe_with_gcp

        with patch("app.services.gcp_asr.settings.GCP_PROJECT_ID", ""), self.assertRaises(RuntimeError):
            transcribe_with_gcp(Path("a.wav"))
