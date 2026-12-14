/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import java.util.Collection;
import java.util.Optional;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.data.mongodb.repository.MongoRepository;

/** Searches accounts by their encrypted e-mail address. */
public interface AccountRepository extends MongoRepository<Account, String> {

    Optional<Account> findByEmail(String email);

    Window<Account> findTop20ByEmailInOrderByIdAsc(Collection<String> emails, ScrollPosition position);
}
