import com.google.protobuf.gradle.id

// ============================================================================
// grpc study module — build script
// ============================================================================
// Docs 01-06 are pure theory. From doc 07 onward the module carries real,
// runnable code: a gRPC server and a REST server backed by the SAME data store,
// so the two protocols can be compared without confounding differences.
//
// Version choices are pinned deliberately (see comments on each).
// ============================================================================

plugins {
    // Generates Java sources from src/main/proto/*.proto during the build.
    // Declared here with an explicit version because the root build.gradle.kts
    // does not put this plugin on the shared classpath. Using `plugins {}`
    // (rather than `apply(plugin = ...)`) is what gives us the typed
    // `protobuf { }` accessor used at the bottom of this file.
    id("com.google.protobuf") version "0.9.4"
}

// Spring Boot: this module runs a live app (REST controller + CommandLineRunner
// demos), same pattern as the consistent-hashing module.
apply(plugin = "org.springframework.boot")

description = "gRPC — hands-on course: protobuf, HTTP/2, streaming, stubs, production practices"

// ----------------------------------------------------------------------------
// Version pinning
// ----------------------------------------------------------------------------
// grpc-java 1.83.0 declares a hard dependency on protobuf-java 3.25.9 (check it
// yourself: io/grpc/grpc-protobuf/1.83.0/grpc-protobuf-1.83.0.pom). We therefore
// run protoc 3.25.9 as well, so the compiler that emits the code and the runtime
// that reads it come from the same protobuf generation. Mixing protoc 4.x with a
// 3.25.x runtime is a known source of NoSuchMethodError at runtime.
val grpcVersion = "1.83.0"
val protobufVersion = "3.25.9"

dependencies {
    // --- REST side of the comparison -----------------------------------------
    // Embedded Tomcat + Jackson + RestTemplate. This is the "control group".
    implementation("org.springframework.boot:spring-boot-starter-web")

    // --- gRPC side of the comparison ------------------------------------------
    // grpc-netty-shaded: the HTTP/2 transport, with Netty relocated internally so
    //   it cannot clash with Spring Boot's own Netty/Tomcat versions.
    // grpc-protobuf:     bridges protobuf messages to gRPC's marshalling layer.
    // grpc-stub:         the generated stub base classes + StreamObserver.
    implementation("io.grpc:grpc-netty-shaded:$grpcVersion")
    implementation("io.grpc:grpc-protobuf:$grpcVersion")
    implementation("io.grpc:grpc-stub:$grpcVersion")

    // protoc-gen-grpc-java emits `@javax.annotation.Generated` onto every stub
    // class. That annotation was removed from the JDK in Java 11, so without this
    // artifact on the compile classpath the generated sources do not compile.
    // compileOnly is correct: it is needed to compile, never needed at runtime.
    compileOnly("org.apache.tomcat:annotations-api:6.0.53")
}

// ----------------------------------------------------------------------------
// Code generation
// ----------------------------------------------------------------------------
// Both protoc and the gRPC codegen plugin are resolved as prebuilt native
// executables from Maven Central — nothing needs to be installed on the machine
// and `protoc` does not need to be on PATH.
//
// Output lands in build/generated/source/proto/main/{java,grpc}/ and is added to
// the main source set automatically by the plugin.
protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:$protobufVersion"
    }
    plugins {
        // The stock protoc knows how to generate message classes but knows
        // nothing about services. This plugin adds the *ServiceGrpc classes.
        id("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:$grpcVersion"
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                id("grpc")
            }
        }
    }
}
