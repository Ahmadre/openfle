/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.querysample;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Window;
import org.springframework.data.mongodb.repository.MongoRepository;

/** Derived queries on queryable fields, the allowed ones and the refused ones. */
public interface MemberRepository extends MongoRepository<Member, String> {

    Optional<Member> findByEmail(String email);

    List<Member> findByEmailIn(Collection<String> emails);

    List<Member> findByEmailNot(String email);

    boolean existsByEmail(String email);

    long countByStatus(String status);

    long deleteByEmail(String email);

    Page<Member> findByStatus(String status, Pageable pageable);

    Slice<Member> findSliceByStatus(String status, Pageable pageable);

    Window<Member> findTop50ByStatusOrderBySeqAsc(String status, ScrollPosition position);

    Window<Member> findTop50ByStatusInOrderBySeqAsc(Collection<String> statuses, ScrollPosition position);

    long countByStatusIn(Collection<String> statuses);

    List<Member> findByAddressZip(String zip);

    List<Member> findByEmailIsNull();

    List<Member> findByStatusOrderByEmailAsc(String status);

    List<Member> findByEmailStartingWith(String prefix);

    List<Member> findByEmailEndingWith(String suffix);

    List<Member> findByEmailContaining(String part);

    List<Member> findByEmailIgnoreCase(String email);

    List<Member> findByEmailGreaterThan(String email);

    List<Member> findByEmailBetween(String from, String to);
}
