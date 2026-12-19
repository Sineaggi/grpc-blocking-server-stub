package grpcbss.gradle;

import java.util.Map;
import org.gradle.api.Project;
import org.gradle.api.attributes.Usage;
import org.gradle.api.plugins.BasePlugin;
import org.gradle.api.plugins.JavaApplication;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.publish.PublishingExtension;
import org.gradle.api.publish.maven.MavenPublication;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.api.xdl.Reaction;
import org.gradle.api.xdl.ReactionScope;

/**
 * Builds a {@link ProtocPlugin} as an application with two jars.
 *
 * <p>The thin jar holds only the classes of the project, with its dependencies in the POM, and is the
 * classifier-less main artifact. The fat jar, with the classifier {@code all}, merges the runtime classpath in, so
 * {@code java -jar} runs it with no classpath. protobuf-gradle-plugin can only consume the fat jar: its artifact
 * notation always supplies a classifier (the osdetector one by default) and an extension ({@code exe} by default),
 * so it reaches a jar only as {@code <group>:<name>:<version>:all@jar}.
 *
 * <p>The fat jar is also the artifact of the consumable configuration {@code bssPluginJar}, with the usage
 * {@code grpc-bss-plugin-jar}, through which the examples of this build resolve the same file that Maven Central
 * serves.
 */
public class ProtocPluginReaction implements Reaction<ProtocPlugin, Project> {

    static final String PLUGIN_JAR_USAGE = "grpc-bss-plugin-jar";

    @Override
    public void on(ProtocPlugin data, Project context, ReactionScope scope) {
        context.getPluginManager().apply("application");
        JavaApplication application = context.getExtensions().getByType(JavaApplication.class);
        application.getMainClass().set(data.mainClass());
        application.setApplicationName(data.executableName().get());

        Map<String, Object> manifest = Map.of(
                "Main-Class", data.mainClass(),
                "Implementation-Title", data.executableName(),
                "Implementation-Version", context.getProviders().provider(() -> context.getVersion().toString()));

        context.getTasks().named("jar", Jar.class, jar -> jar.getManifest().attributes(manifest));

        Provider<SourceSet> main = context.getExtensions().getByType(JavaPluginExtension.class)
                .getSourceSets().named("main");
        TaskProvider<Jar> fatJar = context.getTasks().register("fatJar", Jar.class, jar -> {
            jar.setGroup(BasePlugin.BUILD_GROUP);
            jar.setDescription("Assembles the self-contained " + data.executableName().get()
                    + " jar (classifier 'all').");
            jar.getArchiveClassifier().set("all");
            jar.getManifest().attributes(manifest);
            jar.from(main.map(SourceSet::getOutput));
            jar.from(context.getConfigurations().named("runtimeClasspath").map(runtimeClasspath ->
                            runtimeClasspath.getFiles().stream()
                                    .map(file -> file.isDirectory() ? file : context.zipTree(file))
                                    .toList()),
                    spec -> spec.exclude("META-INF/MANIFEST.MF", "META-INF/maven/**"));
        });

        context.getConfigurations().consumable("bssPluginJar", configuration -> {
            configuration.getAttributes().attribute(Usage.USAGE_ATTRIBUTE,
                    context.getObjects().named(Usage.class, PLUGIN_JAR_USAGE));
            configuration.getOutgoing().artifact(fatJar);
        });

        context.getPluginManager().withPlugin("maven-publish", plugin ->
                context.getExtensions().getByType(PublishingExtension.class).getPublications()
                        .withType(MavenPublication.class)
                        .configureEach(publication -> publication.artifact(fatJar)));
    }
}
