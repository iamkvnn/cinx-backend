"""Prints a shell script that creates the Stripe products and prices of plans.yaml (test mode only) and prints their ids.

    py -3.14 plans_stripe.py > .cache/stripe_run.sh
    ssh <host> 'bash -s' < .cache/stripe_run.sh > .cache/plan-refs.json     # then: plans_sql.py --refs .cache/plan-refs.json

It runs where the commerce env file lives: the secret key is read there and never printed, and the script refuses a key
that is not `sk_test_`. A product is found again by its `cinx_plan` metadata and a price by its lookup key, so a second run
creates nothing.
"""
import json
import sys
from pathlib import Path

import yaml

HERE = Path(__file__).resolve().parent
ENV_FILE = "/opt/cinx/env/prod/commerce.env"

REMOTE = r'''set -e
KEY=$(grep '^STRIPE_SECRET_KEY=' __ENV__ | cut -d= -f2- | tr -d '"' | tr -d "'")
case "$KEY" in sk_test_*) ;; *) echo "refusing: the key is not a test key"; exit 1;; esac
export STRIPE_SECRET_KEY="$KEY"
python3 - <<'PY'
import json, os, urllib.request, urllib.parse, urllib.error
SPEC = json.loads(__SPEC__)
KEY = os.environ["STRIPE_SECRET_KEY"]
def call(method, path, form=None):
    data = urllib.parse.urlencode(form).encode() if form else None
    req = urllib.request.Request("https://api.stripe.com" + path, data=data, method=method,
        headers={"Authorization": "Bearer " + KEY, "Stripe-Version": "2024-06-20"})
    try:
        return json.load(urllib.request.urlopen(req, timeout=30))
    except urllib.error.HTTPError as e:
        raise SystemExit("Stripe %s %s -> %s %s" % (method, path, e.code, e.read().decode()[:300]))
products = {p["metadata"].get("cinx_plan"): p for p in call("GET", "/v1/products?limit=100&active=true")["data"] if p.get("metadata", {}).get("cinx_plan")}
out = {}
for code, s in SPEC.items():
    prod = products.get(code)
    if not prod:
        prod = call("POST", "/v1/products", [("name", s["name"]), ("description", s["description"]), ("metadata[cinx_plan]", code)])
    out[code] = {"product": prod["id"]}
    for key in ("month", "year"):
        lookup = "cinx_%s_%s" % (code.lower(), key)
        found = call("GET", "/v1/prices?active=true&lookup_keys[]=" + lookup)["data"]
        if found:
            price = found[0]
            assert price["unit_amount"] == s[key] and price["currency"] == "vnd", "existing price differs: " + lookup
        else:
            price = call("POST", "/v1/prices", [("product", prod["id"]), ("currency", "vnd"), ("unit_amount", s[key]),
                ("recurring[interval]", key), ("lookup_key", lookup), ("nickname", s["name"] + " / " + key), ("metadata[cinx_plan]", code)])
        out[code][key] = price["id"]
print(json.dumps(out))
PY
'''


def main():
    catalog = yaml.safe_load((HERE / "plans.yaml").read_text(encoding="utf-8"))
    spec = {code: {"name": p["name"]["vi"], "description": p["description"]["vi"], "month": p["month"], "year": p["year"]}
            for code, p in catalog["plans"].items() if "month" in p}
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    sys.stdout.write(REMOTE.replace("__ENV__", ENV_FILE).replace("__SPEC__", repr(json.dumps(spec))))


if __name__ == "__main__":
    main()
