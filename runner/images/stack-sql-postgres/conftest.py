"""Stack-owned fixtures of sql-postgres: `db`, a cursor in a transaction that is rolled back, and `query(path)`."""
import os
from pathlib import Path

import psycopg
import pytest

ROOT = Path(__file__).parent


@pytest.fixture
def db():
    with psycopg.connect(os.environ["CINX_PG_DSN"], autocommit=False) as conn:
        yield conn.cursor()
        conn.rollback()


@pytest.fixture
def query():
    return lambda path: (ROOT / path).read_text(encoding="utf-8")
