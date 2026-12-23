"""Apply a verified charge to an interrupted chat turn. Omitting --credits is read-only."""
import argparse
import asyncio

from app.billing.credits import CreditService
from app.billing.entities import CreditReservation
from app.core.database import SessionLocal
from app.sessions.entities import AgentTurn


async def reconcile(turn_id, credits):
    async with SessionLocal() as db:
        turn = await db.get(AgentTurn, turn_id, with_for_update=True)
        if not turn or turn.error_code != "INTERRUPTED" or not turn.reservation_id:
            raise ValueError("Expected an interrupted turn with a reservation")
        hold = await db.get(CreditReservation, turn.reservation_id, with_for_update=True)
        if not hold or hold.status != "REVIEW":
            raise ValueError("No reservation awaiting review")
        if credits is None:
            print("Pending review", turn.id, hold.id, "held", hold.amount)
            return
        if not 0 <= credits <= hold.amount:
            raise ValueError("Verified charge must be between zero and the held amount")
        turn.credits_charged = await CreditService(db).settle(hold.id, credits, commit=False, reviewed=True)
        await db.commit()
        print("Reconciled", turn_id, credits)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("turn_id")
    parser.add_argument("--credits", type=int)
    args = parser.parse_args()
    asyncio.run(reconcile(args.turn_id, args.credits))
