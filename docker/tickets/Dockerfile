# syntax=docker/dockerfile:1
#
# tamacat-tickets image = tamacat-httpd 1.7 image + tickets.war + handler class + configuration.
#
# Base: the published tamacat-httpd 1.7 image (distroless, jlink-reduced Java 25, UID 65532),
# or one built from https://github.com/tamacat/tamacat-httpd/tree/v1.7. See docker/README.md.
#
# Build context: repository root (needs tamacat-tickets-web/target/tickets.war; run `mvn package` first).
ARG HTTPD_IMAGE=docker.io/tamacat/tamacat-httpd:1.7
FROM ${HTTPD_IMAGE}

COPY --chown=65532:65532 docker/tickets/conf/server.properties /app/conf/server.properties
COPY --chown=65532:65532 docker/tickets/conf/url-config.xml /app/conf/url-config.xml
COPY --chown=65532:65532 docker/tickets/conf/tomcat/components.xml /app/conf/tomcat/components.xml
COPY --chown=65532:65532 docker/tickets/conf/tamacat-logging.properties /app/conf/tamacat-logging.properties
# /app/conf is on the class path of tamacat-httpd: the handler named in components.xml
COPY --chown=65532:65532 tamacat-tickets-httpd/target/classes/ /app/conf/
COPY --chown=65532:65532 tamacat-tickets-web/target/tickets.war /app/webapps/tickets.war

# Publish as <host>:8080:8080 (see server.properties; the port numbers must be the same)
EXPOSE 8080
