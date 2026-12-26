/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation. All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0,
 * or the Eclipse Distribution License v. 1.0 which is available at
 * http://www.eclipse.org/org/documents/edl-v10.php.
 *
 * SPDX-License-Identifier: EPL-2.0 OR BSD-3-Clause
 */
package org.eclipse.persistence.jpa.test.ddl;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PersistenceConfiguration;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.PersistenceUnitTransactionType;
import jakarta.persistence.Table;

import org.eclipse.persistence.config.PersistenceUnitProperties;
import org.eclipse.persistence.internal.jpa.EntityManagerFactoryDelegate;
import org.eclipse.persistence.internal.jpa.EntityManagerFactoryImpl;
import org.eclipse.persistence.jpa.PersistenceProvider;
import org.eclipse.persistence.sessions.Session;
import org.eclipse.persistence.sessions.SessionCustomizer;
import org.eclipse.persistence.sessions.SessionEvent;
import org.eclipse.persistence.sessions.SessionEventAdapter;
import org.eclipse.persistence.tools.tuning.StandardTuner;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * An old version of a persistence unit must not drop the tables after a newer version has committed data, see
 * issue 3311. Several tests stop the old version in the middle of its schema generation.
 */
public class TestRefreshMetadataSchemaGeneration {

    private final String name = "refresh-metadata-" + UUID.randomUUID();
    private final String url = "jdbc:h2:mem:" + name;

    @Test
    public void metadataExpiresBeforeTheSchemaGeneration() throws Exception {
        committedRowSurvives(true);
    }

    @Test
    public void metadataExpiresDuringTheSchemaGeneration() throws Exception {
        committedRowSurvives(false);
    }

    private void committedRowSurvives(boolean refreshFirst) throws Exception {
        PausedDrop pausedDrop = new PausedDrop();
        try (Connection connection = connect();
                EntityManagerFactoryImpl factory = createFactory(pausedDrop)) {
            EntityManagerFactoryDelegate old = factory.unwrap();
            if (refreshFirst) {
                factory.refreshMetadata(null);
            }
            insertWhilePaused(pausedDrop, old, () -> {
                if (!refreshFirst) {
                    factory.refreshMetadata(null);
                }
                return factory;
            });
            old.close();
            assertEquals(1, countRows(connection));
        }
    }

    @Test
    public void unitIsReopenedDuringTheSchemaGeneration() throws Exception {
        PausedDrop pausedDrop = new PausedDrop();
        List<EntityManagerFactoryImpl> reopened = new ArrayList<>();
        try (Connection connection = connect();
                EntityManagerFactoryImpl sibling = createFactory(pausedDrop)) {
            try (EntityManagerFactoryImpl refreshed = createFactory(pausedDrop)) {
                assertSame(sibling.unwrap().getSetupImpl(), refreshed.unwrap().getSetupImpl());
                refreshed.refreshMetadata(null);
            }
            try {
                insertWhilePaused(pausedDrop, sibling.unwrap(), () -> {
                    reopened.add(createFactory(pausedDrop));
                    return reopened.get(0);
                });
                assertEquals(1, countRows(connection));
            } finally {
                reopened.forEach(EntityManagerFactoryImpl::close);
            }
        }
    }

    @Test
    public void refreshOfASiblingFails() throws Exception {
        try (Connection connection = connect();
                EntityManagerFactoryImpl refreshed = createFactory(null);
                EntityManagerFactoryImpl sibling = createFactory(null)) {
            EntityManagerFactoryDelegate old = refreshed.unwrap();
            assertSame(old.getSetupImpl(), sibling.unwrap().getSetupImpl());
            refreshed.refreshMetadata(null);
            refreshed.runInTransaction(em -> em.persist(new Row(1)));

            assertThrows(PersistenceException.class,
                    () -> sibling.refreshMetadata(Map.of(PersistenceUnitProperties.DEPLOY_ON_STARTUP, "true")));
            sibling.createEntityManager().close();
            old.createEntityManager().close();
            old.close();

            assertEquals(1, countRows(connection));
        }
    }

    @Test
    public void oldVersionIsDeployedDuringAFailingRefresh() throws Exception {
        try (Connection connection = connect();
                EntityManagerFactoryImpl factory = createFactory(null)) {
            EntityManagerFactoryDelegate old = factory.unwrap();
            SessionCustomizer customizer = session -> {
                // The session of the new version is registered already.
                old.getDatabaseSession();
                throw new IllegalStateException("expected");
            };
            assertThrows(PersistenceException.class, () -> factory.refreshMetadata(Map.of(
                    PersistenceUnitProperties.DEPLOY_ON_STARTUP, "true",
                    PersistenceUnitProperties.SESSION_CUSTOMIZER, customizer)));
            assertSame(old, factory.unwrap());

            factory.runInTransaction(em -> em.persist(new Row(1)));
            assertEquals(1, countRows(connection));
        }
    }

    @Test
    public void refreshFailsAfterTheSchemaGeneration() throws Exception {
        try (Connection connection = connect();
                EntityManagerFactoryImpl factory = createFactory(null)) {
            EntityManagerFactoryDelegate old = factory.unwrap();
            assertThrows(PersistenceException.class, () -> factory.refreshMetadata(Map.of(
                    PersistenceUnitProperties.DEPLOY_ON_STARTUP, "true",
                    PersistenceUnitProperties.SCHEMA_GENERATION_DATABASE_ACTION,
                    PersistenceUnitProperties.SCHEMA_GENERATION_NONE_ACTION,
                    PersistenceUnitProperties.TUNING, FailingTuner.class.getName())));
            assertSame(old, factory.unwrap());

            // The new version is gone, so the restored one has to create the tables.
            factory.runInTransaction(em -> em.persist(new Row(1)));
            assertEquals(1, countRows(connection));
        }
    }

    /** Deploys the old version until it is about to drop the table, inserts a row with the newer one and lets the old one go on. */
    private static void insertWhilePaused(PausedDrop pausedDrop, EntityManagerFactoryDelegate old,
            Supplier<EntityManagerFactoryImpl> newer) throws Exception {
        CompletableFuture<?> oldDeployment = CompletableFuture.runAsync(old::getDatabaseSession);
        CompletableFuture<?> insert;
        try {
            assertTrue(pausedDrop.reached.await(30, TimeUnit.SECONDS));
            EntityManagerFactoryImpl factory = newer.get();
            insert = CompletableFuture.runAsync(() -> factory.runInTransaction(em -> em.persist(new Row(1))));
            try {
                // Enough for the insert if it does not wait for the old version.
                insert.get(1, TimeUnit.SECONDS);
            } catch (TimeoutException expected) {
                // It waits until the old version is done with the tables.
            }
        } finally {
            pausedDrop.resume.countDown();
        }
        oldDeployment.get(30, TimeUnit.SECONDS);
        insert.get(30, TimeUnit.SECONDS);
    }

    private static int countRows(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM REFRESHED_ROW")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, "sa", "");
    }

    private EntityManagerFactoryImpl createFactory(PausedDrop pausedDrop) {
        PersistenceConfiguration configuration = new PersistenceConfiguration(name)
                .provider(PersistenceProvider.class.getName())
                .transactionType(PersistenceUnitTransactionType.RESOURCE_LOCAL)
                .managedClass(Row.class)
                .property(PersistenceUnitProperties.JDBC_URL, url)
                .property(PersistenceUnitProperties.JDBC_USER, "sa")
                .property(PersistenceUnitProperties.JDBC_PASSWORD, "")
                .property(PersistenceUnitProperties.WEAVING, "false")
                // Schema generation deploys a factory at once, unless this is set.
                .property(PersistenceUnitProperties.DEPLOY_ON_STARTUP, "false")
                .property(PersistenceUnitProperties.SCHEMA_GENERATION_DATABASE_ACTION,
                        PersistenceUnitProperties.SCHEMA_GENERATION_DROP_AND_CREATE_ACTION)
                .property(PersistenceUnitProperties.SCHEMA_GENERATION_CREATE_SOURCE,
                        PersistenceUnitProperties.SCHEMA_GENERATION_METADATA_SOURCE);
        if (pausedDrop != null) {
            configuration.property(PersistenceUnitProperties.SESSION_CUSTOMIZER, pausedDrop)
                    .property(PersistenceUnitProperties.SCHEMA_GENERATION_DROP_SOURCE,
                            PersistenceUnitProperties.SCHEMA_GENERATION_SCRIPT_SOURCE)
                    .property(PersistenceUnitProperties.SCHEMA_GENERATION_DROP_SCRIPT_SOURCE, pausedDrop.script);
        }
        return (EntityManagerFactoryImpl) configuration.createEntityManagerFactory();
    }

    /** Fails after the schema generation. */
    public static class FailingTuner extends StandardTuner {
        @Override
        public void tunePostDeploy(Session session) {
            throw new IllegalStateException("expected");
        }
    }

    /** Drops the table with a script and stops the first DROP statement until it is told to go on. */
    private static final class PausedDrop extends SessionEventAdapter implements SessionCustomizer {
        private static final String DROP_TABLE = "DROP TABLE IF EXISTS REFRESHED_ROW";

        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);
        private final AtomicBoolean paused = new AtomicBoolean();
        private final RepeatableScript script = new RepeatableScript(DROP_TABLE);

        @Override
        public void customize(Session session) {
            session.getEventManager().addListener(this);
        }

        @Override
        public void preExecuteQuery(SessionEvent event) {
            if (DROP_TABLE.equals(event.getQuery().getSQLString()) && paused.compareAndSet(false, true)) {
                reached.countDown();
                try {
                    assertTrue(resume.await(60, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    throw new IllegalStateException(interrupted);
                }
            }
        }
    }

    /** All versions share the reader, so every thread gets the whole script. */
    private static final class RepeatableScript extends Reader {
        private final ThreadLocal<Reader> script;

        private RepeatableScript(String script) {
            this.script = ThreadLocal.withInitial(() -> new StringReader(script));
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            return script.get().read(buffer, offset, length);
        }

        @Override
        public void close() {
            // Other threads may still read it.
        }
    }

    @Entity(name = "RefreshedRow")
    @Table(name = "REFRESHED_ROW")
    public static class Row {
        @Id
        private int id;

        public Row() {
        }

        private Row(int id) {
            this.id = id;
        }
    }
}
