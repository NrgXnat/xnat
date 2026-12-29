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
     * Locks the subscription and its delivery rows until the current transaction ends. Run this before deleting the
     * subscription: the cascade then sees every delivery, and every status row, that work still in progress adds. The
     * subscription is locked first, so that a new delivery either is there already or has to wait. A delivery or status
     * that waits fails once the delete has committed, because the row it refers to is gone.
     *
     * @param subscriptionId The ID of the subscription whose deliveries should be locked.
     *
     * @return The number of delivery rows locked.
     */
    public int lockDeliveries(final long subscriptionId) {
        getSession().createQuery("select s from SubscriptionEntity s where s.id = :subscriptionId", SubscriptionEntity.class)
                    .setParameter("subscriptionId", subscriptionId)
                    .setLockMode("s", LockMode.PESSIMISTIC_WRITE)
                    .getResultList();
        // Always in the same order, so two deletes can't each wait for the other. Fetching the triggering events
        // here saves a query for each delivery while the locks are held.
        // Select the entities, not just their IDs: Hibernate applies the lock only to entities a query returns.
        return getSession().createQuery("select d from SubscriptionDeliveryEntity d left join fetch d.triggeringEventEntity where d.subscription.id = :subscriptionId order by d.id", SubscriptionDeliveryEntity.class)
                           .setParameter("subscriptionId", subscriptionId)
                           .setLockMode("d", LockMode.PESSIMISTIC_WRITE)
                           .getResultList()
                           .size();
    }
}
