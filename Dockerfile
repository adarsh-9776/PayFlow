FROM eclipse-temurin:21.0.11_10-jdk-alpine AS build
WORKDIR /build
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY payment-service/pom.xml payment-service/
RUN --mount=type=cache,target=/root/.m2 \
    sed -i 's/\r$//' mvnw .mvn/wrapper/maven-wrapper.properties && \
    chmod +x mvnw && ./mvnw -B -ntp -version
COPY payment-service/src/main/ payment-service/src/main/
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -ntp -Dmaven.test.skip=true package && \
    cp payment-service/target/payment-service-*.jar /build/application.jar

FROM eclipse-temurin:21.0.11_10-jre-alpine
RUN addgroup -S -g 10001 payflow && adduser -S -D -H -u 10001 -G payflow payflow
WORKDIR /app
COPY --from=build /build/application.jar ./application.jar
USER 10001:10001
EXPOSE 8081
HEALTHCHECK --interval=10s --timeout=4s --start-period=60s --retries=5 \
    CMD wget -q -T 3 -O - http://127.0.0.1:8081/actuator/health | grep -q '"status":"UP"'
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
