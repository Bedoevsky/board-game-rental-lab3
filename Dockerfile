FROM eclipse-temurin:21-jdk-ubi9-minimal AS build
RUN curl --fail --silent --show-error --location --retry 2 \
      https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.11/apache-maven-3.9.11-bin.tar.gz \
      --output /tmp/maven.tar.gz \
    && echo 'bcfe4fe305c962ace56ac7b5fc7a08b87d5abd8b7e89027ab251069faebee516b0ded8961445d6d91ec1985dfe30f8153268843c89aa392733d1a3ec956c9978  /tmp/maven.tar.gz' | sha512sum --check \
    && mkdir -p /opt/maven \
    && tar -xzf /tmp/maven.tar.gz -C /opt/maven --strip-components=1 \
    && rm /tmp/maven.tar.gz
WORKDIR /workspace
COPY pom.xml .
COPY services/ services/
ARG SERVICE
RUN --mount=type=cache,target=/root/.m2 /opt/maven/bin/mvn --batch-mode --no-transfer-progress \
      -pl "services/${SERVICE}" -am verify

FROM eclipse-temurin:17-jre-noble
ARG SERVICE
WORKDIR /app
COPY --from=build /workspace/services/${SERVICE}/target/${SERVICE}-1.0.0.jar /app/service.jar
RUN install -d -o 10001 -g 10001 /app/data
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-Xms24m", "-Xmx192m", "-jar", "/app/service.jar"]
