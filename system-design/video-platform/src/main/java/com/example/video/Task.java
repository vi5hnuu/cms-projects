package com.example.video;

import java.nio.file.Path;
import java.util.List;

/** One kind of job. Must be safe to run twice: same inputs, same output keys. */
interface Task {
    /** What a run produced: an output for dependent tasks, and steps to add to the graph. */
    record Result(String output, List<Pipeline.Step> next) {}

    /** A failure that retrying won't fix, such as an upload that isn't a video. */
    class PermanentFailure extends RuntimeException {
        PermanentFailure(String message) {
            super(message);
        }
    }

    boolean handles(String jobName);

    Result run(Job job, Path workDir) throws Exception;
}
