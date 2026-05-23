description = "Rate Limiter — SDE2/SDE3 system-design study module (docs + plain-Java reference impls)"

dependencies {
    // Consumes infra-redis from Maven local. infra-redis exposes Jedis transitively
    // via `api`, so we can `import redis.clients.jedis.*` without redeclaring it.
    // If `org.infra:infra-redis` is not resolvable, run from Infra-Core/:
    //   ./gradlew clean build publishToMavenLocal
    implementation("${property("infraCoreGroup")}:infra-redis:${property("infraCoreVersion")}")

    // SLF4J API only — no logging framework imports in the learning code per spec,
    // but the API is available if a reader wants to plug it in.
    implementation("org.slf4j:slf4j-api")
}

tasks.jar {
    enabled = true
    archiveClassifier = ""
}
