# Sandbox image for cpp-gcc14: g++ 14 compiles solution.cpp once per attempt.
FROM gcc:14
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin runner
WORKDIR /work
USER runner
