/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import java.util.regex.Pattern;
import org.springframework.boot.actuate.endpoint.SanitizingFunction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Masks master key values in the actuator endpoints {@code env} and {@code configprops}, even when they are set to
 * show values: the property {@code openfle.master-keys[n].value}, its environment variable form, and variables
 * named {@code OPENFLE_MASTER_KEY...}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.boot.actuate.endpoint.SanitizingFunction")
class OpenFleActuatorConfiguration {

    static final Pattern MASTER_KEY_VALUE = Pattern.compile(
            "openfle[._]master-?_?keys(\\[\\d+]|_\\d+)[._]value|openfle_master_keys?(_\\w*)?");

    @Bean
    @ConditionalOnMissingBean(name = "openfleMasterKeySanitizer")
    SanitizingFunction openfleMasterKeySanitizer() {
        return data -> MASTER_KEY_VALUE.matcher(data.getLowerCaseKey()).matches() ? data.withSanitizedValue() : data;
    }
}
