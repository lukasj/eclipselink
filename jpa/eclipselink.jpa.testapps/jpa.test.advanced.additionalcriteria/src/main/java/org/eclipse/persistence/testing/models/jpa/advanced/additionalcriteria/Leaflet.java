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
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.eclipse.persistence.annotations.AdditionalCriteria;

/**
 * The additional criteria have a subquery on the same entity within a list: only the latest edition in the toolbox is visible.
 * The list in the subquery has a column that is not mapped.
 */
@Entity
@Table(name="JPA_AC_LEAFLET")
@AdditionalCriteria("this.edition IN (0, (SELECT MAX(l.edition) FROM Leaflet l WHERE COLUMN('TOOLBOX_ID', l) IN (COLUMN('TOOLBOX_ID', this), 0)))")
public class Leaflet {
    @Id
    @GeneratedValue
    public Integer id;

    public int edition;

    public Leaflet() {
    }

    public Leaflet(int edition) {
        this.edition = edition;
    }
}
