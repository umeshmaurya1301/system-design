rootProject.name = "design-lab"

// Each submodule represents one system-design problem.
include(
    "rate-limiter"
)

project(":rate-limiter").projectDir = file("modules/rate-limiter")
