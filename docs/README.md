# cinx docs

What each folder covers and when to read it. Commands and the architecture in brief:
`../CLAUDE.md`. How cinx fits with the two frontends, the business rules and one spec per feature: the workspace's `docs/README.md` (Vietnamese).

| Folder | Read it when |
|---|---|
| [`architecture/`](architecture/) | you need a service's owner, port, routes, database, Feign calls or events (`service-catalog.yaml`), or the request and event paths (`interaction-map.md`) |
| [`adr/`](adr/) | you change something an ADR decided; a new boundary or a reversed decision gets a new ADR |
| [`security/`](security/) | sign-in design, roles, permissions, token claims and validation, TOTP at sign-in; the matrix is `authorization-matrix.yaml` |
| [`commerce/`](commerce/) | plans, subscriptions, entitlements and quotas |
| [`guides/`](guides/) | you run the stack ([`local-run.md`](guides/local-run.md)), add a migration ([`flyway.md`](guides/flyway.md)), operate auth: keys, service secrets, local mail ([`auth.md`](guides/auth.md)), key anything by a lesson ([`lesson-ids.md`](guides/lesson-ids.md)) or count a day or a month ([`time.md`](guides/time.md)) |
| [`reviews/`](reviews/) | auth findings still open |

When a doc and the code or `contracts/` disagree, the code wins and the doc is corrected in
the same change.
