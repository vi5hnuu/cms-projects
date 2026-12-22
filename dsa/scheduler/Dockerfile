# One image with the three toolchains: C++ (g++), Java 21 and Python 3.
FROM eclipse-temurin:21-jdk-noble
RUN apt-get update \
 && apt-get install -y --no-install-recommends g++ python3 \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /project
COPY . .
RUN python3 data/gen_big.py 2026 > data/big.txt \
 && g++ -std=c++20 -O2 -Wall -Wextra -o cpp/scheduler cpp/scheduler.cpp \
 && javac -Xlint:all -d java/out java/Scheduler.java
CMD ["sh", "tests/run_all.sh"]
