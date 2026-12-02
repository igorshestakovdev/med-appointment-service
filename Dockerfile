FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY api/pom.xml api/pom.xml
COPY db/pom.xml db/pom.xml
COPY impl/pom.xml impl/pom.xml

RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

COPY api/src api/src
COPY db/src db/src
COPY impl/src impl/src

RUN ./mvnw -B -DskipTests package

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

RUN addgroup -S appgroup && adduser -S appuser -G appgroup
COPY --from=build /workspace/impl/target/impl-*.jar app.jar
RUN chown appuser:appgroup app.jar

USER appuser
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
