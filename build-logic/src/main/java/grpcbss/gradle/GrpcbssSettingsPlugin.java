package grpcbss.gradle;

import nmcp.NmcpSettings;
import org.gradle.api.Plugin;
import org.gradle.api.initialization.Settings;
import org.gradle.api.initialization.resolve.RepositoriesMode;
import org.gradle.api.provider.ProviderFactory;
import xdl.generated.plugins.GrpcbssEcosystemPlugin;

/**
 * The settings plugin {@code grpcbss.ecosystem}: the reactions, defaults and presets of the declarative plugin, and
 * the settings that a {@code settings.gradle.xdl} file cannot hold.
 *
 * <p>Publishing goes through nmcp, which uploads to the Central Portal publisher API
 * ({@code POST /api/v1/publisher/upload}) in one call, with no separate promotion of a staged deployment. The
 * OSSRH-staging-compatible endpoint is, by Sonatype's own docs, a migration aid for existing tooling, not the
 * long-term path.
 */
public class GrpcbssSettingsPlugin implements Plugin<Settings> {

    @Override
    public void apply(Settings settings) {
        settings.getPluginManager().apply(GrpcbssEcosystemPlugin.class);

        settings.getDependencyResolutionManagement().getRepositoriesMode()
                .set(RepositoriesMode.FAIL_ON_PROJECT_REPOS);

        settings.getPluginManager().apply("com.gradleup.nmcp.settings");
        ProviderFactory providers = settings.getProviders();
        settings.getExtensions().getByType(NmcpSettings.class).centralPortal(centralPortal -> {
            centralPortal.getUsername().set(providers.gradleProperty("centralPortalUsername"));
            centralPortal.getPassword().set(providers.gradleProperty("centralPortalPassword"));
            // USER_MANAGED, the default and what a local publish gets, uploads and validates, and leaves the final
            // "Publish" click to a human in the Portal UI. The release workflow passes
            // -PcentralPublishingType=AUTOMATIC, so a published GitHub Release goes live on Central with no further
            // step.
            centralPortal.getPublishingType().set(
                    providers.gradleProperty("centralPublishingType").orElse("USER_MANAGED"));
        });
    }
}
