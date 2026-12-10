# ENVIRONMENT lab machine, base: Ubuntu 24.04 with user `learner`, the usual tools and the egress proxy
# settings of apt, git, pip, npm and Maven. There is no systemd: `service <name> start` works for apt-installed daemons, and
# lab-entrypoint starts the services listed in /etc/lab-services, then keeps the machine alive. The proxy is the fixed
# address http://lab-proxy:3128 on the runner's lab network; it does not resolve at build time, so the images built on this
# one install with apt's proxy switched off.
# `sudo` is installed but nobody is granted it here: the runner writes /etc/sudoers.d/learner when it starts a ROOT machine
# and never on a STANDARD one, so a STANDARD machine has no sudo rule to find. `socat` carries the supervisor's `labctl` socket.
FROM ubuntu:24.04

ARG DEBIAN_FRONTEND=noninteractive
ENV LANG=C.UTF-8

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       bash build-essential ca-certificates curl git less nano procps socat sudo unzip vim wget xz-utils zip \
    && rm -rf /var/lib/apt/lists/* \
    # the stock `ubuntu` user holds uid 1000
    && userdel -r ubuntu \
    && useradd --create-home --uid 1000 --shell /bin/bash learner \
    && mkdir -p /home/learner/lab /home/learner/.m2 \
    && chown -R learner:learner /home/learner \
    # a real machine starts a daemon when its package is installed; the stock image forbids it
    && printf '#!/bin/sh\nexit 0\n' > /usr/sbin/policy-rc.d \
    && chmod 0755 /usr/sbin/policy-rc.d

COPY files/apt-proxy.conf /etc/apt/apt.conf.d/99lab-proxy
COPY files/lab-proxy.sh /etc/profile.d/lab-proxy.sh
COPY files/pip.conf /etc/pip.conf
COPY files/npmrc /etc/npmrc
COPY files/maven-settings.xml /root/.m2/settings.xml
COPY files/maven-settings.xml /home/learner/.m2/settings.xml
COPY files/lab-entrypoint /usr/local/bin/lab-entrypoint

RUN chown learner:learner /home/learner/.m2/settings.xml \
    && chmod 0755 /usr/local/bin/lab-entrypoint \
    && git config --system http.proxy http://lab-proxy:3128 \
    && git config --system https.proxy http://lab-proxy:3128 \
    && sed -e 's/^export //' /etc/profile.d/lab-proxy.sh | grep '=' > /etc/environment \
    && touch /etc/lab-services

WORKDIR /home/learner/lab
ENTRYPOINT ["/usr/local/bin/lab-entrypoint"]
