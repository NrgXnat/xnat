/*
 * core: org.nrg.xdat.services.cache.impl.DefaultUserDataCacheServiceTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.services.cache.impl;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.services.cache.UserDataCache;

import java.io.File;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that a path asked of the user data cache stays inside that user's own folder. The path often comes from a
 * request, so a path that leads outside the folder is refused before any folder is created for it.
 */
public class DefaultUserDataCacheServiceTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private File                        cache;
    private DefaultUserDataCacheService service;

    @Before
    public void setUp() throws Exception {
        cache = temporary.newFolder("cache");
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getCachePath()).thenReturn(cache.getAbsolutePath());
        service = new DefaultUserDataCacheService(preferences);
    }

    @Test
    public void aPathInsideTheUsersFolderIsReturned() throws Exception {
        final File userFolder = service.getUserDataCache(7).toFile();

        final File file = service.getUserDataCacheFile(7, Path.of("csv", "mapping.xml"));

        assertThat(file.getCanonicalPath()).isEqualTo(new File(userFolder, "csv/mapping.xml").getCanonicalPath());
        assertThat(new File(userFolder, "csv")).isDirectory();
    }

    @Test
    public void aPathIntoAnotherUsersFolderIsRefused() {
        assertThatThrownBy(() -> service.getUserDataCacheFile(7, Path.of("..", "8", "upload.zip")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void aPathOutOfTheCacheIsRefusedAndCreatesNothing() throws Exception {
        final File outside = new File(cache.getParentFile(), "outside");

        assertThatThrownBy(() -> service.getUserDataCacheFile(7, Path.of("resources", "..", "..", "..", "..", "outside", "sub", "file.txt")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.getUserDataCacheFile(7, Path.of("..", "..", "..", "outside", "sub"), UserDataCache.Options.Folder))
                .isInstanceOf(IllegalArgumentException.class);

        // Nothing is created for a path that is refused.
        assertThat(outside).doesNotExist();
    }

    @Test
    public void anAbsolutePathIsStillRefused() {
        assertThatThrownBy(() -> service.getUserDataCacheFile(7, Path.of("/outside/file.txt")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
