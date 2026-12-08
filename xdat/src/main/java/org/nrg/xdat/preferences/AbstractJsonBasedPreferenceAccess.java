package org.nrg.xdat.preferences;

import com.fasterxml.jackson.databind.JavaType;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.nrg.framework.services.SerializerService;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xft.security.UserI;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

@Slf4j
public abstract class AbstractJsonBasedPreferenceAccess implements PreferenceAccess {

    private static final ResourceLoader RESOURCE_LOADER = new DefaultResourceLoader();

    private final Map<String, List<String>> accessLevels;

    protected AbstractJsonBasedPreferenceAccess(final SerializerService serializer, final String resource) throws IOException {
        final Resource accessProperties = RESOURCE_LOADER.getResource(resource);
        try (final InputStream inputStream = accessProperties.getInputStream()) {
            final JavaType mapType = serializer.getMapStringListString();
            accessLevels = StringUtils.endsWithAny(resource, ".yml", ".yaml")
                           ? serializer.deserializeYaml(inputStream, mapType)
                           : serializer.deserializeJson(inputStream, mapType);
        }
        Stream.of(KEY_PUBLIC, KEY_AUTHENTICATED, KEY_ADMIN).forEach(level -> {
            if (!accessLevels.containsKey(level)) {
                accessLevels.put(level, Collections.emptyList());
            }
            log.debug("Found {} entries for access level {}", accessLevels.get(level).size(), level);
        });
        accessLevels.get(KEY_AUTHENTICATED).addAll(accessLevels.get(KEY_PUBLIC));
        accessLevels.get(KEY_ADMIN).addAll(accessLevels.get(KEY_AUTHENTICATED));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public abstract String getPreferenceTool();

    /**
     * {@inheritDoc}
     * <p>
     * Reads the role tables on each call. To check more than one preference for the same user, call
     * {@link #readablePreferences(UserI)} once and apply the returned test to each preference.
     */
    @Override
    public boolean canRead(final UserI user, final String preference) {
        return readablePreferences(user).test(preference);
    }

    /**
     * Gets a test for the preferences the user can read. Whether the user is a site administrator is read from the
     * role tables once, when this method is called, and not from the authorities cached on the user object, which
     * keep the value they had at sign-in. Call this method once per request and apply the returned test to each
     * preference: {@link #canRead(UserI, String)} reads the role tables on every call.
     *
     * @param user The user object to check
     *
     * @return A test that returns true for each preference the user can read.
     */
    public Predicate<String> readablePreferences(final UserI user) {
        if (user.isGuest()) {
            return accessLevels.get(KEY_PUBLIC)::contains;
        }
        // Admin can access them all so no need to look further.
        if (Roles.isSiteAdmin(user)) {
            return preference -> true;
        }
        return accessLevels.get(KEY_AUTHENTICATED)::contains;
    }
}
