/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.data.convert.PropertyValueConversions;
import org.springframework.data.convert.SimplePropertyValueConversions;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

/**
 * Puts the field encryption in front of the property value converters of every {@link MongoCustomConversions}
 * bean, Boot's as well as an application's own. Everything else in the conversions stays as it is.
 */
public final class FieldEncryptionConversionsPostProcessor implements BeanPostProcessor {

    private final Supplier<EncryptedFieldConverterFactory> factory;

    /** @param factory the factory for annotated fields */
    public FieldEncryptionConversionsPostProcessor(EncryptedFieldConverterFactory factory) {
        Objects.requireNonNull(factory, "factory");
        this.factory = () -> factory;
    }

    /**
     * For a post-processor that is created before the rest of the application context: the factory is asked for only
     * when the first {@link MongoCustomConversions} bean arrives.
     *
     * @param factory supplies the factory for annotated fields
     */
    public FieldEncryptionConversionsPostProcessor(Supplier<EncryptedFieldConverterFactory> factory) {
        this.factory = Objects.requireNonNull(factory, "factory");
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof MongoCustomConversions conversions) {
            wire(conversions, beanName);
        }
        return bean;
    }

    private void wire(MongoCustomConversions conversions, String beanName) {
        PropertyValueConversions valueConversions = conversions.getPropertyValueConversions();
        if (!(valueConversions instanceof SimplePropertyValueConversions simple)) {
            throw new BeanInitializationException("MongoCustomConversions bean '" + beanName + "' uses "
                    + (valueConversions == null ? "no PropertyValueConversions" : valueConversions.getClass().getName())
                    + ", so field encryption cannot be added automatically; wire it by hand with"
                    + " OpenFle.chain(factory, existing) in a SimplePropertyValueConversions");
        }
        if (!OpenFle.isChained(simple.getConverterFactory())) {
            simple.setConverterFactory(OpenFle.chain(factory.get(), simple.getConverterFactory()));
        }
    }
}
