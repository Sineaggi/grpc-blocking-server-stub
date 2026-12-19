package grpcbss.gradle;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.file.Directory;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.api.xdl.Reaction;
import org.gradle.api.xdl.ReactionScope;
import org.gradle.plugins.signing.SigningExtension;

/**
 * Publishes a {@link Publishable} component as the Maven publication {@code maven}, which nmcp uploads to Maven
 * Central, with the sources and javadoc jars that Central requires, signed.
 *
 * <p>The sources and javadoc jars are registered by hand, not with {@code JavaPluginExtension.withSourcesJar()} and
 * {@code withJavadocJar()}, which break Isolated Projects: the build succeeds with
 * {@code -Dorg.gradle.isolated-projects=false} and fails without it.
 */
public class PublishingReaction implements Reaction<Publishing, Project> {

    private static final Pattern RELEASE_TAG = Pattern.compile("v(\\d+)\\.(\\d+)\\.(\\d+)");

    @Override
    public void on(Publishing data, Project context, ReactionScope scope) {
        context.getPluginManager().apply("java");
        context.getPluginManager().apply("maven-publish");
        context.getPluginManager().apply("signing");

        String version = version(context.getProviders(), context.getLayout().getProjectDirectory());
        context.setVersion(version);
        boolean isReleaseVersion = !version.endsWith("SNAPSHOT");

        Provider<SourceSet> main = context.getExtensions().getByType(JavaPluginExtension.class)
                .getSourceSets().named("main");
        TaskProvider<Jar> sourcesJar = context.getTasks().register("sourcesJar", Jar.class, jar -> {
            jar.getArchiveClassifier().set("sources");
            jar.from(main.map(SourceSet::getAllSource));
        });
        TaskProvider<Jar> javadocJar = context.getTasks().register("javadocJar", Jar.class, jar -> {
            jar.getArchiveClassifier().set("javadoc");
            jar.from(context.getTasks().named("javadoc"));
        });

        Provider<String> vendor = data.vendor();
        context.getTasks().withType(Jar.class).configureEach(jar ->
                jar.getManifest().getAttributes().put("Implementation-Vendor", vendor));

        PublishingExtension publishing = context.getExtensions().getByType(PublishingExtension.class);
        publishing.getPublications().register("maven", MavenPublication.class, publication -> {
            publication.setArtifactId(data.artifactId().get());
            publication.from(context.getComponents().getByName("java"));
            publication.artifact(sourcesJar);
            publication.artifact(javadocJar);
            publication.pom(pom -> {
                pom.getName().set(data.name());
                pom.getDescription().set(data.description());
                pom.getUrl().set(data.url());
                pom.licenses(licenses -> licenses.license(license -> {
                    license.getName().set(data.license().name());
                    license.getUrl().set(data.license().url());
                }));
                pom.developers(developers -> developers.developer(developer ->
                        developer.getName().set(vendor)));
                pom.scm(scm -> {
                    scm.getConnection().set(data.scm().connection());
                    scm.getDeveloperConnection().set(data.scm().connection());
                    scm.getUrl().set(data.scm().url());
                });
            });
        });

        SigningExtension signing = context.getExtensions().getByType(SigningExtension.class);
        // The signing subkey, never the primary key. A machine that only builds or publishes a snapshot to Maven
        // Local has none, so a signature is required only for a release version, which a publishToMavenLocal also
        // signs, to rehearse a release locally.
        ProviderFactory providers = context.getProviders();
        signing.useInMemoryPgpKeys(
                providers.gradleProperty("signingKeyId").getOrNull(),
                providers.gradleProperty("signingKey").getOrNull(),
                providers.gradleProperty("signingPassword").getOrNull());
        signing.sign(publishing.getPublications());
        signing.setRequired(isReleaseVersion);
    }

    /**
     * The release tag at HEAD without its {@code v}, or else the snapshot of the next minor version after the latest
     * release tag. The output of {@code git} is a configuration input of the configuration cache, which runs the
     * commands again to check that an entry is still valid.
     */
    private static String version(ProviderFactory providers, Directory repository) {
        List<String> releaseTagsAtHead = providers.exec(exec -> {
                    exec.setWorkingDir(repository);
                    exec.commandLine("git", "tag", "--points-at", "HEAD");
                })
                .getStandardOutput().getAsText().get()
                .lines().map(String::trim).filter(tag -> RELEASE_TAG.matcher(tag).matches())
                .toList();
        if (releaseTagsAtHead.size() > 1) {
            throw new GradleException("HEAD has ambiguous release tags: " + releaseTagsAtHead);
        }
        if (releaseTagsAtHead.size() == 1) {
            return releaseTagsAtHead.get(0).substring(1);
        }
        // `git describe` exits with an error when no tag matches, in a repository with no release yet.
        String latestReleaseTag = providers.exec(exec -> {
                    exec.setWorkingDir(repository);
                    exec.commandLine("git", "describe", "--tags", "--abbrev=0", "--match", "v[0-9]*.[0-9]*.[0-9]*");
                    exec.setIgnoreExitValue(true);
                })
                .getStandardOutput().getAsText().get().trim();
        if (latestReleaseTag.isEmpty()) {
            return "0.1.0-SNAPSHOT";
        }
        Matcher match = RELEASE_TAG.matcher(latestReleaseTag);
        if (!match.matches()) {
            throw new GradleException(
                    "Latest release tag '" + latestReleaseTag + "' is not vX.Y.Z; cannot derive a snapshot version");
        }
        return match.group(1) + "." + (Integer.parseInt(match.group(2)) + 1) + ".0-SNAPSHOT";
    }
}
