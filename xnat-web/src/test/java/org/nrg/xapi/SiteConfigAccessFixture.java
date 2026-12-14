package org.nrg.xapi;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.type.TypeFactory;
import org.nrg.framework.services.SerializerService;
import org.nrg.xdat.preferences.SiteConfigAccess;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Builds a real {@link SiteConfigAccess} over three known access levels in place of the levels in
 * site-config-access.yaml, so tests exercise the real read rule.
 */
public final class SiteConfigAccessFixture {
    public static final String PUBLIC_PREF        = "publicOne";
    public static final String AUTHENTICATED_PREF = "authenticatedOne";
    public static final String ADMIN_PREF         = "adminOne";
    public static final String OTHER_ADMIN_PREF   = "adminTwo";

    private SiteConfigAccessFixture() {
    }

    public static SiteConfigAccess create() throws IOException {
        final Map<String, List<String>> levels = new HashMap<>();
        levels.put("public", new ArrayList<>(Arrays.asList(PUBLIC_PREF)));
        levels.put("authenticated", new ArrayList<>(Arrays.asList(AUTHENTICATED_PREF)));
        levels.put("admin", new ArrayList<>(Arrays.asList(ADMIN_PREF, OTHER_ADMIN_PREF)));
        final SerializerService serializer = mock(SerializerService.class);
        final JavaType mapType = TypeFactory.defaultInstance().constructType(Map.class);
        when(serializer.getMapStringListString()).thenReturn(mapType);
        when(serializer.deserializeYaml(any(InputStream.class), eq(mapType))).thenReturn(levels);
        return new SiteConfigAccess(serializer);
    }
}
