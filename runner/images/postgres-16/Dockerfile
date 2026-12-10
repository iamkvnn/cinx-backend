# Sandbox image for postgres-16: the runner starts a throwaway server from /work/pgdata (tmpfs) as a non-root user.
FROM postgres:16
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
