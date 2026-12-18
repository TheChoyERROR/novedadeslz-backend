# Imagen independiente de la que usa Render. El Web Adapter recibe las invocaciones
# Lambda y las entrega a Tomcat por HTTP en el mismo entorno de ejecución.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml lombok.config ./
COPY src/main ./src/main
RUN --mount=type=cache,target=/root/.m2,sharing=locked mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=public.ecr.aws/awsguru/aws-lambda-adapter:1.1.0 /lambda-adapter /opt/extensions/lambda-adapter
COPY --from=build /app/target/backend-*.jar /app/backend.jar
ENV PORT=8080 SPRING_PROFILES_ACTIVE=lambda \
    AWS_LWA_ASYNC_INIT=true AWS_LWA_READINESS_CHECK_PATH=/actuator/health/liveness \
    AWS_LWA_READINESS_CHECK_HEALTHY_STATUS=200 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+TieredCompilation -XX:TieredStopAtLevel=1 -Duser.home=/tmp -Djava.io.tmpdir=/tmp"
ENTRYPOINT ["java","-jar","/app/backend.jar"]
