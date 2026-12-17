# Removing the old demo seed from prod

Prod holds the demo seed from `scripts/seed`: ids starting with `5eed`, accounts at `@seed.example.com`, files under
`seed/` on the CDN. Nothing here has been run. Do it before loading the new set, and only after a database backup.

## What it deletes

`seed.py reset` deletes by marker only: rows whose id or `user_id` starts with `5eed`, auth accounts at
`@seed.example.com`, and `seed/` in the bucket. It also removes any **real** user's enrollment, review or order that
points at a seed course, because those rows hold a seed `course_id`. Check first, on the server:

```sql
-- learningdb: real users attached to seed courses
SELECT COUNT(*) FROM course_enrollment WHERE course_id LIKE '5eed%' AND user_id NOT LIKE '5eed%';
-- commercedb: real orders containing a seed course
SELECT COUNT(DISTINCT order_id) FROM commerce_order_item i JOIN commerce_order o ON o.id = i.order_id
WHERE i.course_id LIKE '5eed%' AND o.user_id NOT LIKE '5eed%';
```

Both zero: safe. Otherwise decide what happens to those users before going on.

## Steps (on the VPS, repository checked out)

1. Back up: `docker exec mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --all-databases' > backup.sql`
2. `python3 scripts/seed/seed.py reset`. The default container name `mysql` matches `docker-compose.prod.yml`; the script
   notes that `cinx-minio` is not running and leaves the files.
3. Remove `seed/` from the CDN bucket with the provider's tool.
4. Restart learning, commerce and reporting, or flush their Redis keys, so no cached catalog shows the old courses.
5. Then load the new set (README).

Recommendations and the assistant keep whatever they learned from seed events; they fill again from real activity.
