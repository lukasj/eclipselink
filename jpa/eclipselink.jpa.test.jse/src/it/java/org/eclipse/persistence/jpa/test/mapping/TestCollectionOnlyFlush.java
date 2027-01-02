/*
 * Copyright (c) 2027 Contributors to the Eclipse Foundation. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0,
 * or the Eclipse Distribution License v. 1.0 which is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: EPL-2.0 OR BSD-3-Clause
 */

package org.eclipse.persistence.jpa.test.mapping;

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import org.eclipse.persistence.jpa.JpaEntityManagerFactory;
import org.eclipse.persistence.jpa.test.framework.DDLGen;
import org.eclipse.persistence.jpa.test.framework.Emf;
import org.eclipse.persistence.jpa.test.framework.EmfRunner;
import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** A flush that changes only a collection does not lock the row of the owner, another transaction can change it. */
@RunWith(EmfRunner.class)
public class TestCollectionOnlyFlush {
    @Entity(name = "FlushOnlyItem")
    public static class Item {
        @Id private int id;
        private String label;
        private String other;
        @ElementCollection
        @CollectionTable(name = "FLUSH_ONLY_TAGS")
        private List<String> tags = new ArrayList<>();

        public Item() {}
        Item(int id) { this.id = id; label = "old"; other = "original"; }
        void addTag(String tag) { tags.add(tag); }
        void setLabel(String value) { label = value; }
        void setOther(String value) { other = value; }
        String state() { return label + "/" + other; }
        List<String> getTags() { return tags; }
    }

    @Embeddable
    public static class Link {
        @ManyToOne private Item target;

        Item getTarget() { return target; }
        void setTarget(Item target) { this.target = target; }
    }

    @Entity(name = "FlushOnlyHolder")
    public static class Holder {
        @Id private int id;
        @Embedded private Link link;

        public Holder() {}
        Holder(int id, Item item) { this.id = id; link = new Link(); link.setTarget(item); }
        Item getItem() { return link.getTarget(); }
    }

    @Emf(name = "collectionOnlyEMF", createTables = DDLGen.DROP_CREATE,
            classes = {Item.class, Holder.class, Link.class})
    private EntityManagerFactory emf;

    @Test
    public void collectionOnlyFlush() {
        checkTwoWriters(10);
    }

    @Test
    public void collectionOnlyFlushWithReadTimeUpdates() {
        var policy = emf.unwrap(JpaEntityManagerFactory.class).getServerSession()
                .getDescriptor(Item.class).getCacheInvalidationPolicy();
        boolean previous = policy.shouldUpdateReadTimeOnUpdate();
        try {
            policy.setShouldUpdateReadTimeOnUpdate(true);
            checkTwoWriters(20);
        } finally {
            policy.setShouldUpdateReadTimeOnUpdate(previous);
        }
    }

    private void checkTwoWriters(int id) {
        emf.runInTransaction(em -> {
            Item item = new Item(id);
            item.addTag("first");
            em.persist(item);
            em.persist(new Holder(id, item));
        });

        emf.runInTransaction(em -> {
            // Only the collection table changes before clear().
            em.find(Item.class, id).getTags().clear();
            em.flush();
            em.clear();
            Item current = em.find(Item.class, id);
            assertEquals("old/original", current.state());
            emf.runInTransaction(other -> other.find(Item.class, id).setOther("concurrent"));
            current.setLabel("saved");
        });

        // Read through the cached holder first. A direct find can refresh the item.
        assertTrue(emf.getCache().contains(Holder.class, id));
        String linked = emf.callInTransaction(em -> em.find(Holder.class, id).getItem().state());
        List<String> tags = emf.callInTransaction(em -> List.copyOf(em.find(Holder.class, id).getItem().getTags()));
        String direct = emf.callInTransaction(em -> em.find(Item.class, id).state());
        emf.getCache().evictAll();
        emf.runInTransaction(em -> {
            Item stored = em.find(Item.class, id);
            assertEquals("database", "saved/concurrent", stored.state());
            assertEquals("collection", List.of(), stored.getTags());
        });
        assertEquals("direct find", "saved/concurrent", direct);
        assertEquals("cached holder", "saved/concurrent", linked);
        assertEquals("collection of the cached holder", List.of(), tags);
    }
}
