import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.google.protobuf.gradle.id

plugins {
    kotlin("jvm") version "2.0.21"
    id("com.google.protobuf") version "0.9.4"
    kotlin("plugin.serialization") version "2.0.21"
    id("com.github.johnrengelman.shadow") version "8.1.1"
    id("org.jlleitschuh.gradle.ktlint") version "12.1.2"
}

group = "com.fvlaenix"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://s01.oss.sonatype.org/content/repositories/releases/")
}

// One version per library family, shared by main and test classpaths and by the protoc plugins.
val coroutinesVersion = "1.10.2"
val protobufVersion = "3.25.5"
val grpcVersion = "1.68.3"
val grpcKotlinVersion = "1.4.1"
val exposedVersion = "0.61.0"
val h2Version = "2.3.232"
val flywayVersion = "11.20.3"
val testcontainersVersion = "1.21.4"
val micrometerVersion = "1.14.5"

dependencies {
    // grpc
    implementation("io.grpc:grpc-kotlin-stub:$grpcKotlinVersion")
    implementation("com.google.protobuf:protobuf-java:$protobufVersion")
    implementation("com.google.protobuf:protobuf-kotlin:$protobufVersion")
    runtimeOnly("io.grpc:grpc-netty-shaded:$grpcVersion")
    implementation("io.grpc:grpc-protobuf:$grpcVersion")
    implementation("io.grpc:grpc-stub:$grpcVersion")
    compileOnly("org.apache.tomcat:annotations-api:6.0.53")
    protobuf(files("discord-bots-rpc/duplicate-image-request.proto", "discord-bots-rpc/is-alive.proto", "discord-bots-rpc/image.proto"))

    testImplementation("io.grpc:grpc-testing:$grpcVersion")

    // koin
    implementation("io.insert-koin:koin-core:4.0.1")

    // discord
    implementation("net.dv8tion:JDA:5.2.0")

    // database
    implementation("org.jetbrains.exposed:exposed-core:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-jdbc:$exposedVersion")
    implementation("org.flywaydb:flyway-core:$flywayVersion")
    implementation("org.flywaydb:flyway-mysql:$flywayVersion")
    implementation("mysql:mysql-connector-java:8.0.30")
    implementation("com.zaxxer:HikariCP:5.1.0")
    
    // metrics: Micrometer facade + Prometheus text format, served by the JDK HttpServer (see metrics package)
    implementation("io.micrometer:micrometer-core:$micrometerVersion")
    implementation("io.micrometer:micrometer-registry-prometheus:$micrometerVersion")

    // coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

    // serialization
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
  implementation("com.charleskorn.kaml:kaml:0.61.0")
    implementation("io.github.pdvrieze.xmlutil:serialization:0.90.3")

    // images
    implementation("com.twelvemonkeys.imageio:imageio:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-bmp:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-hdr:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-icns:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-iff:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-jpeg:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-jpeg-jep262-interop:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-jpeg-jai-interop:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-pcx:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-pict:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-pnm:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-psd:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-sgi:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-tga:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-thumbsdb:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-tiff:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-tiff-jdk-interop:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-webp:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-xwd:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-core:3.10.1")
    implementation("com.twelvemonkeys.imageio:imageio-metadata:3.10.1")

    implementation("net.coobird:thumbnailator:0.4.20")

    runtimeOnly("io.ktor:ktor-client-okhttp:2.3.12")

    // saucenao
    implementation("dev.inmo:saucenaoapi:0.17.2")

  // aws s3
  implementation("software.amazon.awssdk:s3:2.29.29")

    // tests
    testImplementation(kotlin("test"))
    testImplementation(kotlin("test-junit5"))
  testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
    testImplementation("io.mockk:mockk:1.13.13")
    // H2 used to come transitively with the old monolithic Exposed 0.17; tests need it explicitly now.
    testImplementation("com.h2database:h2:$h2Version")
    // Real MySQL for the migration tests; they are skipped when Docker is not available.
    testImplementation("org.testcontainers:mysql:$testcontainersVersion")

    // logging
    implementation("ch.qos.logback:logback-classic:1.5.6")
  implementation("org.slf4j:jul-to-slf4j:2.0.13")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:$coroutinesVersion")
}

tasks.test {
    useJUnitPlatform()
  systemProperty("logback.configurationFile", "src/test/resources/logback-test.xml")
  finalizedBy("collectLogs")
}

tasks.register<Zip>("collectLogs") {
  description = "Collects logs and reports for CI artifacts"
  group = "verification"

  from(layout.buildDirectory.dir("logs")) {
    into("logs")
  }
  from(layout.buildDirectory.dir("reports/scenarios")) {
    into("scenarios")
  }

  archiveFileName.set("diagnostics.zip")
  destinationDirectory.set(layout.buildDirectory)
}

kotlin {
    jvmToolchain(21)
}

// Lint (ktlint) runs as part of `check` in soft mode: violations that already exist in the code base are recorded in
// config/ktlint/baseline.xml (they are not reported), new ones are printed but do not fail the build.
// Pass -PktlintStrict to make new violations fail the build.
ktlint {
    version.set("1.3.1")
    baseline.set(file("config/ktlint/baseline.xml"))
    ignoreFailures.set(!project.hasProperty("ktlintStrict"))
    filter {
        exclude { it.file.path.contains("/build/") }
    }
}

task<JavaExec>("runServer") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("LaunchBotKt")
}

fun createJarTaskByJavaExec(name: String) = tasks.create<ShadowJar>("${name}Jar") {
    mergeServiceFiles()
    group = "shadow"
    description = "Run server $name"

    from(sourceSets.main.get().output)
    from(project.configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    exclude("META-INF/*.RSA", "META-INF/*.SF", "META-INF/*.DSA")
    configurations = listOf(project.configurations.runtimeClasspath.get())

    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    archiveFileName.set("${name}.jar")
    manifest {
        attributes["Main-Class"] = (tasks.findByName(name) as JavaExec).mainClass.get()
    }
}.apply task@ { tasks.named("jar") { dependsOn(this@task) } }

createJarTaskByJavaExec("runServer")

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:$protobufVersion"
    }
    plugins {
        id("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:$grpcVersion"
        }
        create("grpckt") {
            artifact = "io.grpc:protoc-gen-grpc-kotlin:$grpcKotlinVersion:jdk8@jar"
        }
    }
    generateProtoTasks {
        all().forEach {
            it.plugins {
                id("grpc")
                id("grpckt")
            }
            it.builtins {
                create("kotlin")
            }
        }
    }
}
