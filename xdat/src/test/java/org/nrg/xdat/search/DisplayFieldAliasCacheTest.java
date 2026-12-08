package org.nrg.xdat.search;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A field's column in a search is named after the field, or, when that name is too long for postgresql, after a hash
 * of it, so that every server names it the same way.
 */
public class DisplayFieldAliasCacheTest {
    private static final String LONG_NAME = "XNAT_QCMANUALASSESSORDATA_FIELD_MAP_XNAT_QCMANUALASSESSORDATA_FIELD_MAP_myvariablename";

    @Test
    public void aNameUpTo63CharactersIsItsOwnAliasInLowerCase() {
        assertThat(DisplayFieldAliasCache.getAlias("SUBJECT_LABEL")).isEqualTo("subject_label");
        assertThat(DisplayFieldAliasCache.getAlias("X".repeat(63))).isEqualTo("x".repeat(63));
    }

    @Test
    public void aLongerNameGetsTheSameAliasOnEveryServer() {
        // Worked out separately: df_alias_ and the first 32 hexadecimal digits of the SHA-256 hash of the lower-case name.
        assertThat(DisplayFieldAliasCache.getAlias(LONG_NAME)).isEqualTo("df_alias_39c5fe29520e605c5c66f49e156e7497");
        assertThat(DisplayFieldAliasCache.getAlias(LONG_NAME.toLowerCase())).isEqualTo("df_alias_39c5fe29520e605c5c66f49e156e7497");
        assertThat(DisplayFieldAliasCache.findAlias(LONG_NAME)).isEqualTo("df_alias_39c5fe29520e605c5c66f49e156e7497");
    }

    @Test
    public void longNamesThatShareTheirFirst63CharactersGetDifferentAliasesThatPostgresqlKeepsWhole() {
        final String first  = DisplayFieldAliasCache.getAlias(LONG_NAME);
        final String second = DisplayFieldAliasCache.getAlias(LONG_NAME + "2");
        assertThat(first).isNotEqualTo(second);
        assertThat(second).matches("df_alias_[0-9a-f]{32}").hasSizeLessThanOrEqualTo(63);
    }

    @Test
    public void findAliasAcceptsNull() {
        assertThat(DisplayFieldAliasCache.findAlias(null)).isNull();
    }
}
