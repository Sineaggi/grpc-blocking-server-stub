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
        // USER_MANAGED (the default, and what a local publish gets) uploads and validates but
        // leaves the final "Publish" click to a human in the Portal UI. The release workflow
        // passes -PcentralPublishingType=AUTOMATIC so a published GitHub Release goes live on
        // Central with no further step.
        publishingType = providers.gradleProperty("centralPublishingType").getOrElse("USER_MANAGED")
    }
}

rootProject.name = "grpc-blocking-server-stub"
include("codegen")
include("runtime")
include("examples:routeguide")
include("examples:spring-boot")
