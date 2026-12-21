#!/usr/bin/env python3
"""Create or update curated featured learning paths from published seed courses."""
import argparse
import getpass
import os
import pathlib
import sys

import yaml

import seed_prod as sp

HERE = pathlib.Path(__file__).resolve().parent
FEATURED_PATHS = "/api/v1/learning/admin/featured/paths"


def load_plan():
    raw = yaml.safe_load((HERE / "content" / "featured-paths.yaml").read_text(encoding="utf-8"))
    specs = {course["key"]: course for course in sp.load_courses(None)}
    paths = raw.get("paths", [])
    names = [path["name"] for path in paths]
    if len(names) != len(set(names)):
        raise ValueError("Featured path names must be unique in the seed")
    for path in paths:
        courses = path.get("courses", [])
        if not courses or len(courses) > 12:
            raise ValueError(f"{path['name']}: choose between 1 and 12 courses")
        for course in courses:
            if course["key"] not in specs:
                raise ValueError(f"{path['name']}: unknown course key {course['key']}")
            if not course.get("phase", "").strip() or len(course["phase"].strip()) > 120:
                raise ValueError(f"{path['name']}: each course needs a phase name of 1 to 120 characters")
        if len(path.get("outcomes", [])) > 5 or any(len(line) > 120 for line in path.get("outcomes", [])):
            raise ValueError(f"{path['name']}: at most five outcomes of 120 characters each")
    return paths, specs


def published_course(api, spec):
    rows = sp.rows_of(api.call("GET", "/api/v1/courses", params={"query": spec["title"], "size": 100}))
    matches = [course for course in rows if course.get("title") == spec["title"]]
    if len(matches) != 1:
        raise RuntimeError(f"Expected one published course titled {spec['title']!r}; found {len(matches)}")
    course = matches[0]
    curriculum = api.call("GET", f"/api/v1/courses/{course['id']}/curriculum")
    lessons = [lesson for section in curriculum.get("sections", []) for lesson in section.get("lessons", [])]
    expected = [(lesson["title"], lesson["type"].upper())
                for section in spec["sections"] for lesson in section["lessons"]]
    actual = [(lesson.get("title"), lesson.get("lessonType")) for lesson in lessons]
    if actual != expected:
        raise RuntimeError(f"Published curriculum differs from seed content for {spec['key']}; refusing to curate a stale path")
    if any(not lesson.get("id") for lesson in lessons):
        raise RuntimeError(f"Published curriculum for {spec['key']} contains a lesson without a stable id")
    return course, lessons


def request_body(path, specs, api):
    course_ids, items = [], []
    catalog = {}
    for entry in path["courses"]:
        key = entry["key"]
        if key not in catalog:
            catalog[key] = published_course(api, specs[key])
        course, lessons = catalog[key]
        course_ids.append(course["id"])
        for lesson in lessons:
            items.append({"courseId": course["id"], "lessonId": lesson["id"],
                          "orderIndex": len(items), "phase": entry["phase"].strip()})
    if not items:
        raise RuntimeError(f"{path['name']}: no published lessons found")
    return {
        "name": path["name"], "roleTitle": path["roleTitle"],
        "estimatedMonths": path["estimatedMonths"], "hoursPerWeek": path["hoursPerWeek"],
        "active": True, "courseIds": course_ids, "items": items,
        "description": path["description"], "outcomes": path.get("outcomes", []),
    }


def main():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default=os.getenv("SEED_BASE_URL"))
    parser.add_argument("--dry-run", action="store_true", help="validate path metadata without calling the API")
    args = parser.parse_args()
    paths, specs = load_plan()
    if args.dry_run:
        for path in paths:
            count = sum(len(section["lessons"]) for entry in path["courses"]
                        for section in specs[entry["key"]]["sections"])
            print(f"{path['name']}: {len(path['courses'])} courses, {count} lessons")
        print("Featured path seed is valid.")
        return
    if not args.base_url:
        parser.error("--base-url (or SEED_BASE_URL) is required")

    admin_email = os.environ.get("SEED_ADMIN_EMAIL") or input("Admin email: ").strip()
    admin_password = os.environ.get("SEED_ADMIN_PASSWORD") or getpass.getpass("Admin password: ")
    api = sp.Api(args.base_url)
    api.login(admin_email, admin_password, "ADMIN", sp.totp_prompt)
    existing = sp.rows_of(api.call("GET", FEATURED_PATHS))
    by_name = {row["name"]: row for row in existing}
    if len(by_name) != len(existing):
        raise RuntimeError("Duplicate featured path names exist; resolve them before seeding")
    for path in paths:
        body = request_body(path, specs, api)
        current = by_name.get(path["name"])
        if current:
            result = api.call("PUT", f"{FEATURED_PATHS}/{current['id']}", body)
            action = "updated"
        else:
            result = api.call("POST", FEATURED_PATHS, body)
            action = "created"
        expected = [(item["courseId"], item["lessonId"], item["orderIndex"], item["phase"])
                    for item in body["items"]]
        saved = [(item.get("courseId"), item.get("lessonId"), item.get("orderIndex"), item.get("phase"))
                 for item in result.get("items", [])]
        if saved != expected:
            raise RuntimeError(f"{path['name']}: API returned a different lesson order or phase")
        path_id = result.get("id") or current["id"]
        public = api.call("GET", f"/api/v1/learning/featured-paths/{path_id}")
        public_items = [(item.get("courseId"), item.get("lessonId"), item.get("orderIndex"), item.get("phase"))
                        for item in public.get("items", [])]
        if public_items != expected:
            raise RuntimeError(f"{path['name']}: public learner template does not return the curated lessons and phases")
        print(f"{action}: {path['name']} ({len(body['courseIds'])} courses, {len(body['items'])} lessons, "
              f"{len(set(item['phase'] for item in body['items']))} phases)")
    print("Featured paths saved with explicit lesson order and phase groups.")


if __name__ == "__main__":
    sys.exit(main())
