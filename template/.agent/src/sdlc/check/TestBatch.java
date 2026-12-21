package sdlc.check;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

// Each batch has its own scratch tree for old tests. Inherited tests use the same
// build as their owner, but cannot select files or narrow a run to a single case.
interface TestBatch {
    Runner owner();
    Map<String, Runner.FileRun> run(Path checkout, List<String> files, int timeoutSeconds);
}
