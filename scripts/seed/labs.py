"""Authors the exercise of a lab lesson and publishes the revision the runner validated."""
import os
import pathlib
import time

import yaml

from api import Api, rows_of

HERE = pathlib.Path(__file__).resolve().parent


def package_path(template):
    local = HERE / "labs" / f"{template}.lab.yaml"
    if local.is_file():
        return local
    return HERE.parents[1] / "learning/src/main/resources/lab-templates" / local.name


def publish(api: Api, cid: str, lid: str, template: str):
    """Publish only the exact revision validated by the runner."""
    base = f"/api/v1/courses/{cid}/lessons/{lid}/lab"
    path = package_path(template)
    if path.parent == HERE / "labs" or template in {"project-react-counter", "env-nginx-proxy"}:
        package = yaml.safe_load(path.read_text(encoding="utf-8"))
        draft = dict(package["lab"], kind=package["kind"])
        api.call("POST", base, {k: draft[k] for k in ("kind", "mode", "stackId", "imageId") if k in draft})
        if draft["kind"] == "ENVIRONMENT":
            # The environment service starts validation only after saving its imported draft.
            draft = api.call("PUT", base, params={"check": "false"}, json=draft)["draft"]
    else:
        draft = api.call("POST", f"{base}/from-template/{template}")["draft"]
    if draft["kind"] == "ENVIRONMENT":
        digest = draft["draftHash"]
        api.call("POST", base + "/checks", {"contentHash": digest})
    else:
        saved = api.call("PUT", base, params={"check": "true"}, json=draft)["draft"]
        digest = saved["draftHash" if draft["kind"] == "PROJECT" else "contentHash"]
    for tick in range(int(os.environ.get("SEED_LAB_WAIT", "600")) // 5):
        check = api.call("GET", base + "/validation")
        if check and check["contentHash"] == digest:
            if check["status"] == "PASSED":
                release = api.call("POST", base + "/releases", {"contentHash": digest})
                if release["status"] != "PUBLISHED" or release["contentHash"] != digest:
                    raise RuntimeError(f"{template} not published: {release['status']}")
                return
            if check["status"] == "FAILED":
                raise RuntimeError(f"{template} check failed: {check.get('issues')}")
        if tick % 6 == 0:
            print(f"    lab check: {check and check.get('status')}")
        time.sleep(5)
    raise RuntimeError("the lab check did not finish in time (is the lab runner reachable?)")


def approve_reviews(api: Api, course_ids: set):
    """A ROOT lab release waits for an admin; a CODE lab publishes at once and leaves nothing to approve here."""
    try:
        pending = rows_of(api.call("GET", "/api/v1/admin/lab-reviews", params={"status": "PENDING_REVIEW", "size": 100}))
        for review in pending:
            if review.get("courseId") in course_ids:
                api.call("POST", f"/api/v1/admin/lab-reviews/{review['releaseId']}/approve")
                print(f"  lab release approved: {review.get('lessonTitle')}")
    except RuntimeError as e:
        print(f"  lab review step failed: {e}")
