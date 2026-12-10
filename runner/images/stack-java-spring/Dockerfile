# Sandbox image for stack java-spring-boot. /opt/m2 is warmed by a real `mvn test` of the catalog's template (build.sh puts it in
# ./template): `dependency:go-offline` does not fetch Surefire's JUnit Platform provider, a test run does. `mvn -o test`
# then proves nothing is missing. The runner copies /opt/stack/overlay over the work dir as root-owned read-only files.
FROM maven:3.9.16-eclipse-temurin-21
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
COPY pom.xml /opt/stack/overlay/pom.xml
COPY template/ /tmp/warm/
RUN cp /opt/stack/overlay/pom.xml /tmp/warm/pom.xml \
    && cd /tmp/warm \
    && mvn -B -q -Dmaven.repo.local=/opt/m2 test \
    && mvn -B -q -o -Dmaven.repo.local=/opt/m2 test \
    && chmod -R a+rX /opt/m2 /opt/stack && rm -rf /tmp/warm
WORKDIR /work
USER runner
