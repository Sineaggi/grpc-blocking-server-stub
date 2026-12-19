package grpcbss.gradle;

import java.util.Map;
import org.gradle.api.NamedDomainObjectProvider;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.plugins.jvm.JvmTestSuite;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.xdl.Reaction;
import org.gradle.api.xdl.ReactionScope;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.testing.base.TestingExtension;

/** Applies {@code java-library} with the toolchain, group, dependencies and test suites of a {@link JavaComponent}. */
public class JavaComponentReaction implements Reaction<JavaComponent, Project> {

    @Override
    public void on(JavaComponent data, Project context, ReactionScope scope) {
        context.getPluginManager().apply("java-library");
        context.setGroup(data.group().get());

        JavaPluginExtension java = context.getExtensions().getByType(JavaPluginExtension.class);
        java.getToolchain().getLanguageVersion().set(data.javaVersion().map(JavaLanguageVersion::of));
        Provider<Integer> javaRelease = data.javaRelease();
        context.getTasks().named("compileJava", JavaCompile.class, compile ->
                compile.getOptions().getRelease().set(javaRelease));

        Dependencies dependencies = data.dependencies().getOrNull();
        if (dependencies != null) {
            DependencyNotations.addAll(context, dependencies, java.getSourceSets().getByName("main"));
        }

        TestingExtension testing = context.getExtensions().getByType(TestingExtension.class);
        Provider<String> junitJupiterVersion = data.junitJupiterVersion();
        testing.getSuites().withType(JvmTestSuite.class).configureEach(suite ->
                suite.useJUnitJupiter(junitJupiterVersion));

        Map<String, TestSuite> suites = data.testing().flatMap(Testing::suites).getOrElse(Map.of());
        suites.forEach((name, suiteData) -> {
            NamedDomainObjectProvider<JvmTestSuite> suite;
            if (name.equals("test")) {
                suite = testing.getSuites().named("test", JvmTestSuite.class);
            } else {
                suite = testing.getSuites().register(name, JvmTestSuite.class, registered ->
                        registered.getDependencies().getImplementation().add(registered.getDependencies().project()));
                context.getTasks().named("check", check -> check.dependsOn(suite));
            }
            Dependencies suiteDependencies = suiteData.dependencies().getOrNull();
            if (suiteDependencies != null) {
                suite.configure(configured ->
                        DependencyNotations.addAll(context, suiteDependencies, configured.getSources()));
            }
        });
    }
}
