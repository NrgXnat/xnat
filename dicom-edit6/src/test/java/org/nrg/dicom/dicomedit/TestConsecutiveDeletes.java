package org.nrg.dicom.dicomedit;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Sequence;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomOutputStream;
import org.junit.Test;
import org.nrg.dicom.mizer.objects.AnonymizationResult;
import org.nrg.dicom.mizer.objects.AnonymizationResultSuccess;
import org.nrg.dicom.mizer.objects.DicomObjectFactory.MizerDicomObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.nrg.dicom.dicomedit.TestUtils.bytes;

/**
 * Consecutive delete statements give the same result as applying each one in its own script, in any combination and order.
 */
public class TestConsecutiveDeletes {
    private static final List<String> DELETES = Arrays.asList(
            "-(0008,0006)",
            "-(0008,0012)",
            "-(0008,1110)[0]",
            "-(0019,{ACME}01)",
            "- + / (0008,1150)",
            "- * / (0008,0100)");

    // A private creator that reads "ACME" under ISO 2022 IR 87 and differently without it.
    private static final byte[] ESCAPED_CREATOR = "\u001B(BACME".getBytes(StandardCharsets.US_ASCII);

    private static final List<String> CHARSET_DELETES = Arrays.asList(
            "-(0011,{ACME}01)",
            "-(0008,0005)",
            "- * / (0011,{ACME}01)",
            "- * / (0008,0005)",
            "-(0010,0010)",
            "-(0008,1111)[0]");

    @Test
    public void testCharacterSetAtTopLevel() throws Exception {
        assertSameInEveryOrder(CHARSET_DELETES, () -> {
            final Attributes item = new Attributes();
            item.setString(0x00081150, VR.UI, "1.2.3");
            addEscapedPrivateBlock(item);
            final Attributes attributes = new Attributes();
            attributes.setString(0x00080005, VR.CS, "", "ISO 2022 IR 87");
            attributes.newSequence(0x00081111, 1).add(item);
            attributes.setString(0x00100010, VR.PN, "Doe^Jane");
            addEscapedPrivateBlock(attributes);
            return attributes;
        });
    }

    @Test
    public void testCharacterSetInItem() throws Exception {
        assertSameInEveryOrder(CHARSET_DELETES, () -> {
            final Attributes item = new Attributes();
            item.setString(0x00080005, VR.CS, "", "ISO 2022 IR 87");
            item.setString(0x00081150, VR.UI, "1.2.3");
            addEscapedPrivateBlock(item);
            final Attributes attributes = new Attributes();
            attributes.newSequence(0x00081111, 1).add(item);
            attributes.setString(0x00100010, VR.PN, "Doe^Jane");
            return attributes;
        });
    }

    @Test
    public void testSequenceBeforeFirstElement() throws Exception {
        assertSameInEveryOrder(DELETES, () -> {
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
    public void testElementBeforeFirstSequence() throws Exception {
        assertSameInEveryOrder(DELETES, () -> {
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

    private static void addEscapedPrivateBlock(final Attributes attributes) {
        attributes.setBytes(0x00110010, VR.LO, ESCAPED_CREATOR);
        attributes.setString(0x00111001, VR.LO, "private");
    }

    private static void assertSameInEveryOrder(final List<String> deletes, final Supplier<Attributes> source) throws Exception {
        final Map<String, BaseScriptApplicator> singles = new LinkedHashMap<>();
        for (final String delete : deletes) {
            singles.put(delete, BaseScriptApplicator.getInstance(bytes(delete + "\n")));
        }
        for (final List<String> order : arrangements(deletes)) {
            final MizerDicomObject oneAtATime = new MizerDicomObject(source.get());
            for (final String delete : order) {
                assertSuccess(singles.get(delete).apply(oneAtATime));
            }
            final MizerDicomObject together = new MizerDicomObject(source.get());
            assertSuccess(BaseScriptApplicator.getInstance(bytes(String.join("\n", order) + "\n")).apply(together));
            // Attributes.equals doesn't compare private creators' values, so compare the encoded datasets.
            if (!Arrays.equals(encode(oneAtATime.getAttributes()), encode(together.getAttributes()))) {
                fail(String.join(" ", order) + "\none at a time:\n" + oneAtATime.getAttributes() + "\ntogether:\n" + together.getAttributes());
            }
        }
    }

    private static byte[] encode(final Attributes attributes) throws IOException {
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        try (DicomOutputStream output = new DicomOutputStream(encoded, UID.ExplicitVRLittleEndian)) {
            output.writeDataset(null, attributes);
        }
        return encoded.toByteArray();
    }

    private static void assertSuccess(final AnonymizationResult result) {
        assertTrue(result.getMessage(), result instanceof AnonymizationResultSuccess);
    }

    // Every order of every nonempty subset of the items.
    private static List<List<String>> arrangements(final List<String> items) {
        final List<List<String>> arrangements = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            final List<String> rest = new ArrayList<>(items);
            final String first = rest.remove(i);
            arrangements.add(new ArrayList<>(Collections.singletonList(first)));
            for (final List<String> arrangement : arrangements(rest)) {
                arrangement.add(0, first);
                arrangements.add(arrangement);
            }
        }
        return arrangements;
    }
}
