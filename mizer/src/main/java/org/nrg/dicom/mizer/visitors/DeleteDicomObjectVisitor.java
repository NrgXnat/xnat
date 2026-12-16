package org.nrg.dicom.mizer.visitors;

import org.nrg.dicom.mizer.objects.DicomElementI;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.dicom.mizer.objects.DicomObjectVisitor;
import org.nrg.dicom.mizer.tags.Tag;
import org.nrg.dicom.mizer.tags.TagPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.BitSet;
import java.util.Collections;
import java.util.List;

/**
 * Delete tags matching tagPathsToDelete in one walk. For the same result as deleting with each tagPath in turn, use
 * {@link DicomObjectI#delete(List)}.
 *
 * This will remove an entire sequence tag.
 * If a deletion happens to remove the last tag within a sequence item, the empty item will not be removed.
 */
public class DeleteDicomObjectVisitor extends DicomObjectVisitor {
    private List<TagPath> tagPathsToDelete = Collections.emptyList();
    // Indexes of the tagPaths that would reach the tags being visited if each deleted in turn. Each tagPath is tested
    // against only those tags, in the order of its own visit, since a TagPath's matches depend on what it was tested
    // against before.
    private BitSet reaching = new BitSet();
    private static int PIXELDATA = 0x7FE00010;
    private static final Logger logger = LoggerFactory.getLogger(DicomObjectFactory.class);

    public void setTagPathToDelete(TagPath tagPathToDelete) {
        setTagPathsToDelete(Collections.singletonList(tagPathToDelete));
    }

    public void setTagPathsToDelete(List<TagPath> tagPathsToDelete) {
        this.tagPathsToDelete = tagPathsToDelete;
        reaching = new BitSet();
        reaching.set(0, tagPathsToDelete.size());
    }

    @Override
    public void visitTag(TagPath tagPath, DicomElementI dicomElement, DicomObjectI dicomObject) {
        // don't delete private creator ID tags here. Delete "empty" tags at end if desired.
        if( ! tagPath.isPrivateCreatorID() && firstMatch(tagPath, true) >= 0) {
            logger.debug("Delete tagPath = {}", tagPath);
            dicomObject.delete(dicomElement.tag());
        }
    }

    @Override
    public void visitSequenceTag(Tag tag, TagPath tagPath, DicomElementI dicomElement, DicomObjectI parentDicomObject) {
        if( PIXELDATA != tag.asInt()) {
            TagPath thisTagPath = new TagPath( tagPath).addTag( tag);
            final int match = firstMatch(thisTagPath, false);
            final BitSet reachingItems = reaching.get(0, match >= 0 ? match : tagPathsToDelete.size());
            if (!reachingItems.isEmpty()) {
                final BitSet reachingSequence = reaching;
                reaching = reachingItems;
                super.visitSequenceTag(tag, tagPath, dicomElement, parentDicomObject);
                reaching = reachingSequence;
            }
            if (match >= 0) {
                parentDicomObject.delete( dicomElement.tag());
            }
        }
    }

    // The first reaching tagPath that matches: the tagPaths after it would not reach a tag it deletes.
    private int firstMatch(TagPath tagPath, boolean extended) {
        for (int i = reaching.nextSetBit(0); i >= 0; i = reaching.nextSetBit(i + 1)) {
            final TagPath tagPathToDelete = tagPathsToDelete.get(i);
            if (extended ? tagPathToDelete.isExtendedMatch(tagPath) : tagPathToDelete.isMatch(tagPath)) {
                return i;
            }
        }
        return -1;
    }
}
