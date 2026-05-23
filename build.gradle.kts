plugins {
    id("java")
    id("org.springframework.boot") version "3.4.2" apply false
    id("io.spring.dependency-management") version "1.1.6" apply false
}

// ===========================================
// CENTRALIZED VERSION MANAGEMENT
// Mirrors Infra-Core conventions so consuming modules feel familiar.
// ===========================================
extra["springBootVersion"] = "3.4.2"
extra["springCloudVersion"] = "2024.0.0"
extra["junitVersion"] = "5.11.3"
extra["mockitoVersion"] = "5.14.2"
extra["assertjVersion"] = "3.26.3"
extra["lombokVersion"] = "1.18.36"
extra["slf4jVersion"] = "2.0.16"
extra["logbackVersion"] = "1.5.14"

// Infra-Core library coordinates (publish from Infra-Core to Maven local first via
// `./gradlew publishAllToMavenLocal` inside the Infra-Core directory).
extra["infraCoreGroup"] = "org.infra"
extra["infraCoreVersion"] = "1.0.0"

allprojects {
    group = "org.designlab"
    version = "0.0.1-SNAPSHOT"

    repositories {
        mavenLocal()       // for consuming Infra-Core modules
        mavenCentral()
        gradlePluginPortal()
    }
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "io.spring.dependency-management")

    java {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    val compileOnlyConfig = configurations.getByName("compileOnly")
    val annotationProcessorConfig = configurations.getByName("annotationProcessor")
    compileOnlyConfig.extendsFrom(annotationProcessorConfig)

    dependencies {
        compileOnly("org.projectlombok:lombok:${property("lombokVersion")}")
        annotationProcessor("org.projectlombok:lombok:${property("lombokVersion")}")

        testImplementation("org.springframework.boot:spring-boot-starter-test")
        testImplementation("org.junit.jupiter:junit-jupiter:${property("junitVersion")}")
        testImplementation("org.mockito:mockito-core:${property("mockitoVersion")}")
        testImplementation("org.assertj:assertj-core:${property("assertjVersion")}")
    }

    the<io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension>().apply {
        imports {
            mavenBom("org.springframework.boot:spring-boot-dependencies:${property("springBootVersion")}")
            mavenBom("org.springframework.cloud:spring-cloud-dependencies:${property("springCloudVersion")}")
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.compilerArgs.add("-parameters")
    }
}

// Root project produces no jar.
tasks.jar {
    enabled = false
}
