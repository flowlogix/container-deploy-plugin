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

import com.flowlogix.plugins.common.ReloadStatus;
import com.flowlogix.plugins.common.LiveReloadProtocol;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.experimental.Delegate;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.function.BiConsumer;

/**
 * Commands of the {@link ServerConnector} of the configured server type,
 * together with what is the same for all servers: reloading the browser and reporting what failed.
 */
@RequiredArgsConstructor
class Deployer {
    enum CommandResult {
        NO_CONNECTION, NOT_DELIVERED, ERROR, SUCCESS
    }

    record CommandResponse(int statusCode, String body) { }

    @Delegate
    private final CommonDevMojo mojo;

    /**
     * The server of the configured type, which is not known before the mojo is configured.
     */
    @Delegate
    private ServerConnector connector() {
        return mojo.getConnector();
    }

    @SneakyThrows(InterruptedException.class)
    @SuppressWarnings("checkstyle:MagicNumber")
    boolean pingWebsite(String applicationUrl) {
        HttpResponse<Void> response;
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(applicationUrl))
                    .GET()
                    .build();
            response = client.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            return false;
        }
        return response.statusCode() != 404 && response.statusCode() != 500;
    }

    @SuppressWarnings("checkstyle:MagicNumber")
    @SneakyThrows({IOException.class, InterruptedException.class})
    public CommandResult sendReloadCommand(String baseURL, String applicationName, ReloadStatus status,
            @NonNull BiConsumer<String, CommandResponse> responseCallback) {
        HttpResponse<String> response;
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("%s/%s%s/%s?status=%s".formatted(baseURL,
                            LiveReloadProtocol.CONTEXT_ROOT, LiveReloadProtocol.RELOAD_PATH,
                            applicationName, status.getDescription())))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (ConnectException e) {
            responseCallback.accept(status.name(), null);
            return CommandResult.NO_CONNECTION;
        }
        responseCallback.accept("<%s>".formatted(status.name().toLowerCase()),
                new CommandResponse(response.statusCode(), response.body()));
        return reloadCommandResult(response.statusCode());
    }

    @SuppressWarnings("checkstyle:MagicNumber")
    static CommandResult reloadCommandResult(int statusCode) {
        return switch (statusCode) {
            case 200 -> CommandResult.SUCCESS;
            case 417 -> CommandResult.NOT_DELIVERED;
            default -> CommandResult.ERROR;
        };
    }

    @SuppressWarnings("checkstyle:MagicNumber")
    void printResponse(String command, CommandResponse response) {
        if (response == null) {
            getLog().warn("Failed to connect to server at %s. Is it running?"
                    .formatted(mojo.getAdminURL()));
            return;
        }
        if (response.statusCode() == 417) {
            getLog().warn("Command %s did not reach a browser: %s".formatted(command, response.body()));
        } else if (response.statusCode() != 200 && response.statusCode() != 0) {
            getLog().error("Command %s failed with response code %d".formatted(command, response.statusCode()));
            getLog().error("Response body: %s".formatted(response.body()));
        }
    }
}
