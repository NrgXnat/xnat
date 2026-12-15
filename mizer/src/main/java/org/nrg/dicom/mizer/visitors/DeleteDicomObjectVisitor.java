package org.nrg.dicom.mizer.visitors;

import org.nrg.dicom.mizer.objects.DicomElementI;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.dicom.mizer.objects.DicomObjectVisitor;
import org.nrg.dicom.mizer.tags.Tag;
import org.nrg.dicom.mizer.tags.TagPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;

/**
 * Delete tags matching any of tagPathsToDelete
 *
 * This will remove an entire sequence tag.
 * If a deletion happens to remove the last tag within a sequence item, the empty item will not be removed.
 *
 */
public class DeleteDicomObjectVisitor extends DicomObjectVisitor {
    private List<TagPath> tagPathsToDelete = Collections.emptyList();
    private static int PIXELDATA = 0x7FE00010;
    private static final Logger logger = LoggerFactory.getLogger(DicomObjectFactory.class);

    public void setTagPathToDelete(TagPath tagPathToDelete) {
        setTagPathsToDelete(Collections.singletonList(tagPathToDelete));
    }

    public void setTagPathsToDelete(List<TagPath> tagPathsToDelete) {
        this.tagPathsToDelete = tagPathsToDelete;
    }

    @Override
    public void visitTag(TagPath tagPath, DicomElementI dicomElement, DicomObjectI dicomObject) {
        // don't delete private creator ID tags here. Delete "empty" tags at end if desired.
        if( ! tagPath.isPrivateCreatorID() && matchesAny(tagPath, true)) {
            logger.debug("Delete tagPath = {}", tagPath);
            dicomObject.delete(dicomElement.tag());
        }
    }

    @Override
    public void visitSequenceTag(Tag tag, TagPath tagPath, DicomElementI dicomElement, DicomObjectI parentDicomObject) {
        if( PIXELDATA != tag.asInt()) {
            TagPath thisTagPath = new TagPath( tagPath).addTag( tag);
            if( matchesAny(thisTagPath, false)) {
                parentDicomObject.delete( dicomElement.tag());
            } else {
                super.visitSequenceTag(tag, tagPath, dicomElement, parentDicomObject);
            }
        }
    }

    // Every path is tested, without stopping at a match: TagPath.isExtendedMatch changes the regex the path matches with.
    private boolean matchesAny(TagPath tagPath, boolean extended) {
        boolean matches = false;
        for (TagPath tagPathToDelete : tagPathsToDelete) {
            matches |= extended ? tagPathToDelete.isExtendedMatch(tagPath) : tagPathToDelete.isMatch(tagPath);
        }
        return matches;
    }
}
