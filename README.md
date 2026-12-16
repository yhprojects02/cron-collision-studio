# Cron Collision Studio

A **Java 17** timezone-aware cron overlap inspector, job-storm detector, and auto-stagger optimizer built for backend, SRE, and Spring/Kubernetes teams.

When multiple teams schedule nightly billing, MyInvois e-Invoice batches, database snapshots, or `*/15` microservice syncs across `Asia/Kuala_Lumpur`, `Asia/Singapore`, `UTC`, `America/New_York`, and `Europe/London`, hidden midnight and DST collisions can exhaust connection pools all at once. **Cron Collision Studio** simulates exact UTC firing timelines, exposes concurrent storms, and generates staggered **Spring `@Scheduled`** and **Kubernetes `CronJob`** schedules in one click.

## Key Capabilities

- **5-Field Unix & 6-Field Spring Cron Engine (`CronExpression.java`)**: Parses standard Unix schedules (`0 0 * * *`, `*/15 * * * *`) and 6-field Spring `@Scheduled` expressions (`0 */15 * * * *`), evaluating exact UTC firing instants across IANA timezones (`java.time.ZoneId`) including DST transitions.
- **Job-Storm & Near-Miss Sweeper (`CollisionEngine.java`)**: Sweeps minute-by-minute across 24h / 48h / 72h horizons to compute peak concurrent load, exact same-minute storms, and execution-window near-misses within a configurable guard buffer.
- **One-Click Prime-Minute Staggering**: Automatically shifts colliding jobs using prime-minute offsets (`0, 7, 17, 29, 41, 53`) and exports drop-in **Spring `@Scheduled` Java** and **Kubernetes `CronJob` YAML** with `concurrencyPolicy: Forbid`.
- **PostgreSQL Audit Persistence (`AuditStore.java`)**: Auto-applies `migrations/001_init.sql` into an isolated `cron_collision_studio` schema via PostgreSQL JDBC (`org.postgresql:postgresql`), with graceful in-memory fallback when `DATABASE_URL` is omitted or unreachable.

## Local Development

```bash
cp .env.example .env
mvn package -DskipTests
java -cp "target/cron-collision-studio-1.0.0.jar:target/lib/*" com.yhprojects.cronstudio.Main
```

Open `http://localhost:8080` in your browser.

## Deployment (Docker & Dokploy / GHCR)

```bash
docker run -d -p 8080:8080 \
  -e PORT=8080 \
  -e DATABASE_URL="postgresql://user:pass@host:5432/all_projects?sslmode=require" \
  ghcr.io/yhprojects02/cron-collision-studio:latest
```
