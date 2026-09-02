pluginManagement {
    includeBuild("build-logic")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
}

plugins {
    id("com.gradleup.nmcp.settings") version "1.6.2"
}

// Replaces the OSSRH-staging-compatible endpoint + manual promotion dance: uploads directly via
// the Central Portal publisher API (POST /api/v1/publisher/upload), which eliminates the
// missing-promotion-step problem entirely (no separate call needed to make a staged deployment
// visible in the Portal UI). That legacy bridge API is explicitly framed by Sonatype's own docs as
// a migration aid for existing tooling, not the intended long-term path.
nmcpSettings {
    centralPortal {
        username = providers.gradleProperty("centralPortalUsername").orNull
        password = providers.gradleProperty("centralPortalPassword").orNull
        // Deliberate: require manual review + click-to-publish in the Portal UI, matching the
        // existing plan for the first real release rather than auto-publishing on validation pass.
        publishingType = "USER_MANAGED"
    }
}

rootProject.name = "grpc-blocking-server-stub"
include("codegen")
include("runtime")
include("example")
