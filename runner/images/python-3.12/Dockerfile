# Sandbox image for python-3.12 (contracts/labs/cinx-lab-runtimes.yaml). The runner starts it read-only with a tmpfs /work.
FROM python:3.12-slim
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
