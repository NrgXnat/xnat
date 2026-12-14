package org.nrg.xdat.search;
/**
 * Developer: James Ransford <ransfordj@radiologics.com>
 * <p>
 * The purpose of this class is to prevent postgresql from truncating alias names (specifically for custom variables).
 * If we have an alias that is over 63 characters long, we use a shorter alias in its place: df_alias_ followed by a
 * hash of the name in lower case.
 * <p>
 * See: https://issues.xnat.org/browse/XNAT-6374
 * The issue is: I have a custom variable on the Manual QC Assessor called 'myvariablename'. If I do an advanced search
 * on MR Sessions joined with Manual QC Assessors, the alias for column name in the sql generated will end up being
 * something like: XNAT_QCMANUALASSESSORDATA_FIELD_MAP_XNAT_QCMANUALASSESSORDATA_FIELD_MAP_myvariablename
 * Since the alias is over 63 characters, postgresql will truncate the alias. We now have no idea what the new alias is,
 * so it makes it impossible to retrieve the value from the XFTTable at a later time. As a result, we end up with
 * blank values for this variable in the search results table.
 * <p>
 * In addition, if we have two custom variables myvariablename and myvariablename2, they would both get truncated in the
 * scenario above. Since postgres only keeps the first 63 characters, we end up with two aliases that are identical:
 * XNAT_QCMANUALASSESSORDATA_FIELD_MAP_XNAT_QCMANUALASSESSORDATA_F and XNAT_QCMANUALASSESSORDATA_FIELD_MAP_XNAT_QCMANUALASSESSORDATA_F
 * <p>
 * The alias is worked out from the name alone, so every server gives a name the same alias, and nothing is kept in
 * memory. A cached search built on one node, or before a restart, can be read, sorted and filtered on another. The
 * aliases used to be numbered in the order a server first met each name, which differed from one server to the next.
 * <p>
 * This class is mainly a temporary solution to a much larger issue in XNAT's search engine / query generating code and
 * should not be thought of as the ultimate fix for this issue.
 */

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.display.DisplayFieldReferenceI;
import org.nrg.xft.exception.ElementNotFoundException;
import org.nrg.xft.exception.XFTInitException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public class DisplayFieldAliasCache {
    /**
     * The longest name postgresql keeps whole.
     */
    private static final int MAX_NAME_LENGTH = 63;

    /**
     * Gets the result column name for a display field in a search. {@link DisplaySearch} names the column with this and
     * every presenter reads it back with this, so they agree for row IDs of any length.
     *
     * @param dfr             The display field reference.
     * @param rootElementName The full XML name of the search's root element.
     *
     * @return The result column name.
     */
    public static String getAlias(final DisplayFieldReferenceI dfr, final String rootElementName) throws XFTInitException, ElementNotFoundException {
        return getAlias(StringUtils.equalsIgnoreCase(dfr.getElementName(), rootElementName) ? dfr.getRowID() : dfr.getElementSQLName() + "_" + dfr.getRowID());
    }

    /**
     * Gets the alias for a field ID, as {@link #getAlias(String)} does, but accepts null.
     *
     * @param id The field ID.
     *
     * @return The alias, or null if the ID is null.
     */
    public static String findAlias(final String id) {
        return id == null ? null : getAlias(id);
    }

    /**
     * Gets the name a field's column has in a search: the field ID in lower case, or, for an ID over 63 characters,
     * df_alias_ followed by 32 hexadecimal digits of the SHA-256 hash of the ID in lower case.
     *
     * @param id The field ID.
     *
     * @return The column's name.
     */
    public static String getAlias(final String id) {
        final String key = id.toLowerCase();
        if (id.length() <= MAX_NAME_LENGTH) {
            return key;
        }
        try {
            final byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return "df_alias_" + HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform has SHA-256.
            throw new IllegalStateException(e);
        }
    }
}
