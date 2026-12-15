/*
 * web: org.nrg.xnat.eventservice.services.SubscriptionDeliveryLargeObjectTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.eventservice.services;

import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.nrg.xnat.eventservice.config.EventServiceTestConfig;
import org.nrg.xnat.eventservice.entities.SubscriptionEntity;
import org.nrg.xnat.eventservice.events.EventServiceEvent;
import org.nrg.xnat.eventservice.events.ScanEvent;
import org.nrg.xnat.eventservice.listeners.EventServiceListener;
import org.nrg.xnat.eventservice.model.EventFilterCreator;
import org.nrg.xnat.eventservice.model.Subscription;
import org.nrg.xnat.eventservice.model.SubscriptionCreator;
import org.nrg.xnat.eventservice.model.SubscriptionDelivery;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;
import org.testcontainers.DockerClientFactory;

import javax.sql.DataSource;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.nrg.xnat.eventservice.entities.TimedEventStatusEntity.Status.OBJECT_FILTER_MISMATCH_HALT;
import static org.nrg.xnat.eventservice.entities.TimedEventStatusEntity.Status.OBJECT_SERIALIZED;
import static org.nrg.xnat.eventservice.entities.TimedEventStatusEntity.Status.SUBSCRIPTION_TRIGGERED;

/**
 * Adding statuses to a subscription delivery, against the Testcontainers Postgres that {@link EventServiceTestConfig}
 * uses. A delivery's action inputs are a {@code @Lob}, which PostgreSQL stores as a large object, so an UPDATE that
 * writes the column creates a new large object and leaves the old one unreferenced. The test is deliberately not
 * transactional, so each service call is its own transaction, as when the Event Service processes an event: create()
 * saves the delivery and its first two statuses together, and each later status is saved on its own. Because its rows
 * are committed, the test closes the shared context when it's done, so later test classes don't see them.
 */
@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(classes = EventServiceTestConfig.class)
@DirtiesContext
public class SubscriptionDeliveryLargeObjectTest {
    @Autowired
    private SubscriptionDeliveryEntityService subscriptionDeliveryEntityService;
    @Autowired
    private EventSubscriptionEntityService    eventSubscriptionEntityService;
    @Autowired
    private DataSource                        dataSource;

    @BeforeClass
    public static void requireDocker() {
        assumeTrue("Docker is not available, skipping the delivery large-object test", DockerClientFactory.instance().isDockerAvailable());
    }

    @Test
    public void addingStatusesLeavesNoUnreferencedLargeObjects() throws Exception {
        final JdbcTemplate template = new JdbcTemplate(dataSource);
        final SubscriptionEntity subscription = eventSubscriptionEntityService.get(eventSubscriptionEntityService.save(Subscription.create(
                SubscriptionCreator.builder()
                                   .name("LargeObjectTestSubscription")
                                   .active(false)
                                   .actionKey("org.nrg.xnat.eventservice.actions.EventServiceLoggingAction:org.nrg.xnat.eventservice.actions.EventServiceLoggingAction")
                                   .eventFilter(EventFilterCreator.builder().eventType(ScanEvent.class.getName()).status("CREATED").build())
                                   .actAsEventUser(false)
                                   .build(), "admin")).id());

        final EventServiceEvent<?> event = mock(EventServiceEvent.class);
        doReturn("Scan").when(event).getDisplayName();
        doReturn(ScanEvent.Status.CREATED).when(event).getCurrentStatus();
        doReturn(new Date()).when(event).getEventTimestamp();
        doReturn(UUID.randomUUID()).when(event).getEventUUID();
        final EventServiceListener<?> listener = mock(EventServiceListener.class);
        doReturn(new Date()).when(listener).getDetectedTimestamp();

        final long before = countUnreferencedLargeObjects(template);

        // The statuses a scan event gets when the subscription's filter rejects it: create() adds the first two.
        final Long deliveryId = subscriptionDeliveryEntityService.create(subscription, event, listener, "admin", "PROJECT", "{}");
        assertThat(deliveryId).isNotNull();
        subscriptionDeliveryEntityService.addStatus(deliveryId, SUBSCRIPTION_TRIGGERED, new Date(), "Subscription Service process started.");
        subscriptionDeliveryEntityService.addStatus(deliveryId, OBJECT_SERIALIZED, new Date(), "Payload Object Serialized.");
        subscriptionDeliveryEntityService.addStatus(deliveryId, OBJECT_FILTER_MISMATCH_HALT, new Date(), "Event objected failed filter test.");

        final SubscriptionDelivery delivery = subscriptionDeliveryEntityService.get(deliveryId, null);
        assertThat(delivery.actionInputs()).isEqualTo("{}");
        assertThat(delivery.timedEventStatuses()).hasSize(5);
        assertThat(countUnreferencedLargeObjects(template) - before)
                .as("large objects left unreferenced by saving the delivery's statuses")
                .isZero();
    }

    /**
     * Counts the large objects that no {@code oid} column in the schema refers to. Reading the columns from the catalog
     * keeps this independent of how the test schema names its tables and columns.
     */
    private static long countUnreferencedLargeObjects(final JdbcTemplate template) {
        final List<String> references = template.query("SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = 'public' AND data_type = 'oid'",
                                                       (results, rowNum) -> String.format("AND NOT EXISTS (SELECT 1 FROM \"%s\" WHERE \"%s\" = m.oid)", results.getString(1), results.getString(2)));
        assertThat(references).as("oid columns in the test schema").isNotEmpty();
        return template.queryForObject("SELECT count(*) FROM pg_largeobject_metadata m WHERE true " + String.join(" ", references), Long.class);
    }
}
