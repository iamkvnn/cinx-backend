import os
import unittest
from unittest.mock import patch


os.environ.setdefault("AWS_S3_BUCKET", "test-bucket")
os.environ.setdefault("RABBITMQ_USER", "guest")
os.environ.setdefault("RABBITMQ_PASSWORD", "guest")
os.environ.setdefault("LLM_MODEL", "test-model")

from app.services.llm import ChatLLM, OpenAIProviderError, parse_json_object


class LlmTest(unittest.TestCase):
    def test_parse_json_from_wrapped_content(self):
        payload = parse_json_object("Here is JSON:\n```json\n{\"chunks\": [\"a\", \"b\"]}\n```")
        self.assertEqual(["a", "b"], payload["chunks"])

    def test_invalid_json_returns_empty_dict(self):
        self.assertEqual({}, parse_json_object("not json"))

    def test_a_json_array_is_not_an_object(self):
        self.assertEqual({}, parse_json_object("[1, 2]"))

    def test_the_client_is_the_shared_one_with_sdk_retries_off(self):
        llm = ChatLLM()
        with patch("app.services.llm.shared_openai_client") as factory:
            self.assertIs(factory.return_value, llm._get_client())
        self.assertEqual(0, factory.call_args.args[3])

    def test_split_subtitle_timeout_retries_then_raises(self):
        llm = ChatLLM()
        llm.api_key = "test-key"
        with (
            patch.object(llm, "_chat_json", side_effect=OpenAIProviderError("timeout")) as chat,
            patch("app.services.llm.settings.LLM_MAX_RETRIES", 3),
            patch("app.services.llm.settings.LLM_RETRY_DELAY_SECONDS", 0),
        ):
            with self.assertRaises(OpenAIProviderError):
                llm.split_subtitle_batch([{"id": 1, "text": "hello world"}], "vi")

        self.assertEqual(4, chat.call_count)

    def _chat_options(self, effort):
        llm = ChatLLM()
        llm.api_key = "test-key"
        client = patch("app.services.llm.shared_openai_client").start()
        self.addCleanup(patch.stopall)
        client.return_value.chat.completions.create.return_value.choices = [
            type("C", (), {"message": type("M", (), {"content": '{"ok": 1}'})()})()
        ]
        with patch("app.services.llm.settings.LLM_REASONING_EFFORT", effort):
            llm._chat_json("task", "system", "user", 100, 0.1)
        return client.return_value.chat.completions.create.call_args.kwargs

    def test_a_configured_reasoning_effort_is_sent_in_the_request_body(self):
        options = self._chat_options(" low ")
        self.assertEqual({"reasoning": {"effort": "low"}}, options["extra_body"])

    def test_no_reasoning_option_is_sent_when_none_is_configured(self):
        self.assertNotIn("extra_body", self._chat_options(""))


class LimitsTest(unittest.TestCase):
    def test_translation_batches_follow_the_settings(self):
        from app.services.processor import translation_batches

        items = [{"id": i, "text": "x" * 10} for i in range(5)]
        with patch("app.services.processor.settings.TRANSLATE_BATCH_MAX_CHARS", 25):
            self.assertEqual([2, 2, 1], [len(batch) for batch in translation_batches(items)])

    def test_a_failure_message_is_cut_to_the_setting(self):
        from app.services.processor import failed_payload

        with patch("app.services.processor.settings.MAX_ERROR_MESSAGE_CHARS", 5):
            self.assertEqual("abcde", failed_payload("j", "E", "abcdefgh")["errorMessage"])


if __name__ == "__main__":
    unittest.main()
