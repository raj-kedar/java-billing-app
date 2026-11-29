# ---------- Stage 1: compile + test (JDK) ----------
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /src
COPY src ./src

# Compile the app
RUN javac -d out $(find src/main/java -name "*.java")

# Compile and run the tests. If any test fails, the Docker build fails
# and Cloud Build stops before pushing or deploying.
RUN javac -cp out -d test-out $(find src/test/java -name "*.java") \
 && java -cp out:test-out billing.BillingServiceTest

# Package into a runnable jar
RUN jar --create --file app.jar --main-class billing.App -C out .

# ---------- Stage 2: small runtime image (JRE only) ----------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Run as a non-root user
RUN addgroup -S app && adduser -S app -G app
COPY --from=build /src/app.jar /app/app.jar
USER app

# Cloud Run sets PORT (default 8080); the app reads it.
ENV PORT=8080
EXPOSE 8080

# Small memory footprint for a 512 MiB Cloud Run instance
ENTRYPOINT ["java", "-XX:+UseSerialGC", "-XX:MaxRAMPercentage=75", "-XX:TieredStopAtLevel=1", "-jar", "/app/app.jar"]
