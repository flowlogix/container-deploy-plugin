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
import org.apache.commons.lang3.function.FailableBooleanSupplier;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.jspecify.annotations.Nullable;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Operations that each application server family implements in its own way.
 * <p>
 * Every operation reports its outcome to the callback as well as returning it, with status code 200
 * on success, so that {@link Deployer#printResponse(String, CommandResponse)} can be used for all servers.
 */
interface ServerConnector {
    /**
     * Status code that is reported to the callback when an operation succeeds.
     */
    int STATUS_OK = 200;
    /**
     * Status code that is reported to the callback when the server rejects an operation.
     */
    int STATUS_FAILED = -1;
    /**
     * Status code that is reported to the callback when the server cannot be reached.
     */
    int STATUS_NO_CONNECTION = 0;
    /**
     * What a web application archive, and a deployment that is named after one, ends with.
     */
    String ARCHIVE_SUFFIX = ".war";

    /**
     * How often a server is asked for what it does not tell about by itself.
     */
    Duration POLL_INTERVAL = Duration.ofMillis(250);

    /**
     * Waits for a server that does not tell when it is done, which is the only place where anything is polled.
     *
     * @param condition true once the server is done with what it was asked to do
     * @return whether the condition became true in time
     */
    static <E extends Exception> boolean await(Duration timeout, FailableBooleanSupplier<E> condition) throws E {
        try {
            Awaitility.await().pollInSameThread().pollDelay(Duration.ZERO).pollInterval(POLL_INTERVAL)
                    .atMost(timeout).until(condition::getAsBoolean);
            return true;
        } catch (ConditionTimeoutException e) {
            return false;
        }
    }

    /**
     * Reports the outcome of an operation that reached the server.
     *
     * @param failure what the server said went wrong, {@code null} if nothing did
     */
    static CommandResult report(String command, BiConsumer<String, CommandResponse> responseCallback,
                                @Nullable String failure) {
        responseCallback.accept(command, new CommandResponse(failure == null ? STATUS_OK : STATUS_FAILED,
                failure == null ? "" : failure));
        return failure == null ? CommandResult.SUCCESS : CommandResult.ERROR;
    }

    /**
     * Reports an operation that did not reach the server.
     */
    static CommandResult noConnection(String command, BiConsumer<String, CommandResponse> responseCallback,
                                      @Nullable String reason) {
        responseCallback.accept(command, new CommandResponse(STATUS_NO_CONNECTION, reason));
        return CommandResult.NO_CONNECTION;
    }

    /**
     * Where the server keeps what the user may need to look at.
     *
     * @param serverRoot installation directory of the server
     * @param instanceRoot directory of the domain or server instance
     * @param logFile log file of the server
     * @param sharedLibraries directory for libraries that are shared by all web applications,
     *                        {@code null} if the server does not have one
     */
    record ServerLocations(String serverRoot, String instanceRoot, String logFile, @Nullable String sharedLibraries) { }

    /**
     * Checks whether the server is running and ready to accept commands.
     */
    boolean ping();

    /**
     * Starts an application that is already deployed.
     */
    CommandResult enable(String application, BiConsumer<String, CommandResponse> responseCallback);

    /**
     * Stops an application, keeping it deployed.
     */
    CommandResult disable(String application, BiConsumer<String, CommandResponse> responseCallback);

    /**
     * Deploys an exploded web application from where it is, without copying it.
     *
     * @param cacheTTL static resource cache time to live, {@code null} for the server default, ignored if not supported
     */
    CommandResult deploy(String application, Path directory, @Nullable Integer cacheTTL,
                         BiConsumer<String, CommandResponse> responseCallback);

    CommandResult undeploy(String application, BiConsumer<String, CommandResponse> responseCallback);

    /**
     * Deploys the LiveReload helper application at the {@code flowlogix-livereload} context root.
     */
    CommandResult deployLiveReloadHelper(String version, List<String> additionalRepositories,
                                         BiConsumer<String, CommandResponse> responseCallback);

    CommandResult undeployLiveReloadHelper(BiConsumer<String, CommandResponse> responseCallback);

    /**
     * Restarts the server, without waiting for it to come back.
     */
    CommandResult restart(BiConsumer<String, CommandResponse> responseCallback);

    /**
     * Asks the server where it keeps its files.
     *
     * @return {@code null} if the server cannot be reached
     */
    @Nullable ServerLocations locations();

    /**
     * Waits for a server whose start command returns before the server is ready, which most do not.
     *
     * @return whether the server is ready
     */
    default boolean awaitStart(Duration timeout) {
        return true;
    }

    /**
     * Called after the plugin started the server, when it is {@link #ping() ready}.
     */
    default void serverStarted() { }
}
