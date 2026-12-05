package org.nrg.xft.schema.Wrappers.GenericWrapper;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.nrg.framework.services.ContextService;
import org.nrg.xft.XFT;
import org.nrg.xft.db.ViewManager;
import org.nrg.xft.generators.SQLCreateGenerator;
import org.nrg.xft.meta.XFTMetaManager;
import org.nrg.xft.references.XFTPseudonymManager;
import org.nrg.xft.references.XFTReferenceManager;
import org.nrg.xft.schema.XFTManager;

import java.io.File;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The meta_data user columns and the extension column hold a handful of values, so XFT gives them a btree index but
 * no hash index. Other key columns keep both.
 */
public class GenericWrapperUtilsIndexTest {
    private static final Pattern LOW_CARDINALITY_HASH = Pattern.compile("USING HASH \\((insert_user_xdat_user_id|activation_user_xdat_user_id|extension)\\)");

    private static List<String> indexes;

    @BeforeClass
    public static void generateSql() throws Exception {
        ContextService.getInstance().setApplicationContext(null);
        final File schema = new File(GenericWrapperUtilsIndexTest.class.getClassLoader().getResource("schemas/security/security.xsd").toURI());
        XFT.init(schema.getParentFile().getParentFile().getParent());
        indexes = SQLCreateGenerator.GetSQLCreate(false).stream().map(String::trim).filter(sql -> sql.startsWith("CREATE INDEX")).toList();
    }

    @AfterClass
    public static void unloadSchema() {
        XFTManager.clean();
        XFTMetaManager.clean();
        XFTReferenceManager.clean();
        XFTPseudonymManager.clean();
        GenericWrapperElement.ClearElementCache();
        ViewManager.FIELD_MAPS.clear();
        ViewManager.FIELD_NAMES.clear();
    }

    @Test
    public void lowCardinalityColumnsGetNoHashIndex() {
        assertEquals(List.of(), indexes.stream().filter(sql -> LOW_CARDINALITY_HASH.matcher(sql).find()).toList());
    }

    @Test
    public void lowCardinalityColumnsKeepTheirBtreeIndex() {
        assertTrue(indexes.contains("CREATE INDEX xdat_user_meta_data_insert_user_xdat_user_id1 ON xdat_user_meta_data(insert_user_xdat_user_id);"));
        assertTrue(indexes.contains("CREATE INDEX xdat_user_meta_data_activation_user_xdat_user_id1 ON xdat_user_meta_data(activation_user_xdat_user_id);"));
        assertTrue(indexes.contains("CREATE INDEX xdat_stored_search_extension1 ON xdat_stored_search(extension);"));
    }

    @Test
    public void otherKeyColumnsKeepTheirHashIndex() {
        assertTrue(indexes.contains("CREATE INDEX xdat_user_user_info1_hash ON xdat_user USING HASH (user_info);"));
    }
}
