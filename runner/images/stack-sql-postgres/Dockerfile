# Sandbox image for stack sql-postgres: PostgreSQL 16 plus pytest and psycopg in /opt/venv. `cinx-pg-test` starts a
# throwaway server as the sandbox user, loads schema.sql then seed.sql, and runs pytest with the stack's own conftest,
# which the runner copies from /opt/stack/overlay over the work dir as a root-owned read-only file.
FROM postgres:16
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-venv \
    && rm -rf /var/lib/apt/lists/* \
    && python3 -m venv /opt/venv \
    && /opt/venv/bin/pip install --no-cache-dir pytest==8.4.2 "psycopg[binary]==3.2.13" \
    && useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
COPY conftest.py /opt/stack/overlay/conftest.py
COPY cinx-pg-test /usr/local/bin/cinx-pg-test
RUN chmod 755 /usr/local/bin/cinx-pg-test && chmod -R a+rX /opt/stack
ENV PATH=/opt/venv/bin:/usr/lib/postgresql/16/bin:$PATH
WORKDIR /work
USER runner
