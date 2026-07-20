// Apply Spring Boot: this module runs a live demo app with REST endpoints + CommandLineRunners.
// The rate-limiter module does not use Spring Boot; this module does because the spec
// explicitly requires CommandLineRunner demos and a live REST API (HashDemoController).
apply(plugin = "org.springframework.boot")

description = "Consistent Hashing — SDE2/SDE3 system-design study module (docs + Spring Boot demo)"

dependencies {
    // infra-hashing provides HashRing, VirtualNode, ConsistentHashRouter, HashFunction, Md5HashFunction.
    // Publish from Infra-Core first: cd Infra-Core && ./gradlew clean build publishAllToMavenLocal
    implementation("${property("infraCoreGroup")}:infra-hashing:${property("infraCoreVersion")}")

    // Spring Boot Web for the REST demo controller and embedded Tomcat.
    implementation("org.springframework.boot:spring-boot-starter-web")
}
