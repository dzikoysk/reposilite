/*
 * Copyright (c) 2020-2026 dzikoysk
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

//import io.gitlab.arturbosch.detekt.Detekt
//import io.gitlab.arturbosch.detekt.DetektCreateBaselineTask
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.apache.tools.ant.filters.ReplaceTokens
import org.jetbrains.kotlin.gradle.tasks.KaptGenerateStubs

plugins {
    jacoco
    kotlin("jvm")
    kotlin("kapt")
    id("com.coditory.integration-test") version "2.2.6"
    id("com.gradleup.shadow")
//    id("io.gitlab.arturbosch.detekt").version("1.22.0")
}

application {
    mainClass.set("com.reposilite.ReposiliteLauncherKt")
}

dependencies {
    implementation(project(":reposilite-frontend"))

//    val detekt = "1.23.5"
//    detektPlugins("io.gitlab.arturbosch.detekt:detekt-formatting:$detekt")

    val kotlin = "2.4.21"
    implementation("org.jetbrains.kotlin:kotlin-reflect:$kotlin")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8:$kotlin")

    val javalin = "7.3.0"
    api("io.javalin:javalin:$javalin") {
        exclude(group = "org.eclipse.jetty", module = "jetty-server")
        exclude(group = "org.eclipse.jetty", module = "jetty-http")
    }
    api("io.javalin.community.ssl:javalin-ssl:$javalin")

    val javalinOpenApi = "7.3.0"
    api("io.javalin.community.openapi:javalin-openapi-plugin:$javalinOpenApi")
    kapt("io.javalin.community.openapi:openapi-annotation-processor:$javalinOpenApi")

    constraints {
        kapt("ch.qos.logback:logback-classic:1.6.8") {
            because("The OpenAPI processor pulls Logback versions affected by deserialization advisories")
        }
        kapt("org.mozilla:rhino:1.9.2") {
            because("The OpenAPI processor pulls Rhino 1.7.7.2, affected by GHSA-3w8q-xq97-5j7x")
        }
        kapt("com.google.guava:guava:33.8.0-jre") {
            because("The OpenAPI processor pulls Guava versions affected by CVE-2026-102554")
        }
    }

    val javalinRouting = "7.3.0"
    api("io.javalin.community.routing:routing-dsl:$javalinRouting")

    val bcrypt = "0.10.2"
    implementation("at.favre.lib:bcrypt:$bcrypt")

    val expressible = "1.3.6"
    api("org.panda-lang:expressible:$expressible")
    api("org.panda-lang:expressible-kt:$expressible")
    testImplementation("org.panda-lang:expressible-junit:$expressible")

    val cdn = "1.14.9"
    api("net.dzikoysk:cdn:$cdn")
    api("net.dzikoysk:cdn-kt:$cdn")

    val picocli = "4.7.7"
    kapt("info.picocli:picocli-codegen:$picocli")
    api("info.picocli:picocli:$picocli")

    val awssdk = "2.59.15"
    implementation(platform("software.amazon.awssdk:bom:$awssdk"))
    // Reposilite only uses synchronous S3/STS operations, so prefer the lightweight JDK transport.
    implementation("software.amazon.awssdk:s3:$awssdk") {
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // STS is needed so it Web Identity Tokens can be used
    // See https://docs.aws.amazon.com/eks/latest/userguide/iam-roles-for-service-accounts-minimum-sdk.html
    implementation("software.amazon.awssdk:sts:$awssdk") {
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    implementation("software.amazon.awssdk:url-connection-client:$awssdk")

    val awsSdkV1 = "1.12.797"
    testImplementation("com.amazonaws:aws-java-sdk-s3:$awsSdkV1")

    implementation("com.github.ben-manes.caffeine:caffeine:3.3.1")

    val exposed = "1.6.1"
    api("org.jetbrains.exposed:exposed-core:$exposed")
    api("org.jetbrains.exposed:exposed-dao:$exposed")
    api("org.jetbrains.exposed:exposed-jdbc:$exposed")
    api("org.jetbrains.exposed:exposed-java-time:$exposed")

    // Drivers
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("org.mariadb.jdbc:mariadb-java-client:3.5.11")
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("com.h2database:h2:2.5.252")
    implementation("com.mysql:mysql-connector-j:26.10.0") {
        exclude(group = "com.google.protobuf", module = "protobuf-java")
    }
    implementation("com.google.protobuf:protobuf-java:4.37.1")

    val jackson = "2.23.0"
    kapt(platform("com.fasterxml.jackson:jackson-bom:$jackson"))
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:$jackson")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:$jackson")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-xml:$jackson")

    // Pinned at 4.x: jsonschema-generator 5.x requires Jackson 3.x (full tools.jackson.* package rename); we're on Jackson 2.x.
    val jsonSchema = "4.38.0"
    implementation("com.github.victools:jsonschema-generator:$jsonSchema")

    api("commons-codec:commons-codec:1.23.0")

    val journalist = "1.0.12"
    api("com.reposilite:journalist:$journalist")
    implementation("com.reposilite:journalist-slf4j:$journalist")
    implementation("com.reposilite:journalist-tinylog:$journalist")

    val tinylog = "2.8.1"
    implementation("org.tinylog:slf4j-tinylog:$tinylog")
    implementation("org.tinylog:tinylog-api:$tinylog")
    implementation("org.tinylog:tinylog-impl:$tinylog")

    val testcontainers = "2.0.5"
    testImplementation("org.testcontainers:testcontainers-mariadb:$testcontainers")
    testImplementation("org.testcontainers:testcontainers:$testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter:$testcontainers")
    testImplementation("org.testcontainers:testcontainers-mysql:$testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql:$testcontainers") {
        exclude(group = "org.apache.commons", module = "commons-compress")
    }
    testImplementation("org.apache.commons:commons-compress:1.28.0")

    val ldap = "7.0.6"
    testImplementation("com.unboundid:unboundid-ldapsdk:$ldap")
}

tasks.withType<ShadowJar> {
    archiveFileName.set("reposilite-${archiveVersion.get()}.jar")
    minimize {
        // PEM decryption discovers algorithms through the provider at runtime, while the higher-level APIs are statically reachable.
        exclude(dependency("org.bouncycastle:bcprov.*"))
        exclude(dependency("org.eclipse.jetty:.*"))
        exclude(dependency("org.eclipse.jetty.http2:.*"))
        exclude(dependency("org.eclipse.jetty.websocket:.*"))
        exclude(dependency("com.fasterxml.woodstox:woodstox-core:.*"))
        exclude(dependency("commons-logging:commons-logging:.*"))
        exclude(dependency("org.jetbrains.kotlin:kotlin-reflect:.*"))
        exclude(dependency("org.jetbrains.exposed:.*"))
        exclude(dependency("org.xerial:sqlite-jdbc.*"))
        exclude(dependency("org.sqlite:.*"))
        exclude(dependency("mysql:.*"))
        exclude(dependency("com.mysql:.*"))
        exclude(dependency("org.mariadb.jdbc:.*"))
        exclude(dependency("org.postgresql:.*"))
        exclude(dependency("org.h2:.*"))
        exclude(dependency("com.h2database:.*"))
        exclude(dependency("org.tinylog:.*"))
        exclude(dependency("org.slf4j:.*"))
        exclude(dependency("software.amazon.awssdk:.*"))
        // this is need otherwise the class com.github.benmanes.caffeine.cache.SSMSAW is not found at runtime
        // see also https://github.com/ben-manes/caffeine/discussions/762
        exclude(dependency("com.github.ben-manes.caffeine:.*"))
    }
}

publishing {
    publications {
        create<MavenPublication>("bundle") {
            from(components.getByName("java"))
            artifactId = "reposilite"
            // Gradle generator does not support <repositories> section from Maven specification.
            // ~ https://github.com/gradle/gradle/issues/15932
            pom.withXml {
                val repositories = asNode().appendNode("repositories")
                project.repositories
                    .filterIsInstance<MavenArtifactRepository>()
                    .filter { it.url.toString().startsWith("https") }
                    .forEach { repo ->
                        val repository = repositories.appendNode("repository")
                        repository.appendNode("id", repo.url.toString().replace("https://", "").replace(".", "-").replace("/", "-"))
                        repository.appendNode("url", repo.url.toString())
                    }
            }
        }
    }
}

val versionSponsors = (JsonSlurper()
    .parse(project(":reposilite-frontend").file("src/data/version-sponsors.json")) as List<*>)
    .map { it as List<*> }

val versionSponsorsKotlin = versionSponsors.joinToString(
    separator = ",\n    ",
    prefix = "listOf(\n    ",
    postfix = "\n)"
) { group ->
    group.joinToString(prefix = "listOf(", postfix = ")") { sponsor -> JsonOutput.toJson(sponsor) }
}

tasks {
    register<Copy>("generateKotlin") {
        inputs.property("version", version)
        inputs.file(project(":reposilite-frontend").file("src/data/version-sponsors.json"))
        from("$projectDir/src/template/kotlin")
        into("$projectDir/src/generated/kotlin")
        filter(ReplaceTokens::class, "tokens" to mapOf("version" to version, "sponsors" to versionSponsorsKotlin))
    }
    compileKotlin { dependsOn("generateKotlin") }
    sourcesJar { dependsOn("generateKotlin") }
    kotlinSourcesJar { dependsOn("generateKotlin") }
    withType<KaptGenerateStubs> { dependsOn("generateKotlin") }
}

kotlin.sourceSets.main {
    kotlin.srcDir("$projectDir/src/generated/kotlin")
}

kapt {
    arguments {
        arg("project", "${project.group}/${project.name}") // picocli requirement
    }
}

jacoco {
    toolVersion = "0.8.16"
}

tasks.test {
    extensions.configure(JacocoTaskExtension::class) {
        setDestinationFile(file("${project.layout.buildDirectory.get()}/jacoco/jacoco.exec"))
    }

    finalizedBy("jacocoTestReport")
}

tasks.named<Test>("integration") {
    // Floci (used in S3 integration tests) does not auto-rewrite virtual-host requests
    // to the container's random port, so the AWS SDK must use path-style addressing.
    systemProperty("reposilite.s3.pathStyleAccessEnabled", "true")
    // Logging tests use the application logger, which also enables the startup version check.
    systemProperty("reposilite.status.remote-version-check", "false")
}

tasks.withType<Test>().configureEach {
    // Parallel test workers must not rotate the same log file.
    systemProperties(mapOf("tinylog.writerFile" to "console", "tinylog.writerFile.level" to "off"))
}

tasks.jacocoTestReport {
    reports {
        html.required.set(false)
        csv.required.set(false)
        xml.required.set(true)
        xml.outputLocation.set(file("./build/reports/jacoco/reposilite-backend-report.xml"))
    }

    dependsOn(tasks.test, tasks.named<Test>("integration"))
    executionData(
        tasks.test.get().extensions.getByType<JacocoTaskExtension>().destinationFile,
        tasks.named<Test>("integration").get().extensions.getByType<JacocoTaskExtension>().destinationFile
    )
    finalizedBy("jacocoTestCoverageVerification")
}

tasks.jacocoTestCoverageVerification {
    violationRules {
        rule {
            limit {
                minimum = "0.0".toBigDecimal()
            }
        }
        rule {
            enabled = true
            element = "CLASS"
            limit {
                counter = "BRANCH"
                value = "COVEREDRATIO"
                minimum = "0.0".toBigDecimal()
            }
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.0".toBigDecimal()
            }
            excludes = listOf()
        }
    }
}

val testCoverage by tasks.registering {
    group = "verification"
    description = "Runs the unit tests with coverage"

    dependsOn(
        ":reposilite-backend:test",
        ":reposilite-backend:integration",
        ":reposilite-backend:jacocoTestReport",
        ":reposilite-backend:jacocoTestCoverageVerification"
    )
}

tasks["integration"].mustRunAfter(tasks["test"])
tasks["jacocoTestReport"].mustRunAfter(tasks["integration"])
tasks["jacocoTestCoverageVerification"].mustRunAfter(tasks["jacocoTestReport"])

//detekt {
//    buildUponDefaultConfig = true
//    allRules = false
//    config = files("$projectDir/detekt.yml")
//    autoCorrect = true
//}
//
//tasks.withType<Detekt>().configureEach {
//    jvmTarget = "11"
//}
//
//tasks.withType<DetektCreateBaselineTask>().configureEach {
//    jvmTarget = "11"
//}
