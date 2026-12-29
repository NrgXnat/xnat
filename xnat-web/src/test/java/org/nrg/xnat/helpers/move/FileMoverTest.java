/*
 * web: org.nrg.xnat.helpers.move.FileMoverTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.move;

import com.google.common.collect.ArrayListMultimap;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.nrg.action.ClientException;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.services.cache.UserDataCache;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.helpers.resource.direct.ResourceModifierA;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.helpers.uri.archive.ResourceURII;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Moving a file from the user cache into a resource stores the file as it is, and a move that the resource refuses
 * because the file is already there is reported, not passed off as a success.
 */
public class FileMoverTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private MockedStatic<XDAT> _xdat;
    private File               _cached;

    @Before
    public void setUp() throws Exception {
        _cached = temporary.newFile("upload.zip");
        Files.write(_cached.toPath(), new byte[]{1});

        final UserDataCache cache = mock(UserDataCache.class);
        when(cache.getUserDataCacheFile(isNull(UserI.class), any(Path.class))).thenReturn(_cached);
        final ContextService context = mock(ContextService.class);
        when(context.getBean(UserDataCache.class)).thenReturn(cache);
        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getContextService).thenReturn(context);
    }

    @After
    public void tearDown() {
        _xdat.close();
    }

    @Test
    public void aMoveWithOverwriteStoresTheFileAsItIs() throws Exception {
        final ResourceModifierA modifier = mock(ResourceModifierA.class);
        when(modifier.addFile(anyList(), any(), any(), any(), any(), anyBoolean())).thenReturn(Collections.emptyList());

        assertThat(moverAddingWith(true, modifier).call(source(), destination(), null)).isTrue();

        // The last argument is "extract": overwrite must not turn it on.
        verify(modifier).addFile(anyList(), eq("files"), isNull(), isNull(), isNull(), eq(false));
    }

    @Test
    public void aMoveRefusedAsADuplicateIsReported() throws Exception {
        final ResourceModifierA modifier = mock(ResourceModifierA.class);
        when(modifier.addFile(anyList(), any(), any(), any(), any(), anyBoolean())).thenReturn(List.of("upload.zip"));

        assertThatThrownBy(() -> moverAddingWith(false, modifier).call(source(), destination(), null))
                .isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(409))
                .hasMessageContaining("overwrite=true");
    }

    private static FileMover moverAddingWith(final boolean overwrite, final ResourceModifierA modifier) throws Exception {
        final FileMover mover = spy(new FileMover(overwrite, null, ArrayListMultimap.create()));
        doReturn(modifier).when(mover).buildResourceModifier(any(), anyBoolean(), any(), any());
        doReturn(null).when(mover).buildResourceInfo(any());
        return mover;
    }

    private static URIManager.UserCacheURI source() {
        return new URIManager.UserCacheURI(Collections.singletonMap(URIManager.XNAME, "upload.zip"), "/user/cache/resources/upload.zip");
    }

    private static ResourceURII destination() {
        final ResourceURII dest = mock(ResourceURII.class);
        when(dest.getResourceLabel()).thenReturn("files");
        when(dest.getResourceFilePath()).thenReturn("/");
        when(dest.getProps()).thenReturn(Collections.emptyMap());
        return dest;
    }
}
