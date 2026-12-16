/*
 * core: org.nrg.xdat.XDAT
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat;

import lombok.extern.slf4j.Slf4j;
import org.apache.activemq.command.ActiveMQQueue;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apache.turbine.util.RunData;
import org.apache.velocity.context.Context;
import org.nrg.config.entities.Configuration;
import org.nrg.config.exceptions.ConfigServiceException;
import org.nrg.config.services.ConfigService;
import org.nrg.framework.configuration.SerializerConfig;
import org.nrg.framework.constants.Scope;
import org.nrg.framework.event.EventI;
import org.nrg.framework.exceptions.NrgRuntimeException;
import org.nrg.framework.exceptions.NrgServiceError;
import org.nrg.framework.exceptions.NrgServiceRuntimeException;
import org.nrg.framework.orm.DatabaseHelper;
import org.nrg.framework.services.ContextService;
import org.nrg.framework.services.SerializerService;
import org.nrg.mail.api.NotificationType;
import org.nrg.mail.services.MailService;
import org.nrg.notify.api.CategoryScope;
import org.nrg.notify.api.SubscriberType;
import org.nrg.notify.entities.Category;
import org.nrg.notify.entities.Channel;
import org.nrg.notify.entities.Definition;
import org.nrg.notify.entities.Subscriber;
import org.nrg.notify.entities.Subscription;
import org.nrg.notify.exceptions.DuplicateSubscriberException;
import org.nrg.notify.services.NotificationService;
import org.nrg.prefs.services.NrgPreferenceService;
import org.nrg.xdat.base.BaseElement;
import org.nrg.xdat.display.DisplayManager;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.ElementSecurity;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.UserHelper;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.security.user.exceptions.UserInitException;
import org.nrg.xdat.security.user.exceptions.UserNotFoundException;
import org.nrg.xdat.services.DataTypeAwareEventService;
import org.nrg.xdat.services.ThemeService;
import org.nrg.xdat.services.XdatUserAuthService;
import org.nrg.xdat.services.cache.GroupsAndPermissionsCache;
import org.nrg.xdat.turbine.modules.actions.XDATLoginUser;
import org.nrg.xdat.turbine.utils.AccessLogger;
import org.nrg.xdat.turbine.utils.PopulateItem;
import org.nrg.xft.ItemI;
import org.nrg.xft.XFT;
import org.nrg.xft.XFTItem;
import org.nrg.xft.db.ViewManager;
import org.nrg.xft.exception.ElementNotFoundException;
import org.nrg.xft.generators.SQLCreateGenerator;
import org.nrg.xft.generators.SQLUpdateGenerator;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperElement;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperUtils;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.FileUtils;
import org.slf4j.Logger;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.ClassUtils;
import org.springframework.util.CollectionUtils;

import javax.jms.Destination;
import javax.servlet.http.HttpServletRequest;
import javax.sql.DataSource;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.nrg.config.entities.Configuration.DISABLED_STRING;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ADMIN;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ANONYMOUS;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_USER;
import static org.nrg.xdat.security.helpers.Users.getGrantedAuthorities;

/**
 * @author Tim
 */
// TODO: Remove all @SuppressWarnings() annotations.
@SuppressWarnings({"unused", "WeakerAccess"})
@Slf4j
public class XDAT {
    public static final String IP_WHITELIST_TOOL               = "ipWhitelist";
    public static final String IP_WHITELIST_PATH               = "/system/ipWhitelist";
    public static final String ADMIN_USERNAME_FOR_SUBSCRIPTION = "ADMIN_USER";
    public static final String ELEMENT_NOT_FOUND_MESSAGE       = "Element not found: {}. The data type may not be configured or may be missing. Check the xdat_element_security table for invalid entries or data types that should be installed or re-installed.";
    public static final String FIELD_NOT_FOUND_MESSAGE         = "Field not found: {}. The data type may not be configured or may be missing. Check the xdat_element_security table for invalid entries or data types that should be installed or re-installed.";
    public static final String XFT_INIT_EXCEPTION_MESSAGE      = "An error occurred trying initialize or access XFT.";
    public static final String DEFAULT_REQUEST_QUEUE           = "defaultRequestQueue";

    private static final CharSequence[] STANDALONE_APP_KEYS = {"APP_NAME_", "JAVA_MAIN_CLASS_", "JOB_NAME", "BUILD_DISPLAY_NAME", "BUILD_ID", "BUILD_NUMBER", "BUILD_TAG", "BUILD_URL"};

	private static ContextService             _contextService;
	private static DataSource                 _dataSource;
	private static NamedParameterJdbcTemplate _namedParameterJdbcTemplate;
	private static JdbcTemplate               _jdbcTemplate;
	private static MailService                _mailService;
	private static ThemeService               _themeService;
	private static NotificationService        _notificationService;
	private static XdatUserAuthService        _xdatUserAuthService;
	private static ConfigService              _configurationService;
	private static SerializerService          _serializerService;
	private static DataTypeAwareEventService  _eventService;
	private static SiteConfigPreferences      _siteConfigPreferences;
	private static CacheManager               _cacheManager;
	private static NotificationsPreferences   _notificationsPreferences;
	private static File                       _screenTemplatesFolder;
	private static NrgPreferenceService       _preferenceService;

	private static       String            _configFilesLocation    = null;
	private static final Map<String, File> _screenTemplatesFolders = new HashMap<>();

	private String instanceSettingsLocation = null;

	public void configure(org.apache.commons.configuration.Configuration configuration) 	{
		instanceSettingsLocation = configuration.getString("instance_settings_directory");
	}

	public void initialize()
	{
		try {
			log.info("Starting Service XDAT");
			init(instanceSettingsLocation);
		} catch (Exception exception) {
			log.error("An error occurred trying to start the XDAT service", exception);
		}
	}

	public static Map<String, Long> getTotalCounts() {
		final GroupsAndPermissionsCache cache = getContextService().getBeanSafely(GroupsAndPermissionsCache.class);
		return cache != null ? cache.getTotalCounts(): Collections.emptyMap();
	}

	public static String getConfigValue(final Configuration config) {
		return getConfigValue(config, null);
	}

	public static String getConfigValue(final Configuration config, final String defaultValue) {
		return config == null || StringUtils.equals(DISABLED_STRING, config.getStatus()) ? defaultValue : config.getContents();
	}

	public static String getConfigValue(final String toolName, final String path) {
		return getConfigValue(toolName, path, null);
	}

	public static String getConfigValue(final String toolName, final String path, final String defaultValue) {
		return getConfigValue(getConfigService().getConfig(toolName, path), defaultValue);
	}

	public static String getConfigValue(final String project, final String toolName, final String path, final boolean inherit) {
		return getConfigValue(project, toolName, path, inherit, null);
	}

	public static String getConfigValue(final String project, final String toolName, final String path, final boolean inherit, final String defaultValue) {
		return getConfigValue(Optional.ofNullable(getConfigService().getConfig(toolName, path, Scope.Project, project))
									  .orElseGet(() -> inherit ? XDAT.getConfigService().getConfig(toolName, path) : null));
	}

	public static boolean getBooleanConfigValue(final String toolName, final String path, final boolean defaultValue) {
		return getBooleanValue(getConfigValue(toolName, path), defaultValue);
	}

	public static boolean getBooleanConfigValue(final String project, final String toolName, final String path, final boolean inherit, final boolean defaultValue) {
		return getBooleanValue(getConfigValue(project, toolName, path, inherit, null), defaultValue);
	}

	private static boolean getBooleanValue(final String config, final boolean _default) {
		return StringUtils.isNotBlank(config) ? BooleanUtils.toBoolean(config.trim()) : _default;
	}

	public static List<String> getWhitelistedIPs(UserI user) throws ConfigServiceException {
		return Arrays.asList(getWhitelistConfiguration(user).split("\\s+"));
	}

	public static String getWhitelistConfiguration(UserI user) throws ConfigServiceException {
		return Optional.ofNullable(getConfigValue(IP_WHITELIST_TOOL, IP_WHITELIST_PATH)).orElseGet(() -> {
			try {
				return createDefaultWhitelist(user).getContents();
			} catch (ConfigServiceException e) {
				log.error("User {} tried to create the default whitelist configuration but an error occurred", user.getUsername(), e);
				return null;
			}
		});
	}

	public static String getSiteConfigurationProperty(final String property) throws ConfigServiceException {
    	return getSiteConfigurationProperty(property, null);
	}

	public static String getSiteConfigurationProperty(final String property, final String defaultValue) throws ConfigServiceException {
		final SiteConfigPreferences preferences = getSiteConfigPreferences();
		final String value = preferences.getValue(property);
		return StringUtils.defaultIfBlank(value, defaultValue);
	}

	public static boolean getBoolSiteConfigurationProperty(final String property, final boolean defaultValue) {
		try {
			return BooleanUtils.toBoolean(getSiteConfigurationProperty(property, BooleanUtils.toStringTrueFalse(defaultValue)));
		} catch (ConfigServiceException e) {
			return defaultValue;
		}
	}

	public static int getIntSiteConfigurationProperty(final String property) {
		try {
			return NumberUtils.toInt(getSiteConfigurationProperty(property));
		} catch (ConfigServiceException e) {
			throw new RuntimeException("Ran into an error trying to retrieve the site configuration property \"" + property + "\"", e);
		}
	}

	public static int getIntSiteConfigurationProperty(final String property, final int defaultValue) {
		try {
			return NumberUtils.toInt(getSiteConfigurationProperty(property), defaultValue);
		} catch (RuntimeException | ConfigServiceException e) {
			return defaultValue;
		}
	}

	public static String safeSiteConfigProperty(final String property, final String defaultValue) {
		try {
			return getSiteConfigurationProperty(property, defaultValue);
		} catch (Throwable e) {
			return defaultValue;
		}
	}

	public static String getPreferenceValue(final String toolId, final String preference) {
		return getPreferenceService().getPreferenceValue(toolId, preference);
	}

	public static boolean getBooleanPreferenceValue(final String toolId, final String preference, final boolean defaultValue) {
		return getBooleanValue(getPreferenceValue(toolId, preference), defaultValue);
	}

	public static boolean verificationOn() {
		return getBoolSiteConfigurationProperty("emailVerification",false);
	}

	public static boolean isAuthenticated() {
		final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		return authentication != null && SecurityContextHolder.getContext().getAuthentication().isAuthenticated();
	}

	public static UserI getUserDetails() {
		final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		final boolean isAnonymous = authentication == null || authentication instanceof AnonymousAuthenticationToken;

		final Object principal;
		try {
			if (isAnonymous) {
				log.debug("Attempted to retrieve user object, but found {}. Returning guest user.", authentication == null ? "no stored authentication object" : "an anonymous auth token");
				return Users.getGuest();
			}

			principal = authentication.getPrincipal();

			try {
                if (principal == null) {
					log.debug("Attempted to retrieve user object and found an authentication object of type {}, but it had no associated principal", authentication.getClass());
                    return null;
                }

                if (principal instanceof UserI userI) {
					log.debug("Found authenticated user object for user {}", userI.getLogin());
                    return userI;
                }

                if (principal instanceof String string) {
                    if (StringUtils.isBlank(string)) {
						log.debug("Found principal object of type String but it was empty.");
                        return null;
                    }
                    final UserI user = Users.getUser(string);
					log.debug("Found principal object of type String and successfully retrieved the user: {}", principal);
                    return user;
                }
            } catch (UserInitException e) {
                throw new NrgServiceRuntimeException(NrgServiceError.Unknown, "An error occurred trying to retrieve the user with login: " + principal, e);
            } catch (UserNotFoundException e) {
				log.debug("Found principal object of type String with value \"{}\", but couldn't find the corresponding user object.", principal);
                return null;
            }
		} catch (UserNotFoundException e) {
			throw new NrgServiceRuntimeException(NrgServiceError.Unknown, "Something super weird happened: I can't find the guest user!", e);
		} catch (UserInitException e) {
			throw new NrgServiceRuntimeException(NrgServiceError.Unknown, "An error occurred trying to retrieve the guest user", e);
		}

		log.warn("This is weird. Found principal object of type {}. I don't really know what to do with this. Its value was: {}", principal.getClass(), principal);
		return null;
	}

	public static Authentication setGuestUserDetails() throws UserNotFoundException, UserInitException {
		return new AnonymousAuthenticationToken(Users.ANONYMOUS_AUTH_PROVIDER_KEY, Users.getGuest(), AUTHORITIES_ANONYMOUS);
	}

	public static Authentication setUserDetails(UserI user) throws UserNotFoundException, UserInitException {
		if (user.isGuest()) {
			return setGuestUserDetails();
		}

		final Authentication authentication = new UsernamePasswordAuthenticationToken(user, null, new ArrayList<>(Roles.isSiteAdmin(user) ? AUTHORITIES_ADMIN : AUTHORITIES_USER));
		SecurityContextHolder.getContext().setAuthentication(authentication);
		return authentication;
	}

	public static void setNewUserDetails(final UserI user, final RunData data, final Context context) {
		try {
			XDAT.setUserDetails(user);
			Users.recordUserLogin(user, data.getRequest());
			AccessLogger.LogActionAccess(data, "Valid Login:" + user.getUsername());
		} catch (Exception exception) {
            log.error("Error performing su operation to user {}", user.getUsername(), exception);
		}
		try {
            new XDATLoginUser().doRedirect(data, context, user);
		} catch (Exception exception) {
			log.error("Error performing su redirect for user {}", user.getUsername(), exception);
		}
	}

	public static String getSiteId() {
        try {
            return getSiteConfigurationProperty("siteId", "XNAT");
        } catch (ConfigServiceException e) {
            log.error("An error occurred trying to retrieve the site ID setting, using the default", e);
            return "XNAT";
        }
    }

	public static String getSiteUrl() {
        try {
            return getSiteConfigurationProperty("siteUrl");
        } catch (ConfigServiceException e) {
            log.error("An error occurred trying to retrieve the site URL setting, returning null", e);
            return null;
        }
    }

	public static String getSiteLogoPath() {
        try {
            return getSiteConfigurationProperty("siteLogoPath", "");
        } catch (ConfigServiceException e) {
            log.error("An error occurred trying to retrieve the site logo path setting, using the default", e);
            return "/images/logo.png";
        }
    }

	public static void RefreshDisplay()
	{
		DisplayManager.clean();
		DisplayManager.GetInstance();
	}

	/**
	 * Initializes XDAT from the specified location. This calls the {@link #init(String, boolean, boolean)} version of
	 * this method, passing <b>true</b> for the <b>allowDBAccess</b> parameter and <b>false</b> for the
	 * <b>overrideConfigFilesLocation</b> parameter.
	 *
	 * @param location                    The location to search for XDAT configuration files.
	 *
	 * @throws Exception When an error occurs initializing XDAT.
	 */
	public static void init(String location) throws Exception
	{
		XDAT.init(location, true, false);
	}

	/**
	 * Initializes XDAT from the specified location. This calls the {@link #init(String, boolean, boolean)} version of
	 * this method, passing <b>false</b> for the <b>overrideConfigFilesLocation</b> parameter.
	 *
	 * @param location                    The location to search for XDAT configuration files.
	 * @param allowDBAccess               Indicates whether XDAT should try to check for cached configurations in the
	 *                                    database.
	 *
	 * @throws Exception When an error occurs initializing XDAT.
	 */
	public static void init(String location,boolean allowDBAccess) throws Exception {
		init(location, allowDBAccess, false);
	}

	/**
	 * Initializes XDAT from the specified location.
	 *
	 * @param location                    The location to search for XDAT configuration files.
	 * @param allowDBAccess               Indicates whether XDAT should try to check for cached configurations in the
	 *                                    database.
	 * @param overrideConfigFilesLocation Indicates whether XDAT should use the cached configuration file location if
	 *                                    available.
	 *
	 * @throws Exception When an error occurs initializing XDAT.
	 */
	public static void init(String location, boolean allowDBAccess, boolean overrideConfigFilesLocation) throws Exception {
		DisplayManager.clean();
        if (StringUtils.isBlank(_configFilesLocation)) {
            _configFilesLocation = FileUtils.AppendSlash(location);
        }

		final String exact = overrideConfigFilesLocation ? FileUtils.AppendSlash(location) : _configFilesLocation;
        assert exact != null;
		XFT.init(exact);

		if (allowDBAccess && hasUsers()) {
			try {
				for (final ElementSecurity security : ElementSecurity.GetQuarantinedElements()) {
					try {
						final GenericWrapperElement element = GenericWrapperElement.GetElement(security.getElementName());
						if (element != null) {
							element.setQuarantineSetting(security.getBooleanProperty(ViewManager.QUARANTINE, false));
						} else {
							throw new ElementNotFoundException(security.getElementName());
						}
					} catch (ElementNotFoundException e) {
						log.error(ELEMENT_NOT_FOUND_MESSAGE, e.ELEMENT, e);
					}
				}

				for (final ElementSecurity security : ElementSecurity.GetPreLoadElements()) {
					try {
						final GenericWrapperElement element = GenericWrapperElement.GetElement(security.getElementName());
						if (element != null) {
							element.setPreLoad(security.getBooleanProperty("pre_load", false));
						} else {
							throw new ElementNotFoundException(security.getElementName());
						}
					} catch (ElementNotFoundException e) {
						log.error(ELEMENT_NOT_FOUND_MESSAGE, e.ELEMENT, e);
					}
				}
			} catch (Exception e) {
				log.error("An error occurred while initializing XDAT", e);
			}
		}

		log.info("Initializing Display Manager");
		DisplayManager.GetInstance(location);
	}

	public static void GenerateUpdateSQL(String file) throws Exception
	{
        StringBuilder buffer = new StringBuilder();
	    buffer.append("-- Generated SQL File for updating an existing XNAT database.\n");
	    buffer.append("-- This script is created by the update XNAT feature, which reviews an existing database and only specifies create statements for missing TABLES and COLUMNS.  It will also drop and recreate any necessary functions or views.\n");
	    buffer.append("-- If you are running from pgAdmin, remove the following line to stop on errors (pgAdmin does not recognize the statement)\n");
	    buffer.append("\\set ON_ERROR_STOP on;\n");
	    buffer.append("\n-- start transaction (if an error occurs, the database will be rolled back to its state before this file was executed)\n");
	    buffer.append("BEGIN;\n");

	    for (Object item : SQLUpdateGenerator.GetSQLCreate())
	    {
	        buffer.append(item).append("\n--BR\n");
	    }
	    for (Object item : GenericWrapperUtils.GetExtensionTables())
	    {
	        buffer.append(item).append("\n--BR\n");
	    }
	    for (Object item : GenericWrapperUtils.GetFunctionSQL())
	    {
	        buffer.append(item).append("\n--BR\n");
	    }
		buffer.append("\n\n-- REMOVE OLD VIEWS FOR DISPLAY DOCS\n\n");

		buffer.append("SELECT removeViews();\n--BR\n");

		buffer.append("\n\n-- ADDED VIEWS FOR DISPLAY DOCS\n\n");
	    for (Object item : DisplayManager.GetCreateViewsSQL())
	    {
	        buffer.append(item).append("\n--BR\n");
	    }
	    buffer.append("\n-- commit transaction\n");
	    buffer.append("COMMIT;");

		writeToFile(buffer, file);
		log.info("SQL update file created: {}", file);
	}

	public static void GenerateCreateSQL(String file) throws Exception
	{
        StringBuilder buffer = new StringBuilder();
	    buffer.append("-- Generated SQL File for creating an XNAT database from scratch.\n");
	    buffer.append("-- If you are running from pgAdmin, remove the following line to stop on errors (pgAdmin does not recognize the statement)\n");
	    buffer.append("\\set ON_ERROR_STOP on;\n");
	    buffer.append("\n-- start transaction (if an error occurs, the database will be rolled back to its state before this file was executed)\n");
	    buffer.append("BEGIN;\n");

	    for (Object item : SQLCreateGenerator.GetSQLCreate(true))
	    {
	        buffer.append(item).append("\n--BR\n");
	    }
		buffer.append("\n\n-- ADDED VIEWS FOR DISPLAY DOCS\n\n");
	    for (Object item : DisplayManager.GetCreateViewsSQL())
	    {
	        buffer.append(item).append("\n--BR\n");
	    }
	    buffer.append("\n-- commit transaction\n");
	    buffer.append("COMMIT;");

		writeToFile(buffer, file);
		ViewManager.OutputFieldNames();
		log.info("SQL create file created: {}", file);
	}

	@SuppressWarnings("unused")
	public static List<String> GenerateCreateSQL() throws Exception
	{
        List<String> sql= new ArrayList<>();

        sql.addAll(SQLCreateGenerator.GetSQLCreate(true));

        sql.addAll(DisplayManager.GetCreateViewsSQL());

        return sql;
	}

	/**
     * Returns an instance of the Spring application context service. This provides a wrapper around the Spring
     * application context to allow non-Spring components in XNAT to access the context.
     * @return An instance of the {@link ContextService Spring application context service}.
	 */
	public static ContextService getContextService() {
		if (_contextService == null) {
		    _contextService = ContextService.getInstance();
		}
    	return _contextService;
	}

	/**
	 * Returns an instance of the cache manager.
	 * @return An instance of the {@link CacheManager} service.
	 */
	public static CacheManager getCacheManager() {
	    if (_cacheManager == null) {
	        _cacheManager = getContextService().getBean(CacheManager.class);
	    }
	    return _cacheManager;
	}

	/**
	 * Returns an instance of the currently supported mail service.
	 * @return An instance of the {@link MailService} service.
	 */
	public static MailService getMailService() {
	    if (_mailService == null) {
	        _mailService = getContextService().getBean(MailService.class);
	    }
	    return _mailService;
	}

	/**
	 * Returns an instance of the currently supported theme service.
	 * @return An instance of the {@link ThemeService}.
	 */
	public static ThemeService getThemeService() {
		if (_themeService == null) {
			_themeService = getContextService().getBean(ThemeService.class);
		}
		return _themeService;
	}

	/**
	 * Returns an instance of the currently supported {@link NotificationService notification service}.
	 * @return An instance of the {@link NotificationService notification service}.
	 */
	public static NotificationService getNotificationService() {
	    if (_notificationService == null) {
	        _notificationService = getContextService().getBean(NotificationService.class);
	    }
	    return _notificationService;
	}

	public static void triggerEvent(final EventI event) {
		getEventService().triggerEvent(event);
	}

	public static void triggerEvent(final String description, final EventI event, final boolean notifyClassListeners) {
		getEventService().triggerEvent(description, event, notifyClassListeners);
	}

	public static void triggerEvent(final String description, final EventI event) {
		getEventService().triggerEvent(description, event);
	}

	public static void triggerEvent(final EventI event, final Object replyTo) {
		getEventService().triggerEvent(event, replyTo);
	}

	public static void triggerXftItemEvent(final String xsiType, final String id, final String action) {
		getEventService().triggerXftItemEvent(xsiType, id, action);
	}

	public static void triggerXftItemEvent(final XFTItem item, final String action) {
		getEventService().triggerXftItemEvent(item, action);
	}

	public static void triggerXftItemEvent(final BaseElement baseElement, final String action) {
		getEventService().triggerXftItemEvent(baseElement, action);
	}

	public static void triggerXftItemEvent(final BaseElement[] baseElements, final String action) {
		getEventService().triggerXftItemEvent(baseElements, action);
	}

	public static void triggerXftItemEvent(final String xsiType, final String id, final String action, final Map<String, ?> properties) {
		getEventService().triggerXftItemEvent(xsiType, id, action, properties);
	}

	public static void triggerUserIEvent(final String username, final String action, final Map<String, ?> properties) {
		getEventService().triggerUserIEvent(username, action, properties);
	}

	public static void triggerXftItemEvent(final XFTItem item, final String action, final Map<String, ?> properties) {
		getEventService().triggerXftItemEvent(item, action, properties);
	}

	public static void triggerXftItemEvent(final BaseElement baseElement, final String action, final Map<String, ?> properties) {
		getEventService().triggerXftItemEvent(baseElement, action, properties);
	}

	public static void addScreenTemplatesFolder(final String path, final File screenTemplatesFolder) {
        _screenTemplatesFolders.put(path, screenTemplatesFolder);
    }

    public static List<File> getScreenTemplateFolders(){
    	return new ArrayList<>(_screenTemplatesFolders.values());
    }

    public static File getScreenTemplateFolder(final String folder) {
    	return _screenTemplatesFolders.get(folder);
    }

    /**
     * Returns the folder containing screen templates. These are installed by custom data types, modules, and other
     * customizations that extend or override the default application behavior.
     * @return The full path to the screen templates folder.
     */
    public static String getScreenTemplatesFolder() {
        return _screenTemplatesFolder.getAbsolutePath();
    }

    public static void setScreenTemplatesFolder(String screenTemplatesFolder) {
        _screenTemplatesFolder = new File(screenTemplatesFolder);
    }

    public static File getScreenTemplatesSubfolder(final String subfolder) {
        if (StringUtils.isBlank(subfolder)) {
            return new File(getScreenTemplatesFolder());
        }

        File current = new File(getScreenTemplatesFolder(), "");

        final String[] subfolders = subfolder.split("/");
        for (final String folder : subfolders) {
            current = new File(current, folder);
            if (!current.exists()) {
                // This is actually OK, it just means there are no overrides, so return null.
                return null;
            }
            if (!current.isDirectory()) {
                log.error("The path indicated by {} isn't a folder.", current.getAbsolutePath(), new NrgRuntimeException());
                return null;
            }
        }

        return current;
    }

	/**
	 * Returns an instance of the currently supported configuration service.
	 * @return An instance of the {@link ConfigService} service.
	 */
	public static ConfigService getConfigService() {
	    if (_configurationService == null) {
	    	_configurationService = getContextService().getBean(ConfigService.class);
	    }
	    return _configurationService;
	}

	/**
	 * Returns an instance of the serializer service.
	 * @return An instance of the {@link SerializerService} service.
	 */
	public static SerializerService getSerializerService() {
		if (_serializerService == null) {
			final SerializerService service = getContextService().getBean(SerializerService.class);
			if (service != null) {
				_serializerService = service;
			} else {
				final Map<String, String> appInfo = System.getenv().entrySet().stream().filter(entry -> StringUtils.startsWithAny(entry.getKey(), STANDALONE_APP_KEYS)).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
				// We're running an application of some sort, not in a web application, so we need to
				// strap on the serializer service by hand.
				if (!appInfo.isEmpty()) {
					log.info("Found environment variables that indicate this is running in a stand-alone application:");
					for (final String key : appInfo.keySet()) {
						log.info(" * \"{}\": {}", key, appInfo.get(key));
					}
					log.info("Because this is a stand-alone application, I will instantiate SerializerService on its own.");
				} else {
					log.warn("The serializer service was null, which usually happens only in a non-XNAT application context, but I didn't find anything in the environment to indicate the non-XNAT context: {}", System.getenv());
				}
				final SerializerConfig config = new SerializerConfig();
				try {
					_serializerService = new SerializerService(config.objectMapperBuilder(), config.documentBuilderFactory(), config.saxParserFactory(), config.transformerFactory(), config.saxTransformerFactory());
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			}
		}
		return _serializerService;
	}

	public static DataTypeAwareEventService getEventService() {
		if (_eventService == null) {
			_eventService = XDAT.getContextService().getBean(DataTypeAwareEventService.class);
		}
		return _eventService;
	}

	public static Properties getSiteConfiguration() {
		final SiteConfigPreferences preferences = getSiteConfigPreferences();
		if (preferences == null) {
			throw new NrgServiceRuntimeException(NrgServiceError.Uninitialized, "The site configuration preferences aren't available for some reason.");
		}
		return preferences.asProperties();
    }

    /**
	 * Returns an instance of the site configuration preferences bean.
	 * @return An instance of the {@link DataSource} bean.
	 */
	public static DataSource getDataSource() {
	    if (_dataSource == null) {
	    	_dataSource = getContextService().getBean(DataSource.class);
	    }
	    return _dataSource;
	}

	/**
	 * Returns an instance of the shared NamedParameterJdbcTemplate bean.
	 *
	 * @return An instance of the {@link NamedParameterJdbcTemplate} bean.
	 */
	public static NamedParameterJdbcTemplate getNamedParameterJdbcTemplate() {
		if (_namedParameterJdbcTemplate == null) {
			_namedParameterJdbcTemplate = getContextService().getBean(NamedParameterJdbcTemplate.class);
		}
		return _namedParameterJdbcTemplate;
	}

	/**
	 * Returns an instance of the shared JdbcTemplate bean.
	 *
	 * @return An instance of the {@link NamedParameterJdbcTemplate} bean.
	 */
	public static JdbcTemplate getJdbcTemplate() {
		if (_jdbcTemplate == null) {
			_jdbcTemplate = getContextService().getBean(JdbcTemplate.class);
		}
		return _jdbcTemplate;
	}

	/**
	 * Returns an instance of the site configuration preferences bean.
	 * @return An instance of the {@link SiteConfigPreferences} bean.
	 */
	public static SiteConfigPreferences getSiteConfigPreferences() {
	    if (_siteConfigPreferences == null) {
	    	_siteConfigPreferences = getContextService().getBean(SiteConfigPreferences.class);
	    }
	    return _siteConfigPreferences;
	}

	/**
	 * Returns an instance of the preference service.
	 * @return An instance of the {@link NrgPreferenceService}.
	 */
	public static NrgPreferenceService getPreferenceService() {
	    if (_preferenceService == null) {
	    	_preferenceService = getContextService().getBean(NrgPreferenceService.class);
	    }
	    return _preferenceService;
	}

	/**
	 * Returns an instance of the notifications preferences bean.
	 * @return An instance of the {@link NotificationsPreferences} bean.
	 */
	public static NotificationsPreferences getNotificationsPreferences() {
		if (_notificationsPreferences == null) {
			_notificationsPreferences = getContextService().getBean(NotificationsPreferences.class);
		}
		return _notificationsPreferences;
	}

	public static XdatUserAuthService getXdatUserAuthService() {
		if (_xdatUserAuthService == null) {
			_xdatUserAuthService = getContextService().getBean(XdatUserAuthService.class);
		}
		return _xdatUserAuthService;
	}

    /**
     * This verifies that a notification and subscriber exists for the indicated site-wide event. If the notification or
     * subscriber does <i>not</i> exist, one is created using the primary administrative user. Each existing subscriber's
     * stored email is first brought up to date with its account or the site admin email, so this can write to the database.
     * @param event    The site-wide event to be verified.
     */
    public static void verifyNotificationType(final NotificationType event) {
		final String  adminEmail = getSiteConfigPreferences().getAdminEmail();
		final Channel channel    = getHtmlMailChannel();

        final Definition definition = getOrCreateDefinition(event);

		if (!getCurrentSubscriptions(definition).isEmpty()) {
			// There are subscribers, and their emails are current. Our work here is done.
			return;
		}

		// If we made it this far, there are no subscribers to the indicated site-wide event, so create a subscriber and
        // set it to the system administrator.
		final Subscriber subscriber = getOrCreateSubscriber(adminEmail);
        assert subscriber != null : "Unable to create or retrieve subscriber for the admin user";

        // We have an event and subscriber, let's bring them together.
        getNotificationService().subscribe(subscriber, SubscriberType.User, definition, channel);
    }

	private static Definition getOrCreateDefinition(final NotificationType event) {
		final Category category = getOrCreateCategory(event);

		final List<Definition> definitions = getNotificationService().getDefinitionService().getDefinitionsForCategory(category);
		if (definitions != null && !definitions.isEmpty()) {
			return definitions.getFirst();
		}

		final Definition definition = getNotificationService().getDefinitionService().newEntity();
		definition.setCategory(category);
		getNotificationService().getDefinitionService().create(definition);
		return definition;
	}

	private static Category getOrCreateCategory(final NotificationType event) {
		final Category found = getNotificationService().getCategoryService().getCategoryByScopeAndEvent(CategoryScope.Site, event.toString());
		if (found != null) {
			return found;
		}
		final Category category = getNotificationService().getCategoryService().newEntity();
		category.setScope(CategoryScope.Site);
		category.setEvent(event.toString());
		getNotificationService().getCategoryService().create(category);
		return category;
	}

	private static Subscriber getOrCreateSubscriber(final String adminEmail) {
		final Subscriber subscriber = getNotificationService().getSubscriberService().getSubscriberByName(ADMIN_USERNAME_FOR_SUBSCRIPTION);
		if (subscriber != null) {
			updateSubscriberEmail(subscriber, adminEmail);
			return subscriber;
		}
		try {
			return getNotificationService().getSubscriberService().createSubscriber(ADMIN_USERNAME_FOR_SUBSCRIPTION, adminEmail);
		} catch (DuplicateSubscriberException exception) {
			// This shouldn't happen, since we just checked for the subscriber's existence.
			return null;
		}
	}

	/**
	 * Gets the subscriptions to a site-wide event, first bringing each subscriber's email up to date. Mail goes to the
	 * email stored on the subscriber, which is copied from its source only when the subscriber is created, so without
	 * this a user who changes their email keeps getting notifications at the old one.
	 *
	 * @param definition The definition for the site-wide event.
	 *
	 * @return The subscriptions to the event, or an empty list if there are none.
	 */
	private static List<Subscription> getCurrentSubscriptions(final Definition definition) {
		final List<Subscription> subscriptions = getNotificationService().getSubscriptionService().getSubscriptionsForDefinition(definition);
		if (subscriptions == null) {
			return Collections.emptyList();
		}
		for (final Subscription subscription : subscriptions) {
			final Subscriber subscriber = subscription.getSubscriber();
			if (subscriber != null) {
				updateSubscriberEmail(subscriber, getCurrentEmail(subscriber, subscription.getSubscriberType()));
			}
		}
		return subscriptions;
	}

	/**
	 * Gets the email a subscriber should have now: the site admin email for the default admin subscriber, or the
	 * account's email for a user subscriber.
	 *
	 * @param subscriber The subscriber.
	 * @param type       The subscription's subscriber type.
	 *
	 * @return The current email, or null if there's nothing to compare with, such as a non-user address or a deleted account.
	 */
	private static String getCurrentEmail(final Subscriber subscriber, final SubscriberType type) {
		if (StringUtils.equals(ADMIN_USERNAME_FOR_SUBSCRIPTION, subscriber.getName())) {
			return getSiteConfigPreferences().getAdminEmail();
		}
		if (type != SubscriberType.User) {
			return null;
		}
		try {
			return Users.getUser(subscriber.getName()).getEmail();
		} catch (UserNotFoundException e) {
			log.debug("Notification subscriber {} has no matching account, so its email is left as is", subscriber.getName());
			return null;
		} catch (UserInitException e) {
			log.warn("Couldn't load the account for notification subscriber {}, so its email is left as is", subscriber.getName(), e);
			return null;
		}
	}

	/**
	 * Sets the subscriber's email if it differs from the given one. A blank email is ignored. If the update fails, it's
	 * logged and the notification is still sent, to the stored email.
	 *
	 * @param subscriber The subscriber to update.
	 * @param email      The email the subscriber should have.
	 */
	private static void updateSubscriberEmail(final Subscriber subscriber, final String email) {
		if (StringUtils.isBlank(email) || StringUtils.equals(subscriber.getEmails(), email)) {
			return;
		}
		log.info("Updating the email of notification subscriber {} to match its account or the site admin email", subscriber.getName());
		final String previous = subscriber.getEmails();
		subscriber.setEmails(email);
		try {
			getNotificationService().getSubscriberService().update(subscriber);
		} catch (RuntimeException e) {
			// Put the stored email back, so the subscriber lists and the admin copy check see the address mail goes to.
			subscriber.setEmails(previous);
			log.warn("Couldn't update the email of notification subscriber {}", subscriber.getName(), e);
		}
	}

	/**
	 * This returns a string containing a comma-separated list of all the email addresses subscribing to the given event.
	 * @param event    The site-wide event to find subscribers for.
	 */
	public static String getSubscriberEmailsListAsString(NotificationType event) {
		return StringUtils.join(getSubscriberEmails(event), ", ");
	}

	/**
	 * This returns the email addresses of all subscribers to the given event. Each subscriber's stored email is first
	 * brought up to date with its account or the site admin email, so this can write to the database.
	 * @param event    The site-wide event to find subscribers for.
	 */
	public static Set<String> getSubscriberEmails(NotificationType event) {
		// Creates the htmlMail channel if it doesn't exist yet.
		getHtmlMailChannel();

		final Definition definition = getOrCreateDefinition(event);

		final Set<String> emails = new HashSet<>();
		for (final Subscription subscription : getCurrentSubscriptions(definition)) {
			if (subscription.getSubscriber() != null) {
				emails.addAll(subscription.getSubscriber().getEmailList());
			}
		}

		return emails;
	}

	/**
	 * This replaces the old list of subscribers to this event with the supplies list of emails.
	 * @param newSubscriberEmails  	A String containing a comma-separated list of all the email addresses to be subscribed to the event.
     * @param event    				The site-wide event to replace subscribers for.
	 */
	public static void replaceSubscriberList(String newSubscriberEmails, NotificationType event, boolean allowNonUserSubscribers) {
		final Channel channel = getHtmlMailChannel();
		boolean created = false;

		Category category = getNotificationService().getCategoryService().getCategoryByScopeAndEvent(CategoryScope.Site, event.toString());
		if (category == null) {
			category = getNotificationService().getCategoryService().newEntity();
			category.setScope(CategoryScope.Site);
			category.setEvent(event.toString());
			getNotificationService().getCategoryService().create(category);
			created = true;
		}

		Definition definition;
		List<Definition> definitions = getNotificationService().getDefinitionService().getDefinitionsForCategory(category);
		if (CollectionUtils.isEmpty(definitions)) {
			definition = getNotificationService().getDefinitionService().newEntity();
			definition.setCategory(category);
			getNotificationService().getDefinitionService().create(definition);
			created = true;
		} else {
			definition = definitions.getFirst();
		}

		// If we created either the category or the definition, obviously there aren't any current subscribers, so we
		// don't even bother to check. If we *didn't* create the category or the definition, there may be subscribers,
		// so let's check that.
		if (!created) {
			List<Subscription> subscriptions = getNotificationService().getSubscriptionService().getSubscriptionsForDefinition(definition);
			if (!CollectionUtils.isEmpty(subscriptions)) {
				for(Subscription sub : subscriptions) {
					getNotificationService().getSubscriptionService().delete(sub);
				}
			}
		}

		// If we made it this far, there are no subscribers to the indicated site-wide event, so create the requested subscribers
		final List<String> newSubscriberEmailList = StringUtils.isBlank(newSubscriberEmails) ? new ArrayList<>() : Arrays.asList(newSubscriberEmails.split("\\s*,\\s*"));
		for(String newSubscriberEmailString : newSubscriberEmailList){
			// The guest account is created with the site admin email. When another account has the same address, leave
			// guest out, so the address gets one copy of each notification instead of two.
			final List<? extends UserI> found = Users.getUsersByEmail(newSubscriberEmailString);
			final List<UserI> users = found == null ? new ArrayList<>() : new ArrayList<>(found);
			if (users.stream().anyMatch(user -> !user.isGuest())) {
				users.removeIf(UserI::isGuest);
			}
			if(!users.isEmpty()){
				for(UserI user : users){
					Subscriber subscriber = getNotificationService().getSubscriberService().getSubscriberByName(user.getUsername());
					if (subscriber == null) {
						try {
							subscriber = getNotificationService().getSubscriberService().createSubscriber(user.getUsername(), user.getEmail());
						} catch (DuplicateSubscriberException exception) {
							// This shouldn't happen, since we just checked for the subscriber's existence.
						}
					} else {
						// The subscriber may have been created before the user's last email change.
						updateSubscriberEmail(subscriber, user.getEmail());
					}
					assert subscriber != null : "Unable to create or retrieve subscriber for user "+user.getUsername();

					// We have an event and subscriber, let's bring them together.
					getNotificationService().subscribe(subscriber, SubscriberType.User, definition, channel);
				}
			}
			else if(allowNonUserSubscribers){
				Subscriber subscriber = getNotificationService().getSubscriberService().getSubscriberByName(newSubscriberEmailString);
				if (subscriber == null) {
					try {
						subscriber = getNotificationService().getSubscriberService().createSubscriber(newSubscriberEmailString, newSubscriberEmailString);
					} catch (DuplicateSubscriberException exception) {
						// This shouldn't happen, since we just checked for the subscriber's existence.
					}
				}
				assert subscriber != null : "Unable to create or retrieve subscriber for email "+newSubscriberEmailString;

				// We have an event and subscriber, let's bring them together.
				getNotificationService().subscribe(subscriber, SubscriberType.NonUser, definition, channel);

			}
		}
	}

	/**
     * Retrieves the HTML mail channel to be used for default subscription configuration.
     * @return The HTML mail channel definition.
     */
    public static Channel getHtmlMailChannel() {
        Channel channel = getNotificationService().getChannelService().getChannel("htmlMail");
        if (channel == null) {
            channel = getNotificationService().getChannelService().newEntity();
            channel.setName("htmlMail");
            channel.setFormat("text/html");
            getNotificationService().getChannelService().create(channel);
        }
        return channel;
    }

	public static void loginUser(final RunData data, final UserI user, final boolean forcePasswordChange) throws Exception {
		final PopulateItem populator = PopulateItem.Populate(data, XFT.PREFIX + ":user", true);
		final ItemI        found     = populator.getItem();

		data.getSession().setAttribute("forcePasswordChange", forcePasswordChange);

		loginUser(user, data.getRequest(), data.getParameters().getString("xdat:user.primary_password"));
	}

	public static void loginUser(final UserI user, final HttpServletRequest request) throws Exception {
		loginUser(user, request, "");
	}

	public static void loginUser(final UserI user, final HttpServletRequest request, final String password) throws Exception {
		UserHelper.setUserHelper(request, user);
		Users.recordUserLogin(user, request);
		final Authentication authentication = new UsernamePasswordAuthenticationToken(user, password, getGrantedAuthorities(user));
		if (!user.isGuest()) {
			SecurityContextHolder.getContext().setAuthentication(authentication);
		}
	}

	public static void sendJmsRequest(final Object request) {
        sendJmsRequest(XDAT.getContextService().getBean(JmsTemplate.class), request);
	}

    public static void sendJmsRequest(final JmsTemplate jmsTemplate, final Object request) {
		sendJmsRequest(jmsTemplate, StringUtils.uncapitalize(ClassUtils.getUserClass(request).getSimpleName()), request);
	}

    public static void sendJmsRequest(final JmsTemplate jmsTemplate, final String queueName, final Object request) {
        final Destination destination = XDAT.getContextService().getBeanSafely(queueName, Destination.class, () -> XDAT.getContextService().getBeanSafely(DEFAULT_REQUEST_QUEUE, Destination.class));
        jmsTemplate.convertAndSend(destination, request, processor -> {
            processor.setStringProperty("taskId", StringUtils.equals(((ActiveMQQueue) destination).getQueueName(), DEFAULT_REQUEST_QUEUE) ? "defaultRequest" : queueName);
            return processor;
        });
    }

	private static boolean hasUsers() {
		try {
			return (new DatabaseHelper(XDAT.getContextService().getBean(DataSource.class))).tableExists("xdat_user");
		} catch (Throwable e) {
			// xdat_user table doesn't exist
			return false;
		}
	}

	private static synchronized Configuration createDefaultWhitelist(final UserI user) throws ConfigServiceException {
		final String username = user.getUsername();
		final String reason   = Roles.isSiteAdmin(user) ? "Site admin created default IP whitelist from localhost IP values." : "User hit site before default IP whitelist was constructed.";
		return XDAT.getConfigService().replaceConfig(username, reason, IP_WHITELIST_TOOL, IP_WHITELIST_PATH, String.join("\n", getLocalhostIPs()));
	}

	public static List<InetAddress> getInetAddresses() {
    	if (INET_ADDRESSES.isEmpty()) {
			synchronized (INET_ADDRESSES) {
				try {
					INET_ADDRESSES.addAll(Arrays.asList(InetAddress.getAllByName(InetAddress.getLocalHost().getHostName())));
				} catch (UnknownHostException exception) {
					log.error("Localhost is unknown host... Wha?", exception);
				}
			}
		}
    	return INET_ADDRESSES;
	}

    public static Set<String> getHostNames() {
		return getInetAddresses().stream().map(InetAddress::getCanonicalHostName).collect(Collectors.toSet());
    }

	public static Set<String> getLocalhostIPs() {
		return Stream.concat(LOCALHOST_IPS.stream(), getInetAddresses().stream().map(InetAddress::getHostAddress).map(address -> StringUtils.substringBefore(address, "%"))).collect(Collectors.toSet());
	}

	public static void logShortStackTrace(final String message, final int depth) {
		logShortStackTrace(log, message, null, depth);
	}

	@SuppressWarnings("SameParameterValue")
	public static void logShortStackTrace(final String message, final Map<String, ?> properties, final int depth) {
        logShortStackTrace(log, message, properties, depth);
    }

	public static void logShortStackTrace(final Logger logger, final String message, final Map<String, ?> properties, final int depth) {
        final StringBuilder buffer = new StringBuilder(message).append("\n");
        if (properties != null) {
            buffer.append("Properties: ").append(properties).append("\n");
        }
        buffer.append(formatShortStackTrace(Thread.currentThread().getStackTrace(), depth));
        log.error(buffer.toString());
	}

	public static String formatShortStackTrace(final StackTraceElement[] stackTrace, final int depth) {
		final AtomicInteger       start      = new AtomicInteger(0);
		for (final StackTraceElement element : stackTrace) {
			if (StringUtils.equalsAny(element.getMethodName(), "logShortStackTrace", "formatShortStackTrace")) {
				start.incrementAndGet();
				continue;
			}
			start.incrementAndGet();
			break;
		}
		final StringBuilder buffer = new StringBuilder();
		for (final StackTraceElement element : ArrayUtils.subarray(stackTrace, start.get(), start.getAndAdd(depth))) {
			buffer.append("    at ").append(element.getClassName()).append(".").append(element.getMethodName()).append("():").append(element.getLineNumber()).append("\n");
		}
		return buffer.toString();
	}

	public static String formatShortStackTrace(final StackTraceElement[] stackTrace, final String... regExes) {
		final List<Pattern> patterns = 		Arrays.stream(regExes).map(Pattern::compile).collect(Collectors.toList());
        return formatShortStackTrace(stackTrace, element -> {
			if (StringUtils.equalsAny(element.getMethodName(), "logShortStackTrace", "formatShortStackTrace")) {
				return false;
			}
			final String fullyQualifiedMethodName = element.getClassName() + "." + element.getMethodName() + "()";
			return patterns.stream().anyMatch(pattern -> pattern.matcher(fullyQualifiedMethodName).matches());
		});
    }

    /**
     * Convenience method that returns a formatted string containing only elements from classes under the
     * "org.nrg..." package structure.
     *
     * @param stackTrace The stack trace to filter and format.
     *
     * @return A string containing the formatted stack trace elements from classes under the "org.nrg..." package structure.
     */
    public static String formatNrgShortStackTrace(final StackTraceElement[] stackTrace) {
        return formatShortStackTrace(stackTrace, element -> StringUtils.startsWith(element.getClassName(), "org.nrg."));
    }

    /**
     * Returns a formatted string with the lines from the submitted stack trace. The predicate parameter is applied to determine
     * whether a particular stack trace line should be included or excluded from the output.
     *
     * @param stackTrace The stack trace to filter and format.
     * @param predicate  The predicate to be applied to each element to determine whether it should be included in the output.
     *
     * @return A string containing the formatted stack trace elements that met the predicate criteria.
     */
	public static String formatShortStackTrace(final StackTraceElement[] stackTrace, final Predicate<StackTraceElement> predicate) {
		return Arrays.stream(stackTrace).filter(predicate).map(element -> "    at " + element.getClassName() + "." + element.getMethodName() + "():" + element.getLineNumber()).collect(Collectors.joining("\n"));
	}

	private static void writeToFile(final StringBuilder buffer, final String file) throws IOException {
		try (final StringReader reader = new StringReader(buffer.toString());
			 final FileWriter writer = new FileWriter(file)) {
			IOUtils.copy(reader, writer);
		}
	}

    private static final List<String>      LOCALHOST_IPS  = Arrays.asList("127.0.0.1", "0:0:0:0:0:0:0:1");
    private static final List<InetAddress> INET_ADDRESSES = new ArrayList<>();
}
