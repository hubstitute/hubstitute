# Built from the jar that `mvn package` produces:
#   mvn package && docker build -t hubstitute hubstitute-server
# The jar is split into Spring Boot's layers, so dependency layers are reused across builds.

FROM eclipse-temurin:27-jre AS extract
WORKDIR /extract
COPY target/hubstitute-server-*.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --launcher --destination layers

FROM eclipse-temurin:27-jre
RUN useradd --system --uid 10001 --home-dir /app --shell /usr/sbin/nologin hubstitute \
    && mkdir -p /var/lib/hubstitute && chown hubstitute /var/lib/hubstitute
WORKDIR /app
COPY --from=extract /extract/layers/dependencies/ ./
COPY --from=extract /extract/layers/spring-boot-loader/ ./
COPY --from=extract /extract/layers/snapshot-dependencies/ ./
COPY --from=extract /extract/layers/application/ ./
USER hubstitute
# The bare git repositories (DESIGN.md §6); a volume, so that they outlive the container.
ENV HUBSTITUTE_DATA_DIR=/var/lib/hubstitute
VOLUME /var/lib/hubstitute
EXPOSE 8080
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
