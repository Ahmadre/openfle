/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.key.KeyEncryptor;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** The local key encryptor, when {@code openfle.master-keys} is set and the application has none of its own. */
@Configuration(proxyBeanMethods = false)
@Conditional(OpenFleKeyEncryptorConfiguration.MasterKeysSet.class)
class OpenFleKeyEncryptorConfiguration {

    @Bean
    @ConditionalOnMissingBean
    KeyEncryptor openFleKeyEncryptor(OpenFleProperties properties) {
        return properties.keyEncryptor();
    }

    /** Matches when {@code openfle.master-keys} has at least one entry. */
    static final class MasterKeysSet extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            boolean set = Binder.get(context.getEnvironment())
                    .bind("openfle.master-keys", Bindable.listOf(OpenFleProperties.MasterKey.class))
                    .map(List::size)
                    .orElse(0) > 0;
            return set ? ConditionOutcome.match("openfle.master-keys is set")
                    : ConditionOutcome.noMatch("openfle.master-keys is not set");
        }
    }
}
