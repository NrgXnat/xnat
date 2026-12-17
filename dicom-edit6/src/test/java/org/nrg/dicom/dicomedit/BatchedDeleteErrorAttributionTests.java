/*
 * DicomEdit: BatchedDeleteErrorAttributionTests
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.dicom.dicomedit;

import org.junit.Test;
import org.nrg.dicom.mizer.objects.DicomObjectI;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consecutive top-level deletes are applied in one pass and never enter
 * {@link DicomEditParseTreeVisitor#visitStatement}, so the visitor has to keep the statement it
 * reports for an error up to date for them itself.
 */
public class BatchedDeleteErrorAttributionTests {

    private static final String FAILURE = "delete failed";

    /** A DICOM object on which every delete fails and every other operation does nothing. */
    private static DicomObjectI objectFailingOnDelete() {
        return (DicomObjectI) Proxy.newProxyInstance(
                DicomObjectI.class.getClassLoader(),
                new Class<?>[]{DicomObjectI.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("delete")) {
                        throw new IllegalStateException(FAILURE);
                    }
                    return null;
                });
    }

    /** Runs the statements, which must fail in a delete, and returns the visitor as the failure left it. */
    private static DicomEditParseTreeVisitor runToFailure(final DicomEditParseTreeVisitor visitor,
                                                          final DE6Script script) {
        visitor.setDicomObject(objectFailingOnDelete());
        try {
            visitor.visit(script.getParseTree());
            fail("The delete should have failed.");
        } catch (IllegalStateException e) {
            assertEquals(FAILURE, e.getMessage());
        }
        return visitor;
    }

    private static DicomEditParseTreeVisitor runToFailure(final String... statements) throws Exception {
        final DE6Script script = script(statements);
        return runToFailure(new DicomEditParseTreeVisitor(script), script);
    }

    private static DE6Script script(final String... statements) throws Exception {
        final List<String> lines = Arrays.asList(statements);
        return new DE6Script.Builder().statements(lines).build();
    }

    @Test
    public void failureInARunIsReportedAgainstTheRunNotTheStatementBeforeIt() throws Exception {
        final DicomEditParseTreeVisitor visitor = runToFailure(
                "version \"6.1\"",
                "foo := \"abc\"",
                "-(0008,0006)",
                "-(0008,0012)",
                "-(0008,0014)");

        assertEquals(Integer.valueOf(3), visitor.getCurrentStatementLine());
        final String text = visitor.getCurrentStatementText();
        assertTrue(text, text.startsWith("-(0008,0006)"));
        assertTrue(text, text.contains("one of 3 consecutive deletes"));
        assertTrue(text, text.contains("lines 3-5"));
        assertFalse(text, text.contains("foo"));
    }

    @Test
    public void failureInASingleTopLevelDeleteIsReportedAgainstThatDelete() throws Exception {
        final DicomEditParseTreeVisitor visitor = runToFailure(
                "version \"6.1\"",
                "foo := \"abc\"",
                "-(0008,0006)",
                "bar := \"def\"");

        assertEquals(Integer.valueOf(3), visitor.getCurrentStatementLine());
        final String text = visitor.getCurrentStatementText();
        assertTrue(text, text.startsWith("-(0008,0006)"));
        assertFalse(text, text.contains("consecutive"));
    }

    @Test
    public void runIsReportedAgainstItsOwnLinesWhereverItStarts() throws Exception {
        final DicomEditParseTreeVisitor visitor = runToFailure(
                "version \"6.1\"",
                "foo := \"abc\"",
                "bar := \"def\"",
                "-(0010,0010)",
                "-(0010,0020)");

        assertEquals(Integer.valueOf(4), visitor.getCurrentStatementLine());
        assertTrue(visitor.getCurrentStatementText(), visitor.getCurrentStatementText().contains("lines 4-5"));
    }

    @Test
    public void failedRunDoesNotLeakIntoTheNextObject() throws Exception {
        final DE6Script failing = script(
                "version \"6.1\"",
                "-(0008,0006)",
                "-(0008,0012)");
        final DicomEditParseTreeVisitor visitor = runToFailure(new DicomEditParseTreeVisitor(failing), failing);
        assertTrue(visitor.getCurrentStatementText().contains("consecutive"));

        // The same visitor then fails in a delete nested in a block, which is not batched.
        final DE6Script nested = script(
                "version \"6.1\"",
                "foo := \"abc\"",
                "foo = \"abc\" ? -(0010,0010)");
        runToFailure(visitor, nested);

        assertEquals(Integer.valueOf(3), visitor.getCurrentStatementLine());
        assertFalse(visitor.getCurrentStatementText(), visitor.getCurrentStatementText().contains("consecutive"));
    }
}
