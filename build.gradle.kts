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

dependencies {
    // grpc
    implementation("io.grpc:grpc-kotlin-stub:1.4.0")
    implementation("com.google.protobuf:protobuf-java:3.16.3")
    implementation("com.google.protobuf:protobuf-kotlin:3.24.4")
    runtimeOnly("io.grpc:grpc-netty-shaded:1.59.0")
    implementation("io.grpc:grpc-protobuf:1.59.0")
    implementation("io.grpc:grpc-stub:1.59.0")
    compileOnly("org.apache.tomcat:annotations-api:6.0.53")
    protobuf(files("discord-bots-rpc/duplicate-image-request.proto", "discord-bots-rpc/is-alive.proto", "discord-bots-rpc/image.proto"))

    testImplementation("io.grpc:grpc-testing:1.59.0")
    testImplementation("io.grpc:grpc-protobuf:1.59.0")
    testImplementation("io.grpc:grpc-stub:1.59.0")
    testImplementation("io.grpc:grpc-kotlin-stub:1.3.0")

    // koin
    implementation("io.insert-koin:koin-core:4.0.1")

    // discord
    implementation("net.dv8tion:JDA:5.2.0")

    // database
    implementation("org.jetbrains.exposed:exposed:0.17.14")
    implementation("mysql:mysql-connector-java:8.0.30")
    implementation("com.zaxxer:HikariCP:5.1.0")
    
    // coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.6.4")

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
  testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("io.mockk:mockk:1.13.13")

    // logging
    implementation("ch.qos.logback:logback-classic:1.5.6")
  implementation("org.slf4j:jul-to-slf4j:2.0.13")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:1.6.4")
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
    jvmToolchain(11)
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
        artifact = "com.google.protobuf:protoc:3.24.4"
    }
    plugins {
        id("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.59.0"
        }
        create("grpckt") {
            artifact = "io.grpc:protoc-gen-grpc-kotlin:1.4.0:jdk8@jar"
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
