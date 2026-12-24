package com.floatai.app;
import java.nio.file.Files;
import java.nio.file.Path;

/** Export the exact runtime strings for an offline test in Chrome. */
public class Render {
    public static void main(String[] args) throws Exception {
        Files.writeString(Path.of("qa/job.js"),"("+ChatGpt.JOB+")");
        Files.writeString(Path.of("qa/status.js"),ChatGpt.WATCH);
        Files.writeString(Path.of("qa/reply.js"),ChatGpt.FOLDER_REPLY);
        Files.writeString(Path.of("qa/task.js"),"("+ChatGpt.TASK_STATUS+")");
    }
}
