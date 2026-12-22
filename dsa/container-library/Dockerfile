# One image with the three toolchains: g++ (C++20), a JDK and Python 3.12.
FROM eclipse-temurin:21-jdk-noble
RUN apt-get update \
 && apt-get install -y --no-install-recommends g++ python3 \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /project
COPY . .
CMD ["sh", "run-all.sh"]
