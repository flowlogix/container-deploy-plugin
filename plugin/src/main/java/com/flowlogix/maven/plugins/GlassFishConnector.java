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
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import jakarta.json.bind.JsonbBuilder;
import jakarta.json.bind.annotation.JsonbProperty;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.jspecify.annotations.Nullable;
import java.io.IOException;
import java.io.StringReader;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import static com.flowlogix.maven.plugins.DevModeMojo.FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME;

/**
 * Payara and GlassFish, through the REST interface of their administration commands.
 */
@RequiredArgsConstructor
class GlassFishConnector implements ServerConnector {
    /**
     *  Key for default parameter, which is the file to be deployed, enabled, disabled or undeployed.
     */
    static final String DEFAULT = "DEFAULT";
    private static final int STATUS_NOT_FOUND = 404;
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    public record AdminCommandResult(
            String message,
            String command,
            String exit_code,
            ServerLocationProperties properties
    ) {
        public record ServerLocationProperties(
                @JsonbProperty("Restart-Required") String restartRequired,
                @JsonbProperty("Instance-Root") String instanceRoot,
                @JsonbProperty("Base-Root") String baseRoot,
                @JsonbProperty("Uptime") String uptime,
                @JsonbProperty("Domain-Root") String domainRoot,
                @JsonbProperty("Pid") String pid,
                @JsonbProperty("Config-Dir") String configDir
        ) { }
    }

    private final CommonDevMojo mojo;

    @Override
    public boolean ping() {
        return sendCommand("ping", Map.of(), (a, b) -> { }) != CommandResult.NO_CONNECTION;
    }

    @Override
    public CommandResult enable(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return sendCommand("enable", Map.of(DEFAULT, application), responseCallback);
    }

    @Override
    public CommandResult disable(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return sendCommand("disable", Map.of(DEFAULT, application), responseCallback);
    }

    @Override
    public CommandResult deploy(String application, Path directory, @Nullable Integer cacheTTL,
                                BiConsumer<String, CommandResponse> responseCallback) {
        String properties = Stream.of("warlibs=%s".formatted(String.valueOf(mojo.warlibs)),
                        cacheTTL != null ? "cacheTTL=%d".formatted(cacheTTL) : null)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(":"));
        return sendCommand("deploy", Map.of(
                "name", application,
                "contextroot", application,
                "availabilityenabled", String.valueOf(mojo.availabilityenabled),
                "keepstate", String.valueOf(mojo.keepstate),
                "force", String.valueOf(mojo.force),
                "properties", properties,
                DEFAULT, directory.toString()
        ), responseCallback);
    }

    @Override
    public CommandResult undeploy(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return sendCommand("undeploy", Map.of(DEFAULT, application), responseCallback);
    }

    /**
     * Payara downloads the helper itself. GlassFish does not know how to,
     * so there it is deployed from the local repository of this machine, where the server has to be too.
     */
    @Override
    public CommandResult deployLiveReloadHelper(String version, List<String> additionalRepositories,
                                                BiConsumer<String, CommandResponse> responseCallback) {
        var payaraOnly = new AtomicBoolean();
        CommandResult result = sendCommand("deploy-remote-archive", Map.of(
                "name", FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME,
                "force", Boolean.TRUE.toString(),
                "contextroot", LiveReloadProtocol.CONTEXT_ROOT,
                "additionalRepositories", String.join(",", additionalRepositories),
                DEFAULT, "%s:%s:%s".formatted(CommonDevMojo.LIVERELOAD_GROUP_ID,
                        CommonDevMojo.LIVERELOAD_ARTIFACT_ID, version)), (command, response) -> {
            payaraOnly.set(response.statusCode() == STATUS_NOT_FOUND);
            if (!payaraOnly.get()) {
                responseCallback.accept(command, response);
            }
        });
        if (!payaraOnly.get()) {
            return result;
        }
        try {
            return sendCommand("deploy", Map.of(
                    "name", FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME,
                    "force", Boolean.TRUE.toString(),
                    "contextroot", LiveReloadProtocol.CONTEXT_ROOT,
                    DEFAULT, mojo.resolveLiveReloadHelper(version, additionalRepositories).toString()), responseCallback);
        } catch (ArtifactResolutionException e) {
            responseCallback.accept("deploy", new CommandResponse(STATUS_FAILED, e.getMessage()));
            return CommandResult.ERROR;
        }
    }

    @Override
    public CommandResult undeployLiveReloadHelper(BiConsumer<String, CommandResponse> responseCallback) {
        return undeploy(FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME, responseCallback);
    }

    @Override
    public CommandResult restart(BiConsumer<String, CommandResponse> responseCallback) {
        return sendCommand("restart-domain", Map.of(), responseCallback);
    }

    @Override
    public @Nullable ServerLocations locations() {
        AtomicReference<AdminCommandResult> serverLocations = new AtomicReference<>();
        return switch (sendCommand("__locations", Map.of(),
                (command, response) -> adminCommandResponse(command, response, serverLocations))) {
            case NO_CONNECTION, NOT_DELIVERED, ERROR -> null;
            case SUCCESS -> {
                var properties = serverLocations.get().properties();
                yield new ServerLocations(properties.baseRoot(), properties.instanceRoot(),
                        "%s/logs/server.log".formatted(properties.instanceRoot()),
                        "%s/lib/warlibs".formatted(properties.instanceRoot()));
            }
        };
    }

    @SuppressWarnings("checkstyle:MagicNumber")
    private void adminCommandResponse(String command, CommandResponse response,
                                      AtomicReference<AdminCommandResult> serverLocations) {
        if (response.statusCode() != STATUS_OK) {
            mojo.deployer.printResponse(command, response);
            return;
        }

        String body = response.body();
        int dataIndex = body.lastIndexOf("data:");
        if (dataIndex != -1) {
            body = body.substring(dataIndex + 5).trim();
        }
        try (var jsonb = JsonbBuilder.create();
             JsonReader reader = Json.createReader(new StringReader(body))) {
            JsonObject actionReport = reader.readObject().getJsonObject("action-report");
            if (actionReport != null) {
                serverLocations.set(jsonb.fromJson(jsonb.toJson(actionReport), AdminCommandResult.class));
            } else {
                serverLocations.set(jsonb.fromJson(response.body(), AdminCommandResult.class));
            }
        } catch (Exception e) {
            mojo.getLog().error("Failed to parse server locations response: %s - %s"
                    .formatted(e.getMessage(), response.body()));
        }
    }

    @SneakyThrows(InterruptedException.class)
    CommandResult sendCommand(String command, Map<String, String> parameters,
                              BiConsumer<String, CommandResponse> responseCallback) {
        mojo.getLog().debug("Parameters: " + parameters);
        HttpResponse<String> response;
        try {
            String formData = parameters.entrySet().stream()
                    .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                            + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                    .collect(Collectors.joining("&"));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("%s/command/%s".formatted(mojo.getAdminURL(), command)))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("X-requested-by", "cli")
                    .POST(HttpRequest.BodyPublishers.ofString(formData))
                    .build();

            response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            responseCallback.accept(command, new CommandResponse(0, e.getMessage()));
            return e instanceof ConnectException ? CommandResult.NO_CONNECTION : CommandResult.ERROR;
        }

        CommandResult result = response.statusCode() == STATUS_OK ? CommandResult.SUCCESS : CommandResult.ERROR;
        if (result == CommandResult.SUCCESS) {
            var commandResponse = new AtomicReference<AdminCommandResult>();
            adminCommandResponse(command, new CommandResponse(response.statusCode(), response.body()), commandResponse);
            if (!CommandResult.SUCCESS.name().equals(commandResponse.get().exit_code())) {
                responseCallback.accept(commandResponse.get().command(), new CommandResponse(
                        STATUS_FAILED, commandResponse.get().message()));
                return CommandResult.ERROR;
            }
        }
        responseCallback.accept(command, new CommandResponse(response.statusCode(), response.body()));
        return result;
    }
}
