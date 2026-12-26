package com.example.vod.worker.consumer;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * 消费者共用的本地工作目录清理。失败只打日志，不影响 ack / 重试。
 */
@Slf4j
final class WorkDirCleaner {

    private WorkDirCleaner() {
    }

    static void cleanup(Path workDir) {
        if (workDir == null || !Files.exists(workDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(workDir)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignore) {
                        }
                    });
        } catch (IOException e) {
            log.warn("cleanup workDir failed: {}", workDir, e);
        }
    }
}
