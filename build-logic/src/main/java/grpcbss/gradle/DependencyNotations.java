package grpcbss.gradle;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.artifacts.MinimalExternalModuleDependency;
import org.gradle.api.artifacts.VersionCatalogsExtension;
import org.gradle.api.artifacts.dsl.DependencyHandler;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.SourceSet;

/** Adds the {@link DependencyNotation}s of a project file to the configurations of a project. */
final class DependencyNotations {

    private DependencyNotations() {}

    /** Adds each scope of {@code dependencies} to the configurations of {@code sourceSet}. */
    static void addAll(Project project, Dependencies dependencies, SourceSet sourceSet) {
        addAll(project, dependencies, scope -> switch (scope) {
            case "api" -> sourceSet.getApiConfigurationName();
            case "implementation" -> sourceSet.getImplementationConfigurationName();
            case "compileOnly" -> sourceSet.getCompileOnlyConfigurationName();
            case "runtimeOnly" -> sourceSet.getRuntimeOnlyConfigurationName();
            default -> throw new IllegalArgumentException(scope);
        });
    }

    static void addAll(Project project, Dependencies dependencies, Function<String, String> configurationOfScope) {
        add(project, configurationOfScope, "api", dependencies.api().getOrElse(List.of()));
        add(project, configurationOfScope, "implementation", dependencies.implementation().getOrElse(List.of()));
        add(project, configurationOfScope, "compileOnly", dependencies.compileOnly().getOrElse(List.of()));
        add(project, configurationOfScope, "runtimeOnly", dependencies.runtimeOnly().getOrElse(List.of()));
    }

    private static void add(
            Project project, Function<String, String> configurationOfScope, String scope,
            List<DependencyNotation> notations) {
        if (notations.isEmpty()) {
            return;
        }
        String configuration = configurationOfScope.apply(scope);
        DependencyHandler handler = project.getDependencies();
        for (DependencyNotation notation : notations) {
            if (notation instanceof DependencyNotation.SymbolValue alias) {
                handler.addProvider(configuration, library(project, alias.value()));
            } else if (notation instanceof DependencyNotation.StringValue coordinates) {
                handler.add(configuration, coordinates.value());
            } else if (notation instanceof ProjectDependency dependency) {
                handler.add(configuration, handler.project(Map.of("path", dependency.project().get())));
            } else if (notation instanceof PlatformDependency dependency) {
                handler.addProvider(configuration, handler.platform(library(project, dependency.platform().get())));
            } else {
                throw new IllegalStateException("Unknown dependency notation: " + notation);
            }
        }
    }

    private static Provider<MinimalExternalModuleDependency> library(Project project, String symbol) {
        String alias = symbol.startsWith(":") ? symbol.substring(1) : symbol;
        return project.getExtensions().getByType(VersionCatalogsExtension.class)
                .named("libs")
                .findLibrary(alias)
                .orElseThrow(() -> new GradleException(
                        "No library '" + alias + "' in the version catalog 'libs' (gradle/libs.versions.toml)"));
    }
}
