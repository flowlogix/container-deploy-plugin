/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.flowlogix.plugins.common;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Application servers that the {@code server.type} property can name,
 * shared by everything that reads the property so that it means the same everywhere.
 * The ports are the ones of a server that is started with its default configuration.
 */
@Getter
@RequiredArgsConstructor
@SuppressWarnings("checkstyle:MagicNumber")
public enum ServerFamily {
    /** Payara and GlassFish, which are the same, and need no server type. */
    GLASSFISH("http", 4848, 8080),
    /** WildFly. */
    WILDFLY("http", 9990, 8080),
    /** Open Liberty, which is managed through its HTTPS port. */
    OPENLIBERTY("https", 9443, 9080);

    /**
     * Property with the type of the server: payara (default), glassfish, wildfly or openliberty.
     */
    public static final String PROPERTY = "server.type";
    /**
     * Administrator that a server is given when it has none that works remotely.
     */
    public static final String ADMIN_USER = "admin";
    /**
     * Password of {@link #ADMIN_USER}.
     */
    public static final String ADMIN_PASSWORD = "admin";


    private static final Map<String, ServerFamily> NAMES = Map.of(
            "", GLASSFISH,
            "payara", GLASSFISH,
            "glassfish", GLASSFISH,
            "wildfly", WILDFLY,
            "openliberty", OPENLIBERTY);

    private final String adminScheme;
    /**
     * Port that the server is managed through.
     */
    private final int adminPort;
    /**
     * Port that applications are reached through without encryption.
     */
    private final int httpPort;

    /**
     * Administration URL of a server on this machine.
     *
     * @return where the server is managed
     */
    public String adminUrl() {
        return String.format("%s://localhost:%d", adminScheme, adminPort);
    }

    /**
     * Looks up a server by the value of the {@code server.type} property.
     *
     * @param serverType case-insensitive, {@code null}, blank, payara or glassfish for the default
     * @return what the server type names
     * @throws IllegalArgumentException if the server type is not supported
     */
    public static ServerFamily of(String serverType) {
        return Optional.ofNullable(NAMES.get(Objects.toString(serverType, "").strip().toLowerCase(Locale.ROOT)))
                .orElseThrow(() -> new IllegalArgumentException(String.format("Unsupported %s: %s, supported: %s",
                        PROPERTY, serverType, NAMES.keySet().stream().filter(Predicate.not(String::isEmpty)).sorted()
                                .collect(Collectors.joining(", ")))));
    }
}
