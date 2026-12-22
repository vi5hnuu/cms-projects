# One image with the three toolchains: g++ (C++20), OpenJDK 21 and Python 3.12.
FROM alpine:3.20@sha256:d9e853e87e55526f6b2917df91a2115c36dd7c696a35be12163d44e6e2a4b6bc

RUN apk add --no-cache g++ openjdk21-jdk python3

WORKDIR /app
COPY . /app
RUN sh run.sh build

# default: build all three, check them against data/expected.txt, then run the seeded stress test
CMD ["sh", "tests/run_tests.sh"]
