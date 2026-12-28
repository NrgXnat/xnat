package org.restlet.util;

import org.junit.Test;
import org.restlet.data.MediaType;
import org.restlet.resource.FileRepresentation;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class DateUtilsConcurrencyTest {
    // Run with JUnitCore and just the test classes, Restlet 1.1.10, JUnit and
    // Hamcrest on the classpath to reproduce the original hang without XNAT.
    @Test
    public void concurrentSnapshotsPreserveTimestamps() throws Exception {
        final int workers = 12;
        final CyclicBarrier start = new CyclicBarrier(workers);
        // A corrupt WeakHashMap can spin even after interruption.
        final ExecutorService pool = Executors.newFixedThreadPool(workers, task -> {
            Thread thread = new Thread(task, "restlet-date-worker");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                final int offset = i;
                tasks.add(() -> {
                    start.await();
                    int errors = 0;
                    for (int j = 0; j < 100_000; j++) {
                        // Distinct keys force concurrent resizes in the original cache.
                        Date input = new Date(j * workers + offset);
                        if (!input.equals(DateUtils.unmodifiable(input))) {
                            errors++;
                        }
                    }
                    return errors;
                });
            }
            for (Future<Integer> result : pool.invokeAll(tasks, 10, TimeUnit.SECONDS)) {
                assertFalse("DateUtils.unmodifiable hung", result.isCancelled());
                assertEquals("Corrupt date snapshots", 0, result.get().intValue());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void fileModificationDateRemainsImmutableAndFormatsAsHttpDate() throws Exception {
        File file = Files.createTempFile("restlet-date", ".txt").toFile();
        try {
            assertTrue(file.setLastModified(784111777000L));
            FileRepresentation representation = new FileRepresentation(file, MediaType.TEXT_PLAIN);
            Date modified = representation.getModificationDate();
            assertEquals(file.lastModified(), modified.getTime());
            assertEquals("Sun, 06 Nov 1994 08:49:37 GMT",
                    DateUtils.format(modified, DateUtils.FORMAT_RFC_1123.get(0)));
            assertThrows(UnsupportedOperationException.class, () -> modified.setTime(0));
            assertNull(DateUtils.unmodifiable(null));
        } finally {
            Files.delete(file.toPath());
        }
    }
}
