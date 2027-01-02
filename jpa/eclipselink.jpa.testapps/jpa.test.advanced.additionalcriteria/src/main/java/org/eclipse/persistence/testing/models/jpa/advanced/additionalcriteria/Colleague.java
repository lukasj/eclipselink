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
package org.eclipse.persistence.testing.models.jpa.advanced.additionalcriteria;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.eclipse.persistence.annotations.AdditionalCriteria;

/**
 * The additional criteria navigate to the same entity within a list.
 */
@Entity
@Table(name="JPA_AC_COLLEAGUE")
@AdditionalCriteria("this.department IN (this.boss.department, 'Shared')")
public class Colleague {
    @Id
    @GeneratedValue
    public Integer id;

    public String department;

    @ManyToOne(fetch=FetchType.LAZY)
    public Colleague boss;

    public Colleague() {
    }

    public Colleague(String department, Colleague boss) {
        this.department = department;
        this.boss = boss;
    }
}
