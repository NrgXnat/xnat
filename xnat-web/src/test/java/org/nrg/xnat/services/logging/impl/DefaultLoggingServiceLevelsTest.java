package org.nrg.xnat.services.logging.impl;

import org.junit.Test;
import org.nrg.xapi.exceptions.DataFormatException;
import org.nrg.xnat.services.logging.LoggingService;
import org.slf4j.event.Level;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code logging.level.<logger>=<level>} properties are read from the environment and applied through
 * {@link LoggingService#setLoggerLevel(String, String)}, the method behind the XAPI level endpoint, and a bad entry
 * is skipped without touching its logger or stopping the others.
 */
public class DefaultLoggingServiceLevelsTest {
    @Test
    public void readsLevelPropertiesKeyedByLoggerName() {
        final MockEnvironment environment = new MockEnvironment()
                .withProperty("logging.level.org.nrg.dicom.mizer.tags.TagPrivate", "ERROR")
                .withProperty("logging.level.root", "warn")
                .withProperty("xnat.logging.console", "plain");

        assertThat(DefaultLoggingService.configuredLevels(environment))
                .containsOnly(entry("org.nrg.dicom.mizer.tags.TagPrivate", "ERROR"), entry("root", "warn"));
    }

    @Test
    public void takesEachValueFromTheHighestPrecedenceSource() {
        final MockEnvironment environment = new MockEnvironment()
                .withProperty("logging.level.a", "INFO")
                .withProperty("logging.level.b", "WARN");
        environment.getPropertySources().addFirst(new MapPropertySource("override", Collections.singletonMap("logging.level.a", "ERROR")));

        assertThat(DefaultLoggingService.configuredLevels(environment)).containsOnly(entry("a", "ERROR"), entry("b", "WARN"));
    }

    @Test
    public void skipsPropertiesThatNameNoLoggerOrCantBeResolved() {
        final MockEnvironment environment = new MockEnvironment()
                .withProperty("logging.level.", "ERROR")
                .withProperty("logging.level.  ", "ERROR")
                .withProperty("logging.level.unresolved", "${no.such.property}")
                .withProperty("logging.level.ok", "DEBUG");

        assertThat(DefaultLoggingService.configuredLevels(environment)).containsOnly(entry("ok", "DEBUG"));
    }

    @Test
    public void appliesValidLevelsAndSkipsInvalidOnes() throws Exception {
        final LoggingService service = levelSettingService();
        final Map<String, String> levels = new LinkedHashMap<>();
        levels.put("a", "WARN");
        levels.put("b", "bogus");
        levels.put("c", " error ");
        levels.put("d", "");
        levels.put("e", null);
        levels.put("f", "OFF");

        DefaultLoggingService.applyLevels(levels, service);

        verify(service).setLoggerLevel("a", Level.WARN);
        verify(service).setLoggerLevel("c", Level.ERROR);
        for (final String skipped : new String[]{"b", "d", "e", "f"}) {
            verify(service, never()).setLoggerLevel(eq(skipped), any(Level.class));
        }
    }

    @Test
    public void aFailingEntryDoesNotStopTheOthers() throws Exception {
        final LoggingService service = levelSettingService();
        doThrow(new IllegalStateException("boom")).when(service).setLoggerLevel("a", Level.WARN);
        final Map<String, String> levels = new LinkedHashMap<>();
        levels.put("a", "WARN");
        levels.put("b", "INFO");

        DefaultLoggingService.applyLevels(levels, service);

        verify(service).setLoggerLevel("b", Level.INFO);
    }

    @Test
    public void anInvalidLevelNamesTheValidOnes() throws Exception {
        final LoggingService service = levelSettingService();

        assertThatThrownBy(() -> service.setLoggerLevel("a", "FATAL"))
                .isInstanceOf(DataFormatException.class)
                .hasMessageContaining("FATAL")
                .hasMessageContaining("ERROR, WARN, INFO, DEBUG, TRACE");
        verify(service, never()).setLoggerLevel(anyString(), any(Level.class));
    }

    private static LoggingService levelSettingService() throws Exception {
        final LoggingService service = mock(LoggingService.class);
        when(service.setLoggerLevel(anyString(), anyString())).thenCallRealMethod();
        return service;
    }
}
