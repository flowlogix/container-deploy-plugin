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
import com.flowlogix.plugins.common.LiveReloadProtocol;
import com.flowlogix.plugins.common.OpenLiberty;
import lombok.SneakyThrows;
import org.apache.commons.lang3.Strings;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.jspecify.annotations.Nullable;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import static org.apache.commons.text.StringEscapeUtils.escapeXml10;

/**
 * Open Liberty, through its REST connector, which is what Liberty has in place of an administration port.
 * <p>
 * The exploded web application is deployed from where it is, as a loose application,
 * which is uploaded to the drop-ins directory of the server. The server is asked where it is, and is never looked for.
 * <p>
 * A server has no management interface until it is configured to have one. The plugin does that
 * for a server that it starts, and leaves any other server alone, which then has to be configured by its owner.
 * The configuration also hands the control over application updates to the plugin, so that an application restarts
 * when the plugin says so instead of whenever Liberty notices a changed file.
 */
class OpenLibertyConnector implements ServerConnector {
    static final String DEV_MODE_CONFIG = "configDropins/overrides/flowlogix-dev-mode.xml";
    /**
     * What the managed container of Arquillian connects with,
     * which only works for a server in a directory that Arquillian is told about.
     */
    static final String ARQUILLIAN_FEATURE = """
                <featureManager>
                    <feature>localConnector-1.0</feature>
                </featureManager>
            """;
    static final String LOOSE_APPLICATION_SUFFIX = ".war.xml";
    static final String ARCHIVE_SUFFIX = ".war";
    static final String STATE_STARTED = "STARTED";
    static final String STATE_STARTING = "STARTING";
    static final String STATE_STOPPING = "STOPPING";
    private static final String DEPLOY = "deploy";
    private static final Duration PING_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration START_GRACE_PERIOD = Duration.ofSeconds(5);
    // application manager errors, for example CWWKZ0004E: An exception occurred while starting the application
    private static final Pattern APPLICATION_ERROR = Pattern.compile("\\bCWWKZ\\d{4}E\\b");

    /**
     * What the connector needs from the management interface of a running server.
     */
    interface Management extends AutoCloseable {
        /**
         * Reads the state of an application.
         *
         * @return {@code null} if the server does not know the application
         */
        @Nullable String state(String application) throws IOException;

        /**
         * Starts or stops an application, without waiting for it.
         *
         * @param operation {@code start} or {@code stop}
         */
        void invoke(String application, String operation) throws IOException;

        /**
         * Puts a file into the drop-ins directory of the server, which deploys it.
         */
        void upload(String dropin, byte[] content) throws IOException;

        /**
         * Removes a file from the drop-ins directory of the server, which undeploys it. Not an error if it is not there.
         */
        void delete(String dropin) throws IOException;

        long logSize() throws IOException;

        /**
         * Reads the log of the server from a position in it.
         */
        String log(long position) throws IOException;

        ServerLocations locations() throws IOException;

        @Override
        void close() throws IOException;
    }

    interface ManagementFactory {
        Management connect(Duration timeout) throws IOException;
    }

    private final CommonDevMojo mojo;
    private final ManagementFactory managementFactory;
    private final Supplier<Optional<Path>> startedServerDirectory;

    OpenLibertyConnector(CommonDevMojo mojo) {
        this(mojo, timeout -> OpenLibertyRest.connect(URI.create(mojo.getAdminURL()),
                        mojo.adminUser, mojo.adminPassword, timeout),
                () -> serverDirectory(mojo.startExecutable(), mojo.startArguments()));
    }

    OpenLibertyConnector(CommonDevMojo mojo, ManagementFactory managementFactory,
                         Supplier<Optional<Path>> startedServerDirectory) {
        this.mojo = mojo;
        this.managementFactory = managementFactory;
        this.startedServerDirectory = startedServerDirectory;
    }

    @Override
    @SneakyThrows(InterruptedException.class)
    public boolean ping() {
        try {
            HttpClient.newBuilder().connectTimeout(PING_TIMEOUT).build().send(HttpRequest.newBuilder()
                    .uri(URI.create(mojo.getBaseURL())).timeout(PING_TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.discarding());
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Gives the server that the plugin started a management interface, if it does not have one.
     * Liberty applies the configuration to the running server.
     */
    @Override
    public void serverStarted() {
        try {
            try (var management = managementFactory.connect(Duration.ZERO)) {
                return;
            } catch (IOException e) {
                mojo.getLog().debug("Open Liberty management is not available yet: " + e.getMessage());
            }
            Optional<Path> serverDirectory = startedServerDirectory.get();
            if (serverDirectory.isEmpty()) {
                mojo.getLog().warn(notConfigured("the directory of the server that was started is not known"));
                return;
            }
            Path config = serverDirectory.get().resolve(DEV_MODE_CONFIG);
            Files.createDirectories(config.getParent());
            Files.writeString(config, managementConfig(mojo.adminUser, mojo.adminPassword,
                    ARQUILLIAN_FEATURE + generatedPasswords(serverDirectory.get())));
            mojo.getLog().info("Configured Open Liberty for dev mode: " + config);
            try (var management = managementFactory.connect(mojo.getStartTimeout())) {
                mojo.getLog().debug("Open Liberty management is available");
            }
        } catch (IOException e) {
            mojo.getLog().warn("Open Liberty management is not available: " + e.getMessage());
        }
    }

    @Override
    public CommandResult enable(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return execute("enable", responseCallback, management -> {
            String state = management.state(application);
            if (state == null) {
                throw new IOException("Application %s is not deployed".formatted(application));
            }
            if (!STATE_STARTED.equals(state)) {
                long logPosition = management.logSize();
                management.invoke(application, "start");
                awaitStarted(management, application, logPosition);
            }
        });
    }

    @Override
    public CommandResult disable(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return execute("disable", responseCallback, management -> {
            if (management.state(application) == null) {
                throw new IOException("Application %s is not deployed".formatted(application));
            }
            management.invoke(application, "stop");
            await(STOP_TIMEOUT, () -> !Strings.CS.equalsAny(management.state(application), STATE_STARTED, STATE_STOPPING),
                    "Application %s did not stop".formatted(application));
        });
    }

    @Override
    public CommandResult deploy(String application, Path directory, @Nullable Integer cacheTTL,
                                BiConsumer<String, CommandResponse> responseCallback) {
        return execute(DEPLOY, responseCallback, management -> {
            String looseApplication = application + LOOSE_APPLICATION_SUFFIX;
            remove(management, application, looseApplication);
            long logPosition = management.logSize();
            // a description of where the content of an archive is, which Liberty then uses in place
            management.upload(looseApplication, """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <archive>
                        <dir sourceOnDisk="%s" targetInArchive="/"/>
                    </archive>
                    """.formatted(escapeXml10(directory.toAbsolutePath().toString())).getBytes(StandardCharsets.UTF_8));
            awaitStarted(management, application, logPosition);
        });
    }

    @Override
    public CommandResult undeploy(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return execute("undeploy", responseCallback, management -> {
            if (management.state(application) == null) {
                throw new IOException("Application %s is not deployed".formatted(application));
            }
            remove(management, application, application + LOOSE_APPLICATION_SUFFIX);
        });
    }

    @Override
    public CommandResult deployLiveReloadHelper(String version, List<String> additionalRepositories,
                                                BiConsumer<String, CommandResponse> responseCallback) {
        return execute(DEPLOY, responseCallback, management -> {
            String archive = LiveReloadProtocol.CONTEXT_ROOT + ARCHIVE_SUFFIX;
            remove(management, LiveReloadProtocol.CONTEXT_ROOT, archive);
            management.upload(archive, Files.readAllBytes(mojo.resolveLiveReloadHelper(version, additionalRepositories)));
        });
    }

    @Override
    public CommandResult undeployLiveReloadHelper(BiConsumer<String, CommandResponse> responseCallback) {
        return execute("undeploy", responseCallback, management ->
                remove(management, LiveReloadProtocol.CONTEXT_ROOT, LiveReloadProtocol.CONTEXT_ROOT + ARCHIVE_SUFFIX));
    }

    /**
     * Liberty cannot restart itself, so the server is stopped and started the way the project is configured to.
     */
    @Override
    public CommandResult restart(BiConsumer<String, CommandResponse> responseCallback) {
        if (!ping()) {
            responseCallback.accept("restart", null);
            return CommandResult.NO_CONNECTION;
        }
        if (mojo.stopAppServer() && mojo.startAppServer()) {
            responseCallback.accept("restart", new CommandResponse(STATUS_OK, ""));
            return CommandResult.SUCCESS;
        }
        responseCallback.accept("restart", new CommandResponse(STATUS_FAILED, "Failed to restart Open Liberty"));
        return CommandResult.ERROR;
    }

    /**
     * The running server says where it is, so this is right for any server, not only one that the build unpacked.
     */
    @Override
    public @Nullable ServerLocations locations() {
        if (!ping()) {
            return null;
        }
        try (var management = managementFactory.connect(CONNECT_TIMEOUT)) {
            return management.locations();
        } catch (IOException e) {
            mojo.getLog().warn(notConfigured(e.getMessage()));
            return null;
        }
    }

    private interface ManagementAction {
        void run(Management management) throws IOException, ArtifactResolutionException;
    }

    private CommandResult execute(String command, BiConsumer<String, CommandResponse> responseCallback,
                                  ManagementAction action) {
        if (!ping()) {
            responseCallback.accept(command, new CommandResponse(0, "Open Liberty is not running"));
            return CommandResult.NO_CONNECTION;
        }
        Management management;
        try {
            management = managementFactory.connect(CONNECT_TIMEOUT);
        } catch (IOException e) {
            responseCallback.accept(command, new CommandResponse(STATUS_FAILED, notConfigured(e.getMessage())));
            return CommandResult.ERROR;
        }
        try (management) {
            action.run(management);
        } catch (IOException | ArtifactResolutionException e) {
            responseCallback.accept(command, new CommandResponse(STATUS_FAILED, e.getMessage()));
            return CommandResult.ERROR;
        }
        responseCallback.accept(command, new CommandResponse(STATUS_OK, ""));
        return CommandResult.SUCCESS;
    }

    private String notConfigured(@Nullable String reason) {
        return "Cannot manage Open Liberty at %s: %s. A server that this plugin did not start needs this configuration:%n%s"
                .formatted(mojo.getAdminURL(), reason, managementConfig(mojo.adminUser, mojo.adminPassword, ""));
    }

    private void remove(Management management, String application, String dropin) throws IOException {
        management.delete(dropin);
        await(STOP_TIMEOUT, () -> management.state(application) == null,
                "Application %s was not removed".formatted(application));
    }

    /**
     * An application that fails to start goes back to its initial state, which is where one that is about to start is too.
     * The server log tells them apart at once. If it cannot be read, an application that does not start in a while is failed.
     */
    private void awaitStarted(Management management, String application, long logPosition) throws IOException {
        long started = System.nanoTime();
        await(mojo.getStartTimeout(), () -> {
            String state = management.state(application);
            if (Strings.CS.equalsAny(state, STATE_STARTED, STATE_STARTING)) {
                return STATE_STARTED.equals(state);
            }
            Optional<String> errors = applicationErrors(application, management.log(logPosition));
            if (errors.isPresent() || System.nanoTime() - started > START_GRACE_PERIOD.toNanos()) {
                throw new IOException(errors.orElseGet(() -> "Application %s did not start, see the log of the server"
                        .formatted(application)));
            }
            return false;
        }, "Application %s did not start in %d seconds".formatted(application, mojo.getStartTimeout().toSeconds()));
    }

    static Optional<String> applicationErrors(String application, String log) {
        Predicate<String> mentionsApplication = Pattern.compile("\\b%s\\b".formatted(Pattern.quote(application)))
                .asPredicate();
        return Optional.of(log.lines()
                        .filter(APPLICATION_ERROR.asPredicate().and(mentionsApplication))
                        .map(line -> line.substring(APPLICATION_ERROR.matcher(line).results()
                                .findFirst().orElseThrow().start()))
                        .collect(Collectors.joining(System.lineSeparator())))
                .filter(errors -> !errors.isEmpty());
    }

    private static void await(Duration timeout, Condition<IOException> condition, String timeoutMessage)
            throws IOException {
        if (!ServerConnector.await(timeout, condition)) {
            throw new IOException(timeoutMessage);
        }
    }

    /**
     * Directory of the server that a start command is for, which is {@code <installation>/usr/servers/<name>}
     * when the command is {@code <installation>/bin/server start <name>}.
     *
     * @return empty when the command is not the one of Liberty, or the server does not exist
     */
    static Optional<Path> serverDirectory(@Nullable String executable, List<String> arguments) {
        return Optional.ofNullable(executable)
                .map(command -> Path.of(command).toAbsolutePath().getParent())
                .filter(bin -> bin.endsWith("bin")).map(Path::getParent)
                .map(installation -> installation.resolve(Path.of("usr", "servers",
                        arguments.size() > 1 ? arguments.get(1) : OpenLiberty.DEFAULT_SERVER)))
                .filter(Files::isDirectory);
    }

    /**
     * Configuration that gives a server its management interface.
     *
     * @param additions what only a server that this plugin started is given
     */
    static String managementConfig(String user, String password, String additions) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <!-- For the Flow Logix container-deploy-plugin to deploy to this server, and reload its applications -->
                <server>
                    <featureManager>
                        %s
                    </featureManager>
                    <basicRegistry id="basic">
                        <user name="%s" password="%s"/>
                    </basicRegistry>
                    <administrator-role>
                        <user>%s</user>
                    </administrator-role>
                    %s
                    <applicationMonitor updateTrigger="mbean"/>
                %s</server>
                """.formatted(OpenLiberty.REST_CONNECTOR_FEATURE, escapeXml10(user), escapeXml10(password), escapeXml10(user),
                        OpenLiberty.REMOTE_FILE_ACCESS, additions);
    }

    /**
     * Liberty generates passwords for its keys into {@code server.env} when it creates a server,
     * which is too late for the start that created it, so that start has neither HTTPS nor logins.
     * Repeating them in the configuration gives both to the server while it is running.
     */
    static String generatedPasswords(Path serverDirectory) throws IOException {
        Path environment = serverDirectory.resolve("server.env");
        if (!Files.exists(environment)) {
            return "";
        }
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(environment)) {
            properties.load(reader);
        }
        return element("keyStore id=\"defaultKeyStore\" password", properties.getProperty("keystore_password"))
                + element("ltpa keysPassword", properties.getProperty("ltpa_keys_password"));
    }

    private static String element(String nameAndAttribute, @Nullable String value) {
        return value == null ? "" : "    <%s=\"%s\"/>%n".formatted(nameAndAttribute, escapeXml10(value));
    }
}
