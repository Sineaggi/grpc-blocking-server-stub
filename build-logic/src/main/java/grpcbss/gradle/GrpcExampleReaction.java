package grpcbss.gradle;

import com.google.protobuf.gradle.ProtobufExtension;
import java.util.Map;
import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.DependencyScopeConfiguration;
import org.gradle.api.artifacts.VersionCatalog;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.attributes.Usage;
import org.gradle.api.plugins.jvm.JvmComponentDependencies;
import org.gradle.api.plugins.jvm.JvmTestSuite;
import org.gradle.api.xdl.Reaction;
import org.gradle.api.xdl.ReactionScope;
import org.gradle.testing.base.TestingExtension;

/**
 * Compiles the {@code .proto} files of a {@link GrpcExample} with protoc-gen-grpc-java and with the protoc plugin of
 * {@code :codegen}, and adds its test fixtures.
 *
 * <p>The protoc plugin is the fat jar of {@code :codegen}, the file that Maven Central serves with the classifier
 * {@code all}, resolved through its {@code grpc-bss-plugin-jar} variant. protobuf-gradle-plugin gets it as a
 * {@code .jar} path, and runs it with the same {@code java -jar} launcher as a published {@code ...:all@jar}
 * artifact: only the way the file is found differs from an external consumer, since a coordinate needs a
 * repository.
 */
public class GrpcExampleReaction implements Reaction<GrpcExample, Project> {

    @Override
    public void on(GrpcExample data, Project context, ReactionScope scope) {
        context.getPluginManager().apply("com.google.protobuf");

        NamedDomainObjectProvider<DependencyScopeConfiguration> bssPluginJarDependencies =
                context.getConfigurations().dependencyScope("bssPluginJarDeps");
        NamedDomainObjectProvider<? extends Configuration> bssPluginJar =
                context.getConfigurations().resolvable("bssPluginJar", configuration -> {
                    configuration.extendsFrom(bssPluginJarDependencies.get());
                    configuration.getAttributes().attribute(Usage.USAGE_ATTRIBUTE,
                            context.getObjects().named(Usage.class, ProtocPluginReaction.PLUGIN_JAR_USAGE));
                });
        context.getDependencies().add(bssPluginJarDependencies.getName(),
                context.getDependencies().project(Map.of("path", ":codegen")));

        VersionCatalog libs = context.getExtensions().getByType(VersionCatalogsExtension.class).named("libs");
        ProtobufExtension protobuf = context.getExtensions().getByType(ProtobufExtension.class);
        protobuf.protoc(protoc -> protoc.setArtifact(library(libs, "protoc")));
        protobuf.plugins(plugins -> {
            plugins.register("grpc", grpc -> grpc.setArtifact(library(libs, "grpcProtocGenGrpcJava")));
            plugins.register("grpcbss", grpcbss -> grpcbss.setPath(bssPluginJar.get().getSingleFile().getPath()));
        });
        protobuf.generateProtoTasks(tasks -> tasks.all().configureEach(task -> {
            task.getInputs().files(bssPluginJar);
            task.plugins(plugins -> {
                plugins.register("grpc");
                plugins.register("grpcbss");
            });
        }));

        Dependencies testFixtures = data.testFixtures().getOrNull();
        if (testFixtures == null) {
            return;
        }
        context.getPluginManager().apply("java-test-fixtures");
        DependencyNotations.addAll(context, testFixtures, dependencyScope -> "testFixtures"
                + Character.toUpperCase(dependencyScope.charAt(0)) + dependencyScope.substring(1));
        context.getExtensions().getByType(TestingExtension.class).getSuites().withType(JvmTestSuite.class)
                .configureEach(suite -> {
                    JvmComponentDependencies dependencies = suite.getDependencies();
                    dependencies.getImplementation().add(dependencies.getTestFixtures().modify(dependencies.project()));
                });
    }

    private static String library(VersionCatalog libs, String alias) {
        return libs.findLibrary(alias).orElseThrow().get().toString();
    }
}
