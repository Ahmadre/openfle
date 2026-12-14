/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.stereotype.Component;

/** Creates the unique index on the encrypted e-mail address; OpenFLE creates no indexes on your fields. */
@Component
class AccountIndexes implements ApplicationRunner {

    private final MongoTemplate template;

    AccountIndexes(MongoTemplate template) {
        this.template = template;
    }

    @Override
    public void run(ApplicationArguments args) {
        template.indexOps(Account.class).createIndex(new Index().on("email", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(Criteria.where("email").exists(true))));
    }
}
