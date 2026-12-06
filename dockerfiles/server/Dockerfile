FROM gradle:8.5.0-jdk21 as builder

COPY . /working
WORKDIR /working

RUN rm gradlew gradlew.bat
RUN gradle check jar --console=plain --no-daemon

FROM amazoncorretto:21.0.9
COPY --from=builder /working/build/libs/runServer.jar runServer.jar

CMD java -jar runServer.jar