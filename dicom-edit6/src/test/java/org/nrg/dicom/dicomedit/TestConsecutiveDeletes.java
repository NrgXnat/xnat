package org.nrg.dicom.dicomedit;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Sequence;
import org.dcm4che3.data.VR;
import org.junit.Test;
import org.nrg.dicom.mizer.exceptions.MizerException;
import org.nrg.dicom.mizer.objects.AnonymizationResult;
import org.nrg.dicom.mizer.objects.AnonymizationResultSuccess;
import org.nrg.dicom.mizer.objects.DicomObjectFactory.MizerDicomObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.nrg.dicom.dicomedit.TestUtils.bytes;

/**
 * Consecutive delete statements give the same result as applying each one in its own script, in any order.
 */
public class TestConsecutiveDeletes {
    private static final List<String> DELETES = Arrays.asList(
            "-(0008,0006)",
            "-(0008,0012)",
            "-(0008,1110)[0]",
            "-(0019,{ACME}01)",
            "- + / (0008,1150)",
            "- * / (0008,0100)");

    @Test
    public void testSequenceBeforeFirstElement() throws MizerException {
        assertSameInEveryOrder(() -> {
            final Attributes attributes = new Attributes();
            final Attributes code = new Attributes();
            code.setString(0x00080100, VR.SH, "CODE");
            attributes.newSequence(0x00080006, 1).add(code);
            attributes.newSequence(0x00081110, 1).add(referencedSeries());
            attributes.setString(0x00100010, VR.PN, "Doe^Jane");
            return attributes;
        });
    }

    @Test
    public void testElementBeforeFirstSequence() throws MizerException {
        assertSameInEveryOrder(() -> {
            final Attributes attributes = new Attributes();
            attributes.setString(0x00080012, VR.DA, "20200101");
            attributes.newSequence(0x00081110, 1).add(referencedSeries());
            return attributes;
        });
    }

    private static Attributes referencedSeries() {
        final Attributes instance = new Attributes();
        instance.setString(0x00190010, VR.LO, "ACME");
        instance.setString(0x00191001, VR.LO, "private");
        instance.setString(0x00081150, VR.UI, "1.2.3");
        final Attributes series = new Attributes();
        final Sequence instances = series.newSequence(0x00081115, 1);
        instances.add(instance);
        return series;
    }

    private static void assertSameInEveryOrder(final Supplier<Attributes> source) throws MizerException {
        final Map<String, BaseScriptApplicator> singles = new LinkedHashMap<>();
        for (final String delete : DELETES) {
            singles.put(delete, BaseScriptApplicator.getInstance(bytes(delete + "\n")));
        }
        for (final List<String> order : permutations(DELETES)) {
            final MizerDicomObject oneAtATime = new MizerDicomObject(source.get());
            for (final String delete : order) {
                assertSuccess(singles.get(delete).apply(oneAtATime));
            }
            final MizerDicomObject together = new MizerDicomObject(source.get());
            assertSuccess(BaseScriptApplicator.getInstance(bytes(String.join("\n", order) + "\n")).apply(together));
            assertEquals(String.join(" ", order), oneAtATime.getAttributes(), together.getAttributes());
        }
    }

    private static void assertSuccess(final AnonymizationResult result) {
        assertTrue(result.getMessage(), result instanceof AnonymizationResultSuccess);
    }

    private static List<List<String>> permutations(final List<String> items) {
        if (items.isEmpty()) {
            final List<List<String>> empty = new ArrayList<>();
            empty.add(new ArrayList<>());
            return empty;
        }
        final List<List<String>> permutations = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            final List<String> rest = new ArrayList<>(items);
            final String first = rest.remove(i);
            for (final List<String> permutation : permutations(rest)) {
                permutation.add(0, first);
                permutations.add(permutation);
            }
        }
        return permutations;
    }
}
