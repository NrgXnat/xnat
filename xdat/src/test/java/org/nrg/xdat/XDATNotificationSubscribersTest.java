/*
 * core: org.nrg.xdat.XDATNotificationSubscribersTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat;

import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;
import org.nrg.mail.api.NotificationType;
import org.nrg.notify.api.CategoryScope;
import org.nrg.notify.api.SubscriberType;
import org.nrg.notify.entities.Category;
import org.nrg.notify.entities.Channel;
import org.nrg.notify.entities.Definition;
import org.nrg.notify.entities.Subscriber;
import org.nrg.notify.entities.Subscription;
import org.nrg.notify.services.CategoryService;
import org.nrg.notify.services.ChannelService;
import org.nrg.notify.services.DefinitionService;
import org.nrg.notify.services.NotificationService;
import org.nrg.notify.services.SubscriberService;
import org.nrg.notify.services.SubscriptionService;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.security.user.exceptions.UserNotFoundException;
import org.nrg.xft.security.UserI;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks that the site-wide notification lists send to each subscriber's current email (XNAT-8597).
 */
public class XDATNotificationSubscribersTest {
    private static final String OLD_EMAIL  = "old@example.org";
    private static final String NEW_EMAIL  = "new@example.org";
    private static final String SITE_ADMIN = "site-admin@example.org";

    private NotificationService   _notificationService;
    private SubscriberService     _subscriberService;
    private SubscriptionService   _subscriptionService;
    private SiteConfigPreferences _siteConfigPreferences;
    private Channel               _channel;
    private Definition            _definition;

    @Before
    public void setUp() {
        _notificationService   = mock(NotificationService.class);
        _subscriberService     = mock(SubscriberService.class);
        _subscriptionService   = mock(SubscriptionService.class);
        _siteConfigPreferences = mock(SiteConfigPreferences.class);
        _channel               = new Channel();
        _definition            = new Definition();

        final ChannelService    channelService    = mock(ChannelService.class);
        final CategoryService   categoryService   = mock(CategoryService.class);
        final DefinitionService definitionService = mock(DefinitionService.class);
        final Category          category          = new Category();

        when(_notificationService.getChannelService()).thenReturn(channelService);
        when(_notificationService.getCategoryService()).thenReturn(categoryService);
        when(_notificationService.getDefinitionService()).thenReturn(definitionService);
        when(_notificationService.getSubscriberService()).thenReturn(_subscriberService);
        when(_notificationService.getSubscriptionService()).thenReturn(_subscriptionService);
        when(channelService.getChannel("htmlMail")).thenReturn(_channel);
        when(categoryService.getCategoryByScopeAndEvent(CategoryScope.Site, NotificationType.NewUser.toString())).thenReturn(category);
        when(definitionService.getDefinitionsForCategory(category)).thenReturn(Collections.singletonList(_definition));
        when(_siteConfigPreferences.getAdminEmail()).thenReturn(SITE_ADMIN);
        when(_subscriptionService.getSubscriptionsForDefinition(_definition)).thenReturn(new ArrayList<>());
    }

    @Test
    public void savingAListUpdatesAUsersOutdatedEmail() {
        final Subscriber admin = subscriber("admin", OLD_EMAIL);
        when(_subscriberService.getSubscriberByName("admin")).thenReturn(admin);

        final List<UserI> matches = Collections.singletonList(user("admin", NEW_EMAIL, false));
        run(users -> {
            users.when(() -> Users.getUsersByEmail(NEW_EMAIL)).thenReturn(matches);
            XDAT.replaceSubscriberList(NEW_EMAIL, NotificationType.NewUser, false);
        });

        assertThat(admin.getEmails()).isEqualTo(NEW_EMAIL);
        verify(_subscriberService).update(admin);
        verify(_notificationService).subscribe(admin, SubscriberType.User, _definition, _channel);
    }

    @Test
    public void savingAListDoesNotSubscribeTheGuestAccount() {
        final Subscriber admin = subscriber("admin", NEW_EMAIL);
        when(_subscriberService.getSubscriberByName("admin")).thenReturn(admin);

        final List<UserI> matches = Arrays.asList(user("admin", NEW_EMAIL, false), user("guest", NEW_EMAIL, true));
        run(users -> {
            users.when(() -> Users.getUsersByEmail(NEW_EMAIL)).thenReturn(matches);
            XDAT.replaceSubscriberList(NEW_EMAIL, NotificationType.NewUser, false);
        });

        verify(_notificationService).subscribe(admin, SubscriberType.User, _definition, _channel);
        verify(_subscriberService, never()).getSubscriberByName("guest");
        verify(_subscriberService, never()).update(any());
    }

    @Test
    public void anAddressOnlyTheGuestAccountHasStillGetsSubscribed() {
        final Subscriber guest = subscriber("guest", NEW_EMAIL);
        when(_subscriberService.getSubscriberByName("guest")).thenReturn(guest);

        // Non-user subscribers are off, so leaving guest out here would drop the address.
        final List<UserI> matches = Collections.singletonList(user("guest", NEW_EMAIL, true));
        run(users -> {
            users.when(() -> Users.getUsersByEmail(NEW_EMAIL)).thenReturn(matches);
            XDAT.replaceSubscriberList(NEW_EMAIL, NotificationType.NewUser, false);
        });

        verify(_notificationService).subscribe(guest, SubscriberType.User, _definition, _channel);
    }

    @Test
    public void readingAListReturnsEachUsersCurrentEmail() {
        final Subscriber admin = subscriber("admin", OLD_EMAIL);
        subscribed(subscription(admin, SubscriberType.User));

        final UserI account = user("admin", NEW_EMAIL, false);
        run(users -> {
            users.when(() -> Users.getUser("admin")).thenReturn(account);
            assertThat(XDAT.getSubscriberEmails(NotificationType.NewUser)).containsExactly(NEW_EMAIL);
        });

        assertThat(admin.getEmails()).isEqualTo(NEW_EMAIL);
        verify(_subscriberService).update(admin);
    }

    @Test
    public void aCurrentEmailIsNotRewritten() {
        final Subscriber admin = subscriber("admin", NEW_EMAIL);
        subscribed(subscription(admin, SubscriberType.User));

        final UserI account = user("admin", NEW_EMAIL, false);
        run(users -> {
            users.when(() -> Users.getUser("admin")).thenReturn(account);
            assertThat(XDAT.getSubscriberEmails(NotificationType.NewUser)).containsExactly(NEW_EMAIL);
        });

        verify(_subscriberService, never()).update(any());
    }

    @Test
    public void nonUserAddressesAndDeletedAccountsKeepTheirEmail() {
        subscribed(subscription(subscriber("other@example.org", "other@example.org"), SubscriberType.NonUser),
                   subscription(subscriber("gone", OLD_EMAIL), SubscriberType.User));

        run(users -> {
            users.when(() -> Users.getUser("gone")).thenThrow(new UserNotFoundException("gone"));
            assertThat(XDAT.getSubscriberEmails(NotificationType.NewUser)).containsExactlyInAnyOrder("other@example.org", OLD_EMAIL);
            users.verify(() -> Users.getUser("other@example.org"), never());
        });

        verify(_subscriberService, never()).update(any());
    }

    @Test
    public void beforeSendingTheDefaultAdminSubscriberGetsTheSiteAdminEmail() {
        final Subscriber adminUser = subscriber(XDAT.ADMIN_USERNAME_FOR_SUBSCRIPTION, OLD_EMAIL);
        subscribed(subscription(adminUser, SubscriberType.User));

        run(users -> XDAT.verifyNotificationType(NotificationType.NewUser));

        assertThat(adminUser.getEmails()).isEqualTo(SITE_ADMIN);
        verify(_subscriberService).update(adminUser);
        verify(_notificationService, never()).subscribe(any(Subscriber.class), any(SubscriberType.class), any(Definition.class), any(Channel.class));
    }

    @Test
    public void anEmptyListGetsTheDefaultAdminSubscriberWithTheSiteAdminEmail() {
        final Subscriber adminUser = subscriber(XDAT.ADMIN_USERNAME_FOR_SUBSCRIPTION, OLD_EMAIL);
        when(_subscriberService.getSubscriberByName(XDAT.ADMIN_USERNAME_FOR_SUBSCRIPTION)).thenReturn(adminUser);

        run(users -> XDAT.verifyNotificationType(NotificationType.NewUser));

        assertThat(adminUser.getEmails()).isEqualTo(SITE_ADMIN);
        verify(_subscriberService).update(adminUser);
        verify(_notificationService).subscribe(adminUser, SubscriberType.User, _definition, _channel);
    }

    @Test
    public void aFailedEmailUpdateDoesNotStopTheSend() {
        final Subscriber adminUser = subscriber(XDAT.ADMIN_USERNAME_FOR_SUBSCRIPTION, OLD_EMAIL);
        subscribed(subscription(adminUser, SubscriberType.User));
        doThrow(new IllegalStateException("database unavailable")).when(_subscriberService).update(adminUser);

        run(users -> XDAT.verifyNotificationType(NotificationType.NewUser));

        verify(_subscriberService).update(adminUser);
        assertThat(adminUser.getEmails()).isEqualTo(OLD_EMAIL);
    }

    /**
     * Runs the code with XDAT's notification service and site preferences replaced by this test's mocks, and with
     * {@link Users} mocked for the code to stub.
     */
    private void run(final Consumer<MockedStatic<Users>> code) {
        final Answer<Object> services = invocation -> switch (invocation.getMethod().getName()) {
            case "getNotificationService" -> _notificationService;
            case "getSiteConfigPreferences" -> _siteConfigPreferences;
            default -> invocation.callRealMethod();
        };
        try (final MockedStatic<XDAT> ignored = mockStatic(XDAT.class, services);
             final MockedStatic<Users> users = mockStatic(Users.class)) {
            users.when(() -> Users.getUsersByEmail(anyString())).thenReturn(Collections.emptyList());
            code.accept(users);
        }
    }

    private void subscribed(final Subscription... subscriptions) {
        when(_subscriptionService.getSubscriptionsForDefinition(_definition)).thenReturn(new ArrayList<>(Arrays.asList(subscriptions)));
    }

    private static Subscriber subscriber(final String name, final String emails) {
        final Subscriber subscriber = new Subscriber();
        subscriber.setName(name);
        subscriber.setEmails(emails);
        return subscriber;
    }

    private static Subscription subscription(final Subscriber subscriber, final SubscriberType type) {
        final Subscription subscription = new Subscription();
        subscription.setSubscriber(subscriber);
        subscription.setSubscriberType(type);
        return subscription;
    }

    private static UserI user(final String username, final String email, final boolean guest) {
        final UserI user = mock(UserI.class);
        when(user.getUsername()).thenReturn(username);
        when(user.getEmail()).thenReturn(email);
        when(user.isGuest()).thenReturn(guest);
        return user;
    }
}
