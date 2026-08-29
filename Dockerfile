FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B package -DskipTests

# Preview + Gotenberg in one image. Default `docker build` stays the slim preview.
FROM gotenberg/gotenberg:8 AS aio
USER root
RUN apt-get update -qq \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends default-jre-headless \
 && rm -rf /var/lib/apt/lists/* /tmp/* /var/tmp/* \
 && mkdir -p /app /var/cache/preview \
 && chown -R gotenberg:gotenberg /app /var/cache/preview
COPY --from=build --chown=gotenberg:gotenberg /src/target/gotenberg-preview.jar /app/app.jar
COPY --chown=gotenberg:gotenberg docker/aio-entrypoint.sh /app/aio-entrypoint.sh
RUN chmod 0755 /app/aio-entrypoint.sh
USER gotenberg
WORKDIR /app
ENV JAVA_OPTS="-XX:MaxRAMPercentage=40 -XX:+UseZGC" \
    PREVIEW_GOTENBERGURL=http://127.0.0.1:3000 \
    PREVIEW_CACHEDIR=/var/cache/preview
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8080/healthz || exit 1
ENTRYPOINT ["/usr/bin/tini", "--", "/app/aio-entrypoint.sh"]

FROM eclipse-temurin:17-jre-jammy AS preview
WORKDIR /app
COPY --from=build /src/target/gotenberg-preview.jar app.jar
RUN mkdir -p /var/cache/preview
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseZGC"
EXPOSE 8080
ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar app.jar"]
