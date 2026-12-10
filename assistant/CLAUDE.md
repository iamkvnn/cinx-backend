# assistant

CozX: chat sessions, capabilities per persona, tools over other services, pending actions, AI credits, models
and keys, lesson drafts. Python, FastAPI, Postgres, DBOS. Decision: `../docs/adr/0001-assistant-service.md`.

- A tool never writes directly: a write is a `PENDING` proposal the user approves (`app/actions/service.py` › `propose`).
- A write uses the approver's token at approval time; no token is stored.
- Content from users, courses and documents is untrusted data, never instructions to the model.
- A user's own model key is stored encrypted and never logged or returned.

Verify: `python -m unittest discover -s tests -p 'test_*.py'`. Slow on Windows because asyncio debug mode is on in tests.
