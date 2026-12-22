/*
 * core: org.nrg.xft.db.DBActionLongTextChangeTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.db;

import org.junit.Test;
import org.nrg.xft.XFTItem;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperElement;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperField;

import java.util.Hashtable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Whether {@link DBAction#hasNewFieldsImpl(XFTItem, XFTItem, boolean)} sees an edit of a long-text (LONGVARCHAR)
 * column as a change, and so writes it. Such columns used to store a submitted NULL as the text "NULL"; emptying the
 * field must clear that text, even though the text and the submitted NULL now format alike.
 */
public class DBActionLongTextChangeTest {
    private static final String FIELD = "field";

    @Test
    public void clearingStoredNullTextIsAChange() throws Exception {
        assertThat(changed("LONGVARCHAR", "NULL", "NULL")).isTrue();
        assertThat(changed("LONGVARCHAR", "null", "NULL")).isTrue();
    }

    @Test
    public void clearingTextIsAChange() throws Exception {
        assertThat(changed("LONGVARCHAR", "LOT-42", "NULL")).isTrue();
    }

    @Test
    public void newTextIsAChange() throws Exception {
        assertThat(changed("LONGVARCHAR", "NULL", "LOT-43")).isTrue();
        assertThat(changed("LONGVARCHAR", "LOT-42", "LOT-43")).isTrue();
    }

    @Test
    public void theSameTextIsNoChange() throws Exception {
        assertThat(changed("LONGVARCHAR", "LOT-42", "LOT-42")).isFalse();
    }

    @Test
    public void nullForAnEmptyColumnIsNoChange() throws Exception {
        assertThat(changed("LONGVARCHAR", null, "NULL")).isFalse();
    }

    private static boolean changed(final String type, final Object stored, final Object submitted) throws Exception {
        final GenericWrapperField field = mock(GenericWrapperField.class, RETURNS_DEEP_STUBS);
        when(field.isReference()).thenReturn(false);
        when(field.getXMLType().getLocalType()).thenReturn(type);

        final GenericWrapperElement element = mock(GenericWrapperElement.class);
        when(element.getField(FIELD)).thenReturn(field);

        final Hashtable<String, Object> storedProps = new Hashtable<>();
        if (stored != null) {
            storedProps.put(FIELD, stored);
        }
        final XFTItem storedItem = mock(XFTItem.class);
        when(storedItem.getProps()).thenReturn(storedProps);
        when(storedItem.getGenericSchemaElement()).thenReturn(element);
        when(storedItem.getProperty(FIELD)).thenReturn(stored);

        final Hashtable<String, Object> submittedProps = new Hashtable<>();
        submittedProps.put(FIELD, submitted);
        final XFTItem submittedItem = mock(XFTItem.class);
        when(submittedItem.getProps()).thenReturn(submittedProps);

        return DBAction.hasNewFieldsImpl(storedItem, submittedItem, false);
    }
}
