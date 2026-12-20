import unittest

import httpx
from fastapi import FastAPI
from fastapi.exceptions import RequestValidationError

from tests import support


MANAGE = "assistant.capability.manage.any"


class AddedModelReachesUsersTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        from app.api import models as user_models
        from app.api import models_admin
        from app.core.database import get_db
        from app.core.problem import ProblemDetailException, problem_detail_exception_handler, validation_exception_handler
        from app.models.service import ModelCatalog
        from app.models.vault import Vault
        from app.security.auth import current_user

        self.sessions = await support.memory_store(self)
        async with self.sessions() as db:
            provider = await ModelCatalog(db, Vault(support.VAULT_KEY)).save_provider(
                "admin", None, kind="anthropic", label="Claude", api_key="sk-ant-platform-0000000000wxyz")
            self.provider_id = provider.id

        app = FastAPI()
        app.include_router(models_admin.router)
        app.include_router(user_models.router)
        app.add_exception_handler(ProblemDetailException, problem_detail_exception_handler)
        app.add_exception_handler(RequestValidationError, validation_exception_handler)

        async def db():
            async with self.sessions() as session:
                yield session

        self.who = support.user("a1", permissions={MANAGE, "assistant.agent.use.admin"}, mfa=True)
        self.current_user = current_user
        app.dependency_overrides[get_db] = db
        self.app = app
        self.http = httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test")
        self.addAsyncCleanup(self.http.aclose)
        self.app.dependency_overrides[current_user] = lambda: self.who

    async def as_user(self, user, method, path, **kwargs):
        self.app.dependency_overrides[self.current_user] = lambda: user
        return await self.http.request(method, path, **kwargs)

    # TC-MODEL-01-01
    async def test_a_model_added_and_switched_on_is_listed_for_users_on_the_next_get(self):
        learner = support.user("u1")
        created = await self.http.post("/api/v1/assistant/admin/models",
                                       json={"providerId": self.provider_id, "modelName": "claude-new-1", "label": "Claude New"})
        self.assertEqual(created.status_code, 201)
        entry_id = created.json()["id"]
        before = await self.as_user(learner, "GET", "/api/v1/assistant/models")
        self.assertNotIn(f"platform:{entry_id}", [i["ref"] for i in before.json()["items"]])

        switched = await self.as_user(self.who, "PUT", f"/api/v1/assistant/admin/models/{entry_id}", json={"platformEnabled": True})
        self.assertEqual(switched.status_code, 200)
        after = await self.as_user(learner, "GET", "/api/v1/assistant/models")
        items = {i["ref"]: i for i in after.json()["items"]}
        self.assertIn(f"platform:{entry_id}", items)
        self.assertEqual(items[f"platform:{entry_id}"]["label"], "Claude New")


if __name__ == "__main__":
    unittest.main()
