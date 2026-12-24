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

DO
$_$
DECLARE
    indexed BOOLEAN;
BEGIN
    SELECT EXISTS(SELECT 1
                  FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                      JOIN pg_am am ON am.oid = c.relam
                  WHERE i.indrelid = 'public.xdat_field_mapping'::REGCLASS
                    AND am.amname = 'btree'
                    AND i.indisvalid
                    AND i.indpred IS NULL
                    AND i.indkey[0] = (SELECT attnum FROM pg_attribute WHERE attrelid = i.indrelid AND attname = 'field')
                    AND i.indkey[1] = (SELECT attnum FROM pg_attribute WHERE attrelid = i.indrelid AND attname = 'field_value'))
    INTO indexed;
    IF indexed
    THEN
        RETURN;
    END IF;

    LOCK TABLE public.xdat_field_mapping IN SHARE ROW EXCLUSIVE MODE;

    SELECT EXISTS(SELECT 1
                  FROM pg_index i
                      JOIN pg_class c ON c.oid = i.indexrelid
                      JOIN pg_am am ON am.oid = c.relam
                  WHERE i.indrelid = 'public.xdat_field_mapping'::REGCLASS
                    AND am.amname = 'btree'
                    AND i.indisvalid
                    AND i.indpred IS NULL
                    AND i.indkey[0] = (SELECT attnum FROM pg_attribute WHERE attrelid = i.indrelid AND attname = 'field')
                    AND i.indkey[1] = (SELECT attnum FROM pg_attribute WHERE attrelid = i.indrelid AND attname = 'field_value'))
    INTO indexed;
    IF indexed
    THEN
        RETURN;
    END IF;

    -- An index of this name that isn't valid, such as one left by a failed CREATE INDEX CONCURRENTLY, is replaced.
    DROP INDEX IF EXISTS public.xdat_field_mapping_field_field_value;
    CREATE INDEX xdat_field_mapping_field_field_value ON public.xdat_field_mapping (field, field_value);
END
$_$;
