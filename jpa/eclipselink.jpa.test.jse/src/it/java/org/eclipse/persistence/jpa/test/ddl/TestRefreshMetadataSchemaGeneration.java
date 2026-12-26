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
import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PersistenceConfiguration;
import jakarta.persistence.PersistenceUnitTransactionType;
import jakarta.persistence.Table;

import org.eclipse.persistence.config.PersistenceUnitProperties;
import org.eclipse.persistence.internal.jpa.EntityManagerFactoryDelegate;
import org.eclipse.persistence.internal.jpa.EntityManagerFactoryImpl;
import org.eclipse.persistence.jpa.PersistenceProvider;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * A version of the persistence unit that refreshMetadata replaced must not drop the tables after the newer version
 * has committed data. The old version is stopped in the middle of its schema generation, see issue 3311.
 */
public class TestRefreshMetadataSchemaGeneration {

    private final String url = "jdbc:h2:mem:refresh-metadata-" + UUID.randomUUID();

    @Test
    public void metadataExpiresBeforeTheSchemaGeneration() throws Exception {
        committedRowSurvives(true);
    }

    @Test
    public void metadataExpiresDuringTheSchemaGeneration() throws Exception {
        committedRowSurvives(false);
    }

    private void committedRowSurvives(boolean refreshFirst) throws Exception {
        PausingScript dropScript = new PausingScript("DROP TABLE IF EXISTS REFRESHED_ROW");
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
                EntityManagerFactoryImpl factory = createFactory(dropScript)) {
            EntityManagerFactoryDelegate old = factory.unwrap();
            if (refreshFirst) {
                refresh(factory);
            }
            CompletableFuture<?> oldDeployment = CompletableFuture.runAsync(old::getDatabaseSession);
            CompletableFuture<?> insert;
            try {
                assertTrue(dropScript.reached.await(30, TimeUnit.SECONDS));
                if (!refreshFirst) {
                    refresh(factory);
                }
                insert = CompletableFuture.runAsync(() -> factory.runInTransaction(em -> em.persist(new Row(1))));
                try {
                    // Enough for the insert if it does not wait for the old version.
                    insert.get(1, TimeUnit.SECONDS);
                } catch (TimeoutException expected) {
                    // It waits until the old version is done with the tables.
                }
            } finally {
                dropScript.resume.countDown();
            }
            oldDeployment.get(30, TimeUnit.SECONDS);
            insert.get(30, TimeUnit.SECONDS);
            old.close();

            try (Statement statement = connection.createStatement();
                    ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM REFRESHED_ROW")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    private static void refresh(EntityManagerFactoryImpl factory) {
        factory.refreshMetadata(Map.of(PersistenceUnitProperties.SCHEMA_GENERATION_DROP_SOURCE,
                PersistenceUnitProperties.SCHEMA_GENERATION_METADATA_SOURCE));
    }

    private EntityManagerFactoryImpl createFactory(PausingScript dropScript) {
        return (EntityManagerFactoryImpl) new PersistenceConfiguration("refresh-metadata-" + UUID.randomUUID())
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
                        PersistenceUnitProperties.SCHEMA_GENERATION_METADATA_SOURCE)
                .property(PersistenceUnitProperties.SCHEMA_GENERATION_DROP_SOURCE,
                        PersistenceUnitProperties.SCHEMA_GENERATION_SCRIPT_SOURCE)
                .property(PersistenceUnitProperties.SCHEMA_GENERATION_DROP_SCRIPT_SOURCE, dropScript)
                .createEntityManagerFactory();
    }

    /** Stops the schema generation that reads it until it is told to go on. */
    private static final class PausingScript extends StringReader {
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch resume = new CountDownLatch(1);

        private PausingScript(String script) {
            super(script);
        }

        @Override
        public int read() throws IOException {
            pause();
            return super.read();
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            pause();
            return super.read(buffer, offset, length);
        }

        private void pause() throws IOException {
            reached.countDown();
            try {
                if (!resume.await(60, TimeUnit.SECONDS)) {
                    throw new IOException("not resumed");
                }
            } catch (InterruptedException interrupted) {
                throw new IOException(interrupted);
            }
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
