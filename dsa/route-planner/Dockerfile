# One image with the three toolchains: C++ (g++), Java 21 and Python 3.
FROM eclipse-temurin:21-jdk-noble
RUN apt-get update \
 && apt-get install -y --no-install-recommends g++ python3 \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /project
COPY . .
RUN g++ -std=c++20 -O2 -o cpp/planner cpp/planner.cpp \
 && javac -d java/out java/Planner.java
CMD ["sh", "tests/run_all.sh"]
