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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ServerTypeTest {
    private final CommonDevMojo mojo = new CommonDevMojo() {
        @Override
        protected void run() {
        }
    };

    @ParameterizedTest
    @CsvSource({
        "payara, GLASSFISH",
        "GlassFish, GLASSFISH",
        "' WildFly ', WILDFLY",
        "openliberty, OPENLIBERTY"
    })
    void findsTypeByName(String name, ServerType expected) {
        assertThat(ServerType.of(name)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " ")
    void payaraAndGlassFishNeedNoType(String name) {
        assertThat(ServerType.of(name)).isEqualTo(ServerType.GLASSFISH);
    }

    @Test
    void rejectsUnsupportedType() {
        assertThatIllegalArgumentException().isThrownBy(() -> ServerType.of("tomcat"))
                .withMessageContaining("tomcat").withMessageContaining("glassfish, openliberty, payara, wildfly");
    }

    @ParameterizedTest
    @CsvSource({
        "'', http://localhost:4848, http://localhost:8080",
        "wildfly, http://localhost:9990, http://localhost:8080",
        "openliberty, https://localhost:9443, http://localhost:9080"
    })
    void usesDefaultsOfTheServer(String type, String adminURL, String baseURL) {
        mojo.serverType = type;
        assertThat(mojo.getAdminURL()).isEqualTo(adminURL);
        assertThat(mojo.getBaseURL()).isEqualTo(baseURL);
    }

    @Test
    void configuredValuesOverrideDefaults() {
        mojo.serverType = "wildfly";
        mojo.serverAminURL = "https://example.com:9993";
        mojo.serverHttpPort = "8180";
        assertThat(mojo.getAdminURL()).isEqualTo("https://example.com:9993");
        assertThat(mojo.getBaseURL()).isEqualTo("https://example.com:8180");
    }

    @ParameterizedTest
    @CsvSource({
        "myapp, myapp.war",
        "myapp-1.0, myapp-1.0.war",
        "myapp.war, myapp.war"
    })
    void namesWildFlyDeploymentAsWebArchive(String application, String deployment) {
        assertThat(WildFlyConnector.deploymentName(application)).isEqualTo(deployment);
    }
}
