package org.nrg.dicom.dicomedit.mizer;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.junit.Test;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.dicom.mizer.service.impl.MizerContextWithScript;
import org.nrg.dicom.mizer.tags.TagPath;
import org.nrg.test.workers.resources.ResourceManager;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * A context set with {@link DE6Mizer#setContext} keeps its applicator for the operation that set it, and only for
 * that operation. Two operations on the same project, subject, session, and script build equal contexts and can run
 * on separate threads.
 */
public class DE6MizerContextCacheTest {
    private static final File DICOM_FILE = ResourceManager.getInstance().getTestResourceFile(
            "dicom/1.MR.head_DHead.4.1.20061214.091206.156000.1632817982.dcm.gz");

    private static final List<String> SCRIPT = Arrays.asList(
            "version \"6.1\"",
            "(0008,103E) := \"first\"",
            "(0010,0010) := subject");

    @Test(timeout = 30000)
    public void anOperationWithAnEqualContextDoesntShareTheCachedApplicator() throws Exception {
        final DE6Mizer               mizer = new DE6Mizer();
        final MizerContextWithScript batch = context("SUBJ01");
        final MizerContextWithScript other = context("SUBJ01");
        assertEquals("the two operations' contexts should be equal", batch, other);

        mizer.setContext(batch);
        try {
            final PausingObject             first   = new PausingObject(DicomObjectFactory.newInstance(DICOM_FILE).getAttributes());
            final AtomicReference<Throwable> failure = new AtomicReference<>();
            final Thread batchThread = new Thread(() -> {
                try {
                    mizer.anonymize(first, batch);
                } catch (Throwable t) {
                    failure.set(t);
                }
            });
            batchThread.start();
            assertTrue("the batch should reach its first statement", first.paused.await(10, TimeUnit.SECONDS));

            // The other operation runs to the end while the batch is paused after its first statement.
            final DicomObjectI second = DicomObjectFactory.newInstance(DICOM_FILE);
            mizer.anonymize(second, other);

            first.resume.countDown();
            batchThread.join(10000);
            assertNull(failure.get());
            assertEquals("SUBJ01", second.getString(Tag.PatientName));
            assertEquals("the batch's object should be anonymized by its own operation", "SUBJ01", first.getString(Tag.PatientName));
        } finally {
            mizer.removeContext(batch);
        }
    }

    @Test
    public void theContextThatWasSetKeepsItsApplicatorUntilItIsRemoved() throws Exception {
        final DE6Mizer               mizer = new DE6Mizer();
        final MizerContextWithScript batch = context("SUBJ01");
        mizer.setContext(batch);

        // The cached applicator took the subject when the context was set, so a later change doesn't reach it.
        batch.setElement("subject", "CHANGED");
        assertEquals("SUBJ01", patientNameAfter(mizer, batch));

        mizer.removeContext(batch);
        assertEquals("CHANGED", patientNameAfter(mizer, batch));
    }

    private static MizerContextWithScript context(final String subject) {
        final MizerContextWithScript context = new MizerContextWithScript();
        context.setScript(SCRIPT);
        context.setElement("project", "PROJ01");
        context.setElement("subject", subject);
        context.setElement("session", "SESS01");
        return context;
    }

    private static String patientNameAfter(final DE6Mizer mizer, final MizerContextWithScript context) throws Exception {
        final DicomObjectI dicomObject = DicomObjectFactory.newInstance(DICOM_FILE);
        mizer.anonymize(dicomObject, context);
        return dicomObject.getString(Tag.PatientName);
    }

    /** Pauses inside its first assignment until it's told to go on. */
    private static final class PausingObject extends DicomObjectFactory.MizerDicomObject {
        private final CountDownLatch paused = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);

        private PausingObject(final Attributes attributes) {
            super(attributes);
        }

        @Override
        public void assign(final TagPath tagPath, final String value) {
            super.assign(tagPath, value);
            if (paused.getCount() > 0) {
                paused.countDown();
                try {
                    resume.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
