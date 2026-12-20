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
import lombok.RequiredArgsConstructor;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.jboss.as.controller.client.ModelControllerClient;
import org.jboss.as.controller.client.helpers.Operations;
import org.jboss.dmr.ModelNode;
import org.jspecify.annotations.Nullable;
import org.wildfly.plugin.tools.Deployment;
import org.wildfly.plugin.tools.DeploymentManager;
import org.wildfly.plugin.tools.DeploymentResult;
import org.wildfly.plugin.tools.SimpleDeploymentDescription;
import org.wildfly.plugin.tools.UndeployDescription;
import org.wildfly.plugin.tools.server.ServerManager;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import static com.flowlogix.maven.plugins.DevModeMojo.FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME;

/**
 * WildFly, through its management interface.
 * <p>
 * The native management protocol authenticates a client that runs on the same machine as the server
 * without a management user, which is what {@code jboss-cli} relies on too.
 * The exploded web application is deployed from where it is, as an unmanaged deployment.
 */
@RequiredArgsConstructor
class WildFlyConnector implements ServerConnector {
    static final String ARCHIVE_SUFFIX = ".war";
    // version banners of the management client are of no interest in the build log,
    // references are kept because loggers are otherwise garbage collected together with their level
    private static final List<Logger> QUIET_LOGGERS = Stream.of(
                    "org.jboss.remoting", "org.xnio", "org.wildfly.security", "org.jboss.threads")
            .map(Logger::getLogger).peek(logger -> logger.setLevel(Level.WARNING)).toList();

    private final CommonDevMojo mojo;

    private interface DeploymentAction {
        DeploymentResult run(DeploymentManager deployments) throws IOException, ArtifactResolutionException;
    }

    @Override
    public boolean ping() {
        try (var client = client()) {
            return ServerManager.builder().client(client).standalone().isRunning();
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public CommandResult enable(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return execute("enable", responseCallback, deployments ->
                deployments.deployToRuntime(SimpleDeploymentDescription.of(deploymentName(application))));
    }

    @Override
    public CommandResult disable(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return execute("disable", responseCallback, deployments -> deployments.undeploy(
                UndeployDescription.of(deploymentName(application)).setFailOnMissing(true).setRemoveContent(false)));
    }

    @Override
    public CommandResult deploy(String application, Path directory, @Nullable Integer cacheTTL,
                                BiConsumer<String, CommandResponse> responseCallback) {
        return execute("deploy", responseCallback, deployments ->
                deployments.forceDeploy(Deployment.local(directory).setName(deploymentName(application))));
    }

    @Override
    public CommandResult undeploy(String application, BiConsumer<String, CommandResponse> responseCallback) {
        return execute("undeploy", responseCallback, deployments ->
                deployments.undeploy(UndeployDescription.of(deploymentName(application)).setFailOnMissing(true)));
    }

    @Override
    public CommandResult deployLiveReloadHelper(String version, List<String> additionalRepositories,
                                                BiConsumer<String, CommandResponse> responseCallback) {
        return execute("deploy", responseCallback, deployments -> {
            try (var helper = Deployment.of(mojo.resolveLiveReloadHelper(version, additionalRepositories))) {
                return deployments.forceDeploy(helper.setName(deploymentName(FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME))
                        .setRuntimeName(deploymentName(LiveReloadProtocol.CONTEXT_ROOT)));
            }
        });
    }

    @Override
    public CommandResult undeployLiveReloadHelper(BiConsumer<String, CommandResponse> responseCallback) {
        return undeploy(FLOWLOGIX_LIVERELOAD_HELPER_APP_NAME, responseCallback);
    }

    @Override
    public CommandResult restart(BiConsumer<String, CommandResponse> responseCallback) {
        try (var client = client()) {
            ModelNode response = client.execute(Operations.createOperation("reload"));
            return report("restart", responseCallback, Operations.isSuccessfulOutcome(response)
                    ? null : Operations.getFailureDescription(response).asString());
        } catch (IOException e) {
            responseCallback.accept("restart", new CommandResponse(0, e.getMessage()));
            return CommandResult.NO_CONNECTION;
        }
    }

    @Override
    public @Nullable ServerLocations locations() {
        try (var client = client()) {
            ModelNode operation = Operations.createReadResourceOperation(
                    Operations.createAddress("core-service", "server-environment"));
            operation.get("include-runtime").set(true);
            ModelNode response = client.execute(operation);
            if (!Operations.isSuccessfulOutcome(response)) {
                return null;
            }
            ModelNode environment = Operations.readResult(response);
            return new ServerLocations(environment.get("home-dir").asString(), environment.get("base-dir").asString(),
                    "%s/server.log".formatted(environment.get("log-dir").asString()), null);
        } catch (IOException e) {
            return null;
        }
    }

    private CommandResult execute(String command, BiConsumer<String, CommandResponse> responseCallback,
                                  DeploymentAction action) {
        try (var client = client()) {
            DeploymentResult result = action.run(DeploymentManager.create(client));
            return report(command, responseCallback, result.successful() ? null : result.getFailureMessage());
        } catch (IOException e) {
            responseCallback.accept(command, new CommandResponse(0, e.getMessage()));
            return CommandResult.NO_CONNECTION;
        } catch (ArtifactResolutionException e) {
            return report(command, responseCallback, e.getMessage());
        }
    }

    private static CommandResult report(String command, BiConsumer<String, CommandResponse> responseCallback,
                                        @Nullable String failure) {
        responseCallback.accept(command, new CommandResponse(failure == null ? STATUS_OK : STATUS_FAILED,
                failure == null ? "" : failure));
        return failure == null ? CommandResult.SUCCESS : CommandResult.ERROR;
    }

    private ModelControllerClient client() throws IOException {
        URI adminURL = URI.create(mojo.getAdminURL());
        return ModelControllerClient.Factory.create(
                "https".equalsIgnoreCase(adminURL.getScheme()) ? "remote+https" : "remote+http",
                adminURL.getHost(), adminURL.getPort());
    }

    /**
     * WildFly derives the deployment type and the context root from the name of the deployment.
     */
    static String deploymentName(String application) {
        return application.endsWith(ARCHIVE_SUFFIX) ? application : application + ARCHIVE_SUFFIX;
    }
}
