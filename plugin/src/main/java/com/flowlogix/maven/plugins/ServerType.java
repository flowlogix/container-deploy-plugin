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
package com.flowlogix.maven.plugins;

import com.flowlogix.plugins.common.ServerFamily;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import java.util.Locale;
import java.util.function.Function;

/**
 * Application servers that the plugin can deploy to, with the defaults that differ between them.
 */
@Getter(AccessLevel.PACKAGE)
@RequiredArgsConstructor
enum ServerType {
    /**
     * Payara and GlassFish, which are the same to the plugin, and need no server type.
     */
    GLASSFISH(GlassFishConnector::new) {
        @Override
        /**
     * Defaults of a server that is started with its default configuration.
     */
    ServerFamily family() {
        return ServerFamily.valueOf(name());
    }

    String displayName() {
            return "Payara or GlassFish";
        }
    },
    WILDFLY(WildFlyConnector::new),
    OPENLIBERTY(OpenLibertyConnector::new) {
        /**
         * Liberty is managed through its HTTPS port, and applications are reached without encryption like on other servers.
         */
        @Override
        String baseURL(String adminURL, String httpPort) {
            return super.baseURL(adminURL, httpPort).replaceFirst("^https:", "http:");
        }
    };

    private final Function<CommonDevMojo, ServerConnector> connectorFactory;

    /**
     * Looks up a server type by its name, which the constants here share with {@link ServerFamily}.
     *
     * @throws IllegalArgumentException if the server type is not supported
     */
    static ServerType of(@Nullable String name) {
        return valueOf(ServerFamily.of(name).name());
    }

    /**
     * Defaults of a server that is started with its default configuration.
     */
    ServerFamily family() {
        return ServerFamily.valueOf(name());
    }

    String displayName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * URL that applications are under, which is on the host of the administration URL.
     */
    String baseURL(String adminURL, String httpPort) {
        return adminURL.replaceFirst(":\\d+$", ":" + httpPort);
    }
}
