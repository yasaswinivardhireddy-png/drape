# Build context is the repository root (the index mapping is shared with the Go indexer).
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY api/pom.xml api/pom.xml
RUN mvn -f api/pom.xml -B -ntp -q dependency:go-offline || true
COPY indexer/internal/es/styles-mapping.json indexer/internal/es/styles-mapping.json
COPY api/src api/src
RUN mvn -f api/pom.xml -B -ntp -q -DskipTests package

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 drape
COPY --from=build /src/api/target/drape-api.jar /app/drape-api.jar
USER drape
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/drape-api.jar"]