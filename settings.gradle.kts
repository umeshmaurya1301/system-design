rootProject.name = "design-lab"

// Each submodule represents one system-design problem.
include(
    "rate-limiter",
    "consistent-hashing"
)

project(":rate-limiter").projectDir = file("modules/rate-limiter")
project(":consistent-hashing").projectDir = file("modules/consistent-hashing")
