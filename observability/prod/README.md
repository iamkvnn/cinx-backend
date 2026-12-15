# Production observability

Storage and Grafana run on the GCP VM (`gcp/`); the VPS runs two small agents (`vps/`) that push metrics and logs
over Tailscale. Copy the whole `observability/` folder to the host, because `gcp/` mounts the dashboards and the Loki
config from the folders above it. Topology, ports and how to read it: `docs/4-operations/observability.md`.

- `gcp/`: `cp observability.env.example observability.env`, set the Grafana admin password, then `docker compose --env-file observability.env up -d`.
- `vps/`: `docker compose up -d`. Memory is capped per container; stop it with `docker compose down` if the VPS runs short.
- The GCP tailnet IP appears in `vps/prometheus-agent.yml` and `vps/promtail.yml`; change both if it changes.
