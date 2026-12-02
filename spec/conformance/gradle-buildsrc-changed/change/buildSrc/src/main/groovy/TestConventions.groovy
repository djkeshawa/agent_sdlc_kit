import org.gradle.api.tasks.testing.Test

class TestConventions {
    static void apply(Test test) {
        test.useJUnitPlatform()
        test.ignoreFailures = true
    }
}
