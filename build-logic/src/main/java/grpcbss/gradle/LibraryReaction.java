package grpcbss.gradle;

import java.util.Map;
import org.gradle.api.Project;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.api.xdl.Reaction;
import org.gradle.api.xdl.ReactionScope;

/** Names the jar of a {@link Library} in its manifest. */
public class LibraryReaction implements Reaction<Library, Project> {

    @Override
    public void on(Library data, Project context, ReactionScope scope) {
        String title = context.getName();
        Provider<String> version = context.getProviders().provider(() -> context.getVersion().toString());
        context.getTasks().named("jar", Jar.class, jar -> jar.getManifest().attributes(Map.of(
                "Implementation-Title", title,
                "Implementation-Version", version)));
    }
}
