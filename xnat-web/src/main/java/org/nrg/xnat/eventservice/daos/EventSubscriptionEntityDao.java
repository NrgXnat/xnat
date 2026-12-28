package org.nrg.xnat.eventservice.daos;

import org.hibernate.LockMode;
import org.nrg.framework.orm.hibernate.AbstractHibernateDAO;
import org.nrg.framework.orm.hibernate.QueryBuilder;
import org.nrg.xnat.eventservice.entities.SubscriptionDeliveryEntity;
import org.nrg.xnat.eventservice.entities.SubscriptionEntity;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class EventSubscriptionEntityDao extends AbstractHibernateDAO<SubscriptionEntity> {


    public SubscriptionEntity findByName(final String name) throws Exception {
        try {
            return findByUniqueProperty("name", name);
        } catch (Throwable e) {
            throw new Exception("Exception trying to generate alternative to " + name + "." + "\n" + e.getMessage());
        }
    }

    public List<SubscriptionEntity> findActiveSubscriptionsBySchedule(final String schedule) {
        QueryBuilder<SubscriptionEntity> builder = newQueryBuilder();
        builder.join("eventServiceFilterEntity", "f");
        builder.where(builder.and(builder.eq("f.schedule", schedule),
                                  builder.like("f.eventType", "%ScheduledEvent"),
                                  builder.eq("f.status", "CRON"),
                                  builder.eq("active", true)));
        return builder.getResults();
    }

    /**
     * Locks the delivery rows of the subscription until the current transaction ends. Run this before deleting the
     * subscription: the cascade then sees every status row that a delivery still in progress adds, and such a
     * delivery cannot add another status until the delete has committed.
     *
     * @param subscriptionId The ID of the subscription whose deliveries should be locked.
     *
     * @return The number of delivery rows locked.
     */
    public int lockDeliveries(final long subscriptionId) {
        // Select the entities, not just their IDs: Hibernate applies the lock only to entities a query returns.
        return getSession().createQuery("select d from SubscriptionDeliveryEntity d where d.subscription.id = :subscriptionId", SubscriptionDeliveryEntity.class)
                           .setParameter("subscriptionId", subscriptionId)
                           .setLockMode("d", LockMode.PESSIMISTIC_WRITE)
                           .getResultList()
                           .size();
    }
}
