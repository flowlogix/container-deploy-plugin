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

import com.flowlogix.maven.plugins.Deployer.CommandResponse;
import com.flowlogix.maven.plugins.Deployer.CommandResult;
import com.flowlogix.maven.plugins.OpenLibertyConnector.Management;
import com.flowlogix.maven.plugins.ServerConnector.ServerLocations;
import org.apache.maven.plugin.logging.Log;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import static com.flowlogix.maven.plugins.OpenLibertyConnector.DEV_MODE_CONFIG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OpenLibertyConnectorTest {
    private static final String APPLICATION = "myapp";
    private static final String DROPIN = "myapp.war.xml";

    /**
     * Behaves the way the application manager of Liberty does when files are put into its drop-ins directory.
     */
    private final class FakeLiberty implements Management {
        private final Map<String, String> states = new ConcurrentHashMap<>();
        private final Map<String, String> dropins = new ConcurrentHashMap<>();
        private final List<String> operations = new ArrayList<>();
        private final StringBuilder log = new StringBuilder();
        private boolean failsToStart;

        @Override
        public String state(String application) {
            return states.get(application);
        }

        @Override
        public void invoke(String application, String operation) {
            operations.add(operation);
            if ("stop".equals(operation)) {
                states.put(application, "STOPPED");
            } else {
                start(application);
            }
        }

        @Override
        public void upload(String dropin, byte[] content) {
            dropins.put(dropin, new String(content, StandardCharsets.UTF_8));
            start(applicationOf(dropin));
        }

        @Override
        public void delete(String dropin) {
            dropins.remove(dropin);
            states.remove(applicationOf(dropin));
        }

        @Override
        public long logSize() {
            return log.length();
        }

        @Override
        public String log(long position) {
            return log.substring((int) position);
        }

        @Override
        public ServerLocations locations() {
            return new ServerLocations("/opt/wlp", "/opt/wlp/usr/servers/defaultServer",
                    "/opt/wlp/usr/servers/defaultServer/logs/messages.log", null);
        }

        @Override
        public void close() {
            connections--;
        }

        private void start(String application) {
            if (failsToStart) {
                states.put(application, "INSTALLED");
                log.append("""
                        [12/19/26, 10:00:00:000 EST] 00000031 com.ibm.ws.app.manager E CWWKZ0004E: \
                        An exception occurred while starting the application %s. The exception message was: broken
                        """.formatted(application));
            } else {
                states.put(application, "STARTED");
            }
        }

        private static String applicationOf(String dropin) {
            return dropin.replaceFirst("\\.war(\\.xml)?$", "");
        }
    }

    private final CommonDevMojo mojo = new CommonDevMojo() {
        @Override
        protected void run() {
        }
    };
    private final FakeLiberty liberty = new FakeLiberty();
    private final List<CommandResponse> responses = new ArrayList<>();
    private int connections;
    private boolean managed = true;
    private Optional<Path> startedServer = Optional.empty();
    private boolean running = true;
    private final OpenLibertyConnector connector = new OpenLibertyConnector(mojo, this::connect, () -> startedServer) {
        @Override
        public boolean ping() {
            return running;
        }
    };
    @TempDir
    private Path serverDirectory;
    @TempDir
    private Path explodedApplication;

    private Management connect(Duration timeout) throws IOException {
        if (!managed) {
            throw new IOException("no answer from its REST connector");
        }
        connections++;
        return liberty;
    }

    @BeforeEach
    void configure() {
        mojo.setLog(mock(Log.class));
        mojo.serverType = "openliberty";
        mojo.adminUser = "admin";
        mojo.adminPassword = "admin";
        mojo.startTimeout = 2;
    }

    @Test
    void deploysLooseApplication() {
        assertThat(deploy()).isEqualTo(CommandResult.SUCCESS);
        assertThat(liberty.dropins.get(DROPIN))
                .contains("<dir sourceOnDisk=\"%s\" targetInArchive=\"/\"/>".formatted(explodedApplication.toAbsolutePath()));
        assertThat(liberty.state(APPLICATION)).isEqualTo("STARTED");
        assertThat(responses).singleElement().extracting(CommandResponse::statusCode).isEqualTo(ServerConnector.STATUS_OK);
        assertThat(connections).as("management connections left open").isZero();
    }

    @Test
    void configuresServerThatItStarted() throws IOException {
        Files.writeString(serverDirectory.resolve("server.env"), "keystore_password=k&y\nltpa_keys_password=ltpa\n");
        managed = false;
        startedServer = Optional.of(serverDirectory);
        connector.serverStarted();
        assertThat(serverDirectory.resolve(DEV_MODE_CONFIG)).content()
                .contains("restConnector-2.0", "localConnector-1.0", "<user name=\"admin\" password=\"admin\"/>",
                        "<writeDir>${server.config.dir}/dropins</writeDir>", "updateTrigger=\"mbean\"",
                        "<keyStore id=\"defaultKeyStore\" password=\"k&amp;y\"/>", "<ltpa keysPassword=\"ltpa\"/>");
    }

    @Test
    void leavesServerThatIsManagedAlready() {
        startedServer = Optional.of(serverDirectory);
        connector.serverStarted();
        assertThat(serverDirectory.resolve(DEV_MODE_CONFIG)).doesNotExist();
        assertThat(connections).as("management connections left open").isZero();
    }

    @Test
    void doesNotLookForServerThatItDidNotStart() {
        managed = false;
        connector.serverStarted();
        assertThat(serverDirectory).isEmptyDirectory();
    }

    @Test
    void tellsHowToConfigureServerThatIsNotManaged() {
        managed = false;
        assertThat(deploy()).isEqualTo(CommandResult.ERROR);
        assertThat(responses).singleElement().extracting(CommandResponse::body).asString()
                .contains(mojo.getAdminURL(), "no answer from its REST connector", "restConnector-2.0")
                .doesNotContain("localConnector-1.0");
        assertThat(connector.locations()).isNull();
    }

    @Test
    void reportsApplicationThatFailsToStart() {
        liberty.failsToStart = true;
        assertThat(deploy()).isEqualTo(CommandResult.ERROR);
        assertThat(responses).singleElement().satisfies(response -> {
            assertThat(response.statusCode()).isEqualTo(ServerConnector.STATUS_FAILED);
            assertThat(response.body()).startsWith("CWWKZ0004E").contains(APPLICATION).contains("broken");
        });
    }

    @Test
    void redeployRecoversFromFailure() {
        liberty.failsToStart = true;
        deploy();
        liberty.failsToStart = false;
        assertThat(deploy()).as("errors of the previous deployment are not reported again")
                .isEqualTo(CommandResult.SUCCESS);
    }

    @Test
    void undeployRemovesApplication() {
        deploy();
        assertThat(connector.undeploy(APPLICATION, this::respond)).isEqualTo(CommandResult.SUCCESS);
        assertThat(liberty.dropins).isEmpty();
        assertThat(liberty.state(APPLICATION)).isNull();
    }

    @Test
    void undeployFailsWithoutApplication() {
        assertThat(connector.undeploy(APPLICATION, this::respond)).isEqualTo(CommandResult.ERROR);
        assertThat(responses).singleElement().extracting(CommandResponse::body).asString().contains("not deployed");
    }

    @Test
    void disablesAndEnablesApplication() {
        deploy();
        assertThat(connector.disable(APPLICATION, this::respond)).isEqualTo(CommandResult.SUCCESS);
        assertThat(liberty.state(APPLICATION)).isEqualTo("STOPPED");
        assertThat(connector.enable(APPLICATION, this::respond)).isEqualTo(CommandResult.SUCCESS);
        assertThat(liberty.state(APPLICATION)).isEqualTo("STARTED");
        assertThat(liberty.operations).containsExactly("stop", "start");
    }

    @Test
    void enableLeavesStartedApplicationAlone() {
        deploy();
        assertThat(connector.enable(APPLICATION, this::respond)).isEqualTo(CommandResult.SUCCESS);
        assertThat(liberty.operations).isEmpty();
    }

    @Test
    void enableReportsApplicationThatFailsToStart() {
        deploy();
        connector.disable(APPLICATION, this::respond);
        liberty.failsToStart = true;
        assertThat(connector.enable(APPLICATION, this::respond)).isEqualTo(CommandResult.ERROR);
    }

    @Test
    void removesLiveReloadHelper() {
        liberty.upload("flowlogix-livereload.war", new byte[0]);
        assertThat(connector.undeployLiveReloadHelper(this::respond)).isEqualTo(CommandResult.SUCCESS);
        assertThat(liberty.dropins).isEmpty();
        assertThat(connector.undeployLiveReloadHelper(this::respond)).as("nothing to remove")
                .isEqualTo(CommandResult.SUCCESS);
    }

    @Test
    void requiresRunningServer() {
        running = false;
        assertThat(deploy()).isEqualTo(CommandResult.NO_CONNECTION);
        assertThat(connector.restart(this::respond)).isEqualTo(CommandResult.NO_CONNECTION);
        assertThat(connector.locations()).isNull();
        assertThat(liberty.dropins).isEmpty();
    }

    @Test
    void findsDirectoryOfServerFromItsStartCommand() throws IOException {
        Path installation = serverDirectory.resolve("wlp");
        Path defaultServer = Files.createDirectories(installation.resolve("usr/servers/defaultServer"));
        Path named = Files.createDirectories(installation.resolve("usr/servers/mine"));
        String executable = installation.resolve("bin/server").toString();
        assertThat(OpenLibertyConnector.serverDirectory(executable, List.of("start"))).hasValue(defaultServer);
        assertThat(OpenLibertyConnector.serverDirectory(executable, List.of("start", "mine"))).hasValue(named);
        assertThat(OpenLibertyConnector.serverDirectory(executable, List.of("start", "missing"))).isEmpty();
        assertThat(OpenLibertyConnector.serverDirectory(installation.resolve("server").toString(), List.of())).isEmpty();
        assertThat(OpenLibertyConnector.serverDirectory(null, List.of())).isEmpty();
    }

    @Test
    void findsErrorsOfTheApplicationOnly() {
        String log = """
                [12/19/26, 10:00:00:000 EST] 0000002a com.ibm.ws.app.manager A CWWKZ0001I: Application myapp started.
                [12/19/26, 10:00:01:000 EST] 0000002b com.ibm.ws.app.manager E CWWKZ0004E: An exception occurred \
                while starting the application other. The exception message was: not mine
                [12/19/26, 10:00:02:000 EST] 0000002c com.ibm.ws.app.manager E CWWKZ0002E: An exception occurred \
                while starting the application myapp. The exception message was: mine
                [12/19/26, 10:00:03:000 EST] 0000002d com.ibm.ws.webcontainer E SRVE0283E: Exception in myapp
                """;
        assertThat(OpenLibertyConnector.applicationErrors(APPLICATION, log))
                .hasValue("CWWKZ0002E: An exception occurred while starting the application myapp. "
                        + "The exception message was: mine");
        assertThat(OpenLibertyConnector.applicationErrors("myap", log)).isEmpty();
        assertThat(OpenLibertyConnector.applicationErrors(APPLICATION, "")).isEmpty();
    }

    private CommandResult deploy() {
        responses.clear();
        return connector.deploy(APPLICATION, explodedApplication, null, this::respond);
    }

    private void respond(String command, CommandResponse response) {
        responses.add(response);
    }
}
