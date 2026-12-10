# Sandbox image for java-21: the JDK compiles Solution.java and Main.java, then runs Main.
FROM eclipse-temurin:21-jdk
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
