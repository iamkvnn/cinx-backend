# ENVIRONMENT lab machine with PostgreSQL 16, started at boot by lab-entrypoint. `learner` is a superuser role with its own
# database, reached over the unix socket (peer authentication).
FROM cinx-lab-env-ubuntu-base:1
ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get -o Acquire::http::Proxy=DIRECT -o Acquire::https::Proxy=DIRECT update \
    && apt-get -o Acquire::http::Proxy=DIRECT -o Acquire::https::Proxy=DIRECT install -y --no-install-recommends \
       postgresql postgresql-client \
    && rm -rf /var/lib/apt/lists/* \
    && service postgresql start \
    && su postgres -c "createuser --superuser learner && createdb --owner learner learner" \
    && service postgresql stop \
    && echo postgresql > /etc/lab-services
