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
import java.util.Arrays;
import java.util.Locale;
import java.util.function.Function;

/// Application servers that the plugin can deploy to, with the defaults that differ between them.
@Getter(AccessLevel.PACKAGE)
@RequiredArgsConstructor
enum ServerType {
    /// Payara and GlassFish, which are the same to the plugin, and need no server type.
    GLASSFISH(ServerFamily.GLASSFISH, GlassFishConnector::new) {
        @Override
        String displayName() {
            return "Payara or GlassFish";
        }
    },
    // a lambda, because a constructor reference loads the class, which needs dependencies that only WildFly projects have
    @SuppressWarnings("Convert2MethodRef")
    WILDFLY(ServerFamily.WILDFLY, mojo -> new WildFlyConnector(mojo)),
    OPENLIBERTY(ServerFamily.OPENLIBERTY, OpenLibertyConnector::new) {
        /// Liberty is managed through its HTTPS port, and applications are reached without encryption like on other servers.
        @Override
        String baseURL(String adminURL, String httpPort) {
            return super.baseURL(adminURL, httpPort).replaceFirst("^https:", "http:");
        }
    };

    /// What the `server.type` property names, with the defaults of a server in its default configuration.
    private final ServerFamily family;
    private final Function<CommonDevMojo, ServerConnector> connectorFactory;

    /// Looks up a server type by the value of the `server.type` property.
    ///
    /// @throws IllegalArgumentException if the server type is not supported
    static ServerType of(@Nullable String name) {
        ServerFamily family = ServerFamily.of(name);
        return Arrays.stream(values()).filter(type -> type.family == family).findFirst().orElseThrow();
    }

    /// Creates what talks to the server. The dependencies that only one server needs are not part of the plugin,
    /// so that projects for other servers do not download them, and are added to the plugin by the project.
    ServerConnector connector(CommonDevMojo mojo) {
        try {
            return connectorFactory.apply(mojo);
        } catch (NoClassDefFoundError e) {
            throw new IllegalStateException("%s needs dependencies that the project adds to this plugin, see its README"
                    .formatted(displayName()), e);
        }
    }

    String displayName() {
        return name().toLowerCase(Locale.ROOT);
    }

    /// URL that applications are under, which is on the host of the administration URL.
    String baseURL(String adminURL, String httpPort) {
        return adminURL.replaceFirst(":\\d+$", ":" + httpPort);
    }
}
