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

import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import org.eclipse.persistence.annotations.AdditionalCriteria;

/**
 * The additional criteria navigate to the same entity only within a subquery.
 */
@Entity
@Table(name="JPA_AC_FOREMAN")
@AdditionalCriteria("(SELECT COUNT(r.id) FROM this.reports r) < 2")
public class Foreman {
    @Id
    @GeneratedValue
    public Integer id;

    @ManyToOne(fetch=FetchType.LAZY)
    public Foreman boss;

    @OneToMany(mappedBy="boss")
    public List<Foreman> reports = new ArrayList<>();

    public Foreman() {
    }

    public Foreman(Foreman boss) {
        this.boss = boss;
        if (boss != null) {
            boss.reports.add(this);
        }
    }
}
