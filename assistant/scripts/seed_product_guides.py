"""Run once per deployment from assistant with python -m scripts.seed_product_guides."""
import asyncio

from app.core.database import SessionLocal, engine, import_entities
from app.knowledge.guides import sync_guides
from app.knowledge.service import KnowledgeService


async def main() -> None:
    import_entities()
    try:
        async with SessionLocal.begin() as db:
            counts = await sync_guides(KnowledgeService(db))
        print(counts)
    finally:
        await engine.dispose()


if __name__ == "__main__":
    asyncio.run(main())
