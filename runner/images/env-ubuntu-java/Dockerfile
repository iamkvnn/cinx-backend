# ENVIRONMENT lab machine with JDK 21 and Maven; the proxy is in the base's Maven settings (root and learner).
FROM cinx-lab-env-ubuntu-base:1
ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get -o Acquire::http::Proxy=DIRECT -o Acquire::https::Proxy=DIRECT update \
    && apt-get -o Acquire::http::Proxy=DIRECT -o Acquire::https::Proxy=DIRECT install -y --no-install-recommends \
       maven openjdk-21-jdk-headless \
    && rm -rf /var/lib/apt/lists/*
