FROM maven:3.9-eclipse-temurin-17 AS builder
WORKDIR /app

COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q package -DskipTests

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

COPY --from=builder /app/target/cron-collision-studio-1.0.0.jar ./app.jar
COPY --from=builder /app/target/lib ./lib
COPY public ./public
COPY migrations ./migrations

ENV PORT=8080
EXPOSE 8080

CMD ["sh", "-c", "java -cp app.jar:lib/* com.yhprojects.cronstudio.Main"]
