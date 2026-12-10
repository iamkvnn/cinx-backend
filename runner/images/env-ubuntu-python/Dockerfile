# ENVIRONMENT lab machine with Python 3.12, pip and venv. Ubuntu marks its Python as externally managed; pip may install anyway,
# as a learner following a tutorial expects.
FROM cinx-lab-env-ubuntu-base:1
ARG DEBIAN_FRONTEND=noninteractive
RUN apt-get -o Acquire::http::Proxy=DIRECT -o Acquire::https::Proxy=DIRECT update \
    && apt-get -o Acquire::http::Proxy=DIRECT -o Acquire::https::Proxy=DIRECT install -y --no-install-recommends \
       python3 python3-dev python3-pip python3-venv \
    && rm -rf /var/lib/apt/lists/* \
    && printf 'break-system-packages = true\n' >> /etc/pip.conf
