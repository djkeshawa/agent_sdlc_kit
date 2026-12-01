import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test

class DemoTestsPlugin implements Plugin<Project> {
    void apply(Project project) {
        project.tasks.withType(Test).configureEach { Test test ->
            test.useJUnitPlatform()
            test.ignoreFailures = true
        }
    }
}
