# System Design Course: Projects

Complete, working implementations of designs from the System Design course, such as a URL shortener, a rate limiter and a key-value store. Each project folder has:

- `README.md`: what the project demonstrates, which course articles it belongs to, how to run it and what to look for.
- `Dockerfile` and `docker-compose.yml`: everything runs in Docker, so nothing is installed on your machine.
- Tests that check the behavior the articles describe.

## Requirements

- Docker (Docker Desktop or Docker Engine) with Compose.

## Running a project

```bash
cd system-design/<project>
docker compose up --build
```
