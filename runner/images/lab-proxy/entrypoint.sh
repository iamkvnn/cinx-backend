#!/bin/sh
# Fills the machine pool into the config, checks it, forwards Squid's logs to stdout and runs Squid in the foreground.
set -eu
: "${LAB_POOL:?LAB_POOL is required}"
sed "s#__LAB_POOL__#${LAB_POOL}#g" /etc/squid/squid.conf.template > /etc/squid/squid.conf
mkdir -p /var/log/squid
touch /var/log/squid/access.log /var/log/squid/cache.log
chown -R proxy:proxy /var/log/squid
squid -k parse -f /etc/squid/squid.conf
tail -n 0 -F /var/log/squid/access.log /var/log/squid/cache.log &
exec squid -N -f /etc/squid/squid.conf
