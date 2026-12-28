--
-- web: src/main/resources/META-INF/xnat/scripts/init_field_mapping_indexes.sql
-- XNAT http://www.xnat.org
-- Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
-- All Rights Reserved
--
-- Released under the Simplified BSD.
--
-- Permission checks find the field mappings for an entity's projects by field and field value (see
-- data_type_fns_get_entity_permissions in init_data_type_access_functions.sql). This creates a btree index on those
-- two columns unless a valid btree index already starts with them, for example one an administrator created by hand.
-- The init scripts run at every start, so an existing database gets the index on its next start.
--
-- The build locks xdat_field_mapping against writes until initialization commits. The check runs again after the
-- lock is taken, so two nodes starting together don't both build it.
--
-- All of the init scripts run in one transaction, and permission checks work without this index, only slower. So a
-- build that fails is undone and logged as a warning, and the other scripts still take effect.
--

DO
$_$
DECLARE
    named   REGCLASS;
    indexed BOOLEAN;
BEGIN
    FOR attempt IN 1..2
    LOOP
        SELECT EXISTS(SELECT 1
                      FROM pg_index i
                          JOIN pg_class c ON c.oid = i.indexrelid
                          JOIN pg_am am ON am.oid = c.relam
                      WHERE i.indrelid = 'public.xdat_field_mapping'::REGCLASS
                        AND am.amname = 'btree'
                        AND i.indisvalid
                        AND i.indpred IS NULL
                        AND i.indnkeyatts >= 2 -- Columns after these are only INCLUDEd, and can't be searched.
                        AND i.indkey[0] = (SELECT attnum FROM pg_attribute WHERE attrelid = i.indrelid AND attname = 'field')
                        AND i.indkey[1] = (SELECT attnum FROM pg_attribute WHERE attrelid = i.indrelid AND attname = 'field_value'))
        INTO indexed;
        IF indexed
        THEN
            RETURN;
        END IF;
        IF attempt = 1
        THEN
            LOCK TABLE public.xdat_field_mapping IN SHARE ROW EXCLUSIVE MODE;
        END IF;
    END LOOP;

    -- An invalid index of this name on this table, such as one left by a failed CREATE INDEX CONCURRENTLY, is
    -- replaced. Anything else that has the name is left alone, and the database chooses another name for the index.
    named := to_regclass('public.xdat_field_mapping_field_field_value');
    IF EXISTS(SELECT 1
              FROM pg_index
              WHERE indexrelid = named
                AND indrelid = 'public.xdat_field_mapping'::REGCLASS
                AND NOT indisvalid
                AND NOT EXISTS(SELECT 1 FROM pg_constraint WHERE conindid = named))
    THEN
        DROP INDEX public.xdat_field_mapping_field_field_value;
        named := NULL;
    END IF;
    IF named IS NULL
    THEN
        CREATE INDEX xdat_field_mapping_field_field_value ON public.xdat_field_mapping (field, field_value);
    ELSE
        CREATE INDEX ON public.xdat_field_mapping (field, field_value);
    END IF;
EXCEPTION
    WHEN OTHERS THEN
        RAISE WARNING 'Could not create the index on xdat_field_mapping (field, field_value), so permission checks may be slow: %', SQLERRM;
END
$_$;
