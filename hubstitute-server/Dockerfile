# Built from the jar and the executor jars that `mvn package` produces:
#   mvn package && docker build -t hubstitute hubstitute-server
# The jar is split into Spring Boot's layers, so dependency layers are reused across builds.
#
# HUBSTITUTE_EXECUTOR picks the workflow executor (DESIGN.md §8, §11): `none` (the default: runs
# stay queued) or `act`, which runs them with the bundled act binary in the container runtime at
# HUBSTITUTE_EXECUTOR_ACT_DOCKER_HOST.

FROM docker.io/library/eclipse-temurin:27-jre AS extract
WORKDIR /extract
COPY target/hubstitute-server-*.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --launcher --destination layers

# nektos/act (MIT), a pinned release checked against its SHA-256.
FROM docker.io/library/alpine:3.23 AS act
ARG TARGETARCH
ARG ACT_VERSION=0.2.99
RUN case "${TARGETARCH:-amd64}" in \
      amd64) archive=act_Linux_x86_64.tar.gz \
             sha256=244abf6b011257ae959be907d618a8243863991020190c9107e151b545e32cdd ;; \
      arm64) archive=act_Linux_arm64.tar.gz \
             sha256=e7544abd0d74a06fd63a158a45c0f935c54a3f8759bf4c615034b1eb66d3a950 ;; \
      *) echo "act isn't available for ${TARGETARCH}" >&2; exit 1 ;; \
    esac \
    && wget -q -O /tmp/act.tar.gz \
       "https://github.com/nektos/act/releases/download/v${ACT_VERSION}/${archive}" \
    && echo "${sha256}  /tmp/act.tar.gz" | sha256sum -c - \
    && tar -xzf /tmp/act.tar.gz -C /usr/local/bin act

FROM docker.io/library/eclipse-temurin:27-jre
# A writable home: JGit keeps its config there, and act its caches.
RUN useradd --system --uid 10001 --create-home --home-dir /home/hubstitute \
      --shell /usr/sbin/nologin hubstitute \
    && mkdir -p /var/lib/hubstitute && chown hubstitute /var/lib/hubstitute
COPY --from=act /usr/local/bin/act /usr/local/bin/act
WORKDIR /app
COPY --from=extract /extract/layers/dependencies/ ./
COPY --from=extract /extract/layers/spring-boot-loader/ ./
COPY --from=extract /extract/layers/snapshot-dependencies/ ./
COPY --from=extract /extract/layers/application/ ./
COPY target/executors/ /app/executors/
USER hubstitute
# The bare git repositories (DESIGN.md §6); a volume, so that they outlive the container.
ENV HUBSTITUTE_DATA_DIR=/var/lib/hubstitute
ENV HUBSTITUTE_EXECUTOR=none
VOLUME /var/lib/hubstitute
EXPOSE 8080
# Spring Boot's PropertiesLauncher adds the chosen executor's jar (LOADER_PATH) to the classpath.
ENTRYPOINT ["/bin/sh", "-c", "\
  case \"$HUBSTITUTE_EXECUTOR\" in \
    none) ;; \
    act) export LOADER_PATH=/app/executors/act ;; \
    *) echo \"HUBSTITUTE_EXECUTOR must be none or act, not '$HUBSTITUTE_EXECUTOR'\" >&2; exit 64 ;; \
  esac; \
  exec java org.springframework.boot.loader.launch.PropertiesLauncher \"$@\"", "hubstitute"]
