"""Run one live quiz in the sample instructor's Campus zone. Costs one quiz session."""
import argparse
import json
import os
import subprocess
import urllib.parse

import yaml
import seed_prod as sp
from cohort import WORK
from seed_activity import user_id


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default=os.getenv("SEED_BASE_URL"))
    parser.add_argument("--endpoint", default=os.getenv("SEED_CAMPUS_WS"))
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    script = sp.HERE.parents[1] / "campus/scripts/workshop-quiz.mjs"
    subprocess.run(["node", script, "--check"], check=True)
    if not args.apply:
        return
    if not args.base_url or not args.endpoint:
        parser.error("Set SEED_BASE_URL and SEED_CAMPUS_WS for the same environment")
    ws = urllib.parse.urlsplit(args.endpoint)
    if ws.scheme != "wss" and not (ws.scheme == "ws" and ws.hostname in {"localhost", "127.0.0.1"}):
        parser.error("Use wss or a local ws endpoint")
    api = sp.Api(args.base_url)
    domain = yaml.safe_load((sp.CONTENT / "people.yaml").read_text(encoding="utf-8"))["email_domain"]
    passwords = sp.accounts()
    tokens = []
    for handle in ["minh-tuan", *WORK]:
        email = f"{handle}@{domain}"
        api.login(email, passwords[email], "WEB")
        if not user_id(api).startswith("c1c1"):
            raise ValueError("Expected sample account")
        tokens.append(api.token)
        if handle == "minh-tuan":
            path = "/api/v1/campus/zones/mine"
            mine = api.call("GET", path)
            if not mine["canHost"] or not mine["plan"]["leaderboard"]:
                raise RuntimeError("Campus hosting and leaderboard required")
            zone = mine["zone"] or api.call("PUT", path, {"title": "Python cuối tuần", "subtitle": "Đố nhanh về hóa đơn và dữ liệu"})
    data = json.dumps(dict(tokens=tokens, zoneId=zone["id"], endpoint=args.endpoint))
    subprocess.run(["node", script], input=data, text=True, check=True, timeout=150)


if __name__ == "__main__":
    main()
