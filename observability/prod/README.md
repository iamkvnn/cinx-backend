# Production observability

Storage and Grafana run on the GCP VM (`gcp/`); the VPS runs two small agents (`vps/`) that push metrics and logs
over Tailscale. Copy the whole `observability/` folder to the host, because `gcp/` mounts the dashboards and the Loki
config from the folders above it. Topology, ports and how to read it: `docs/4-operations/observability.md`.

- `gcp/`: `cp observability.env.example observability.env`, set the Grafana admin password, then `docker compose --env-file observability.env up -d`.
- `vps/`: `docker compose up -d`. Memory is capped per container; stop it with `docker compose down` if the VPS runs short.
- The GCP tailnet IP appears in `vps/prometheus-agent.yml` and `vps/promtail.yml`; change both if it changes.

## CozX admin queries

The Assistant container on the VPS reads the storage APIs over Tailscale. Production Compose uses
`GCP_TAILNET_IP` (default `100.111.165.16`) on TCP 9091 for Prometheus and 3100 for Loki.
Set `GCP_TAILNET_IP` in `env/prod/tailnet.env` on the VPS when the GCP node changes. The deploy workflow passes that file to Compose for interpolation.
Explicit `PROMETHEUS_URL` and `LOKI_URL` in the service environment take precedence. Remove stale
local Docker hostnames or replace them with reachable private URLs before recreating the container.
Check connectivity from the Assistant container, not just the host. The VPS push agents do not serve queries.
An empty result is distinct from a connection failure. The HTTP latency queries cover services exporting
the Micrometer HTTP metrics. The mean may be available even when histogram buckets are absent.
