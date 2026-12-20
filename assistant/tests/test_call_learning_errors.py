import unittest
from types import SimpleNamespace

from app.capabilities.instructor.common import call_learning
from app.tools.http import ToolHttpError


class _Client:
    def __init__(self, status: int):
        self.status = status

    async def request(self, *args, **kwargs):
        raise ToolHttpError(self.status, "SOME_CODE", "detail", retryable=False)


def _ctx(status: int):
    return SimpleNamespace(deps=SimpleNamespace(client=_Client(status), user=SimpleNamespace(token="t")))


class CallLearningErrorsTest(unittest.IsolatedAsyncioTestCase):
    async def test_a_403_says_the_role_does_not_allow_it(self):
        out = await call_learning(_ctx(403), "GET", "/x")
        self.assertIn("role", out["error"])

    async def test_a_404_is_not_called_a_permission_problem(self):
        out = await call_learning(_ctx(404), "GET", "/x")
        self.assertNotIn("role", out["error"])
        self.assertIn("nothing like that exists", out["error"])


if __name__ == "__main__":
    unittest.main()
