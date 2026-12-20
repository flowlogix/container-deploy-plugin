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
import org.apache.commons.lang3.StringUtils;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.PluginExecution;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.BuildPluginManager;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.plugin.PluginDescriptorParsingException;
import org.apache.maven.plugin.PluginNotFoundException;
import org.apache.maven.plugin.PluginResolutionException;
import org.apache.maven.plugin.PluginParameterExpressionEvaluator;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.codehaus.plexus.component.configurator.expression.ExpressionEvaluationException;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.jspecify.annotations.Nullable;
import javax.inject.Inject;
import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.function.Consumer;
import java.util.function.Supplier;
import static org.twdata.maven.mojoexecutor.MojoExecutor.artifactId;
import static org.twdata.maven.mojoexecutor.MojoExecutor.configuration;
import static org.twdata.maven.mojoexecutor.MojoExecutor.executeMojo;
import static org.twdata.maven.mojoexecutor.MojoExecutor.executionEnvironment;
import static org.twdata.maven.mojoexecutor.MojoExecutor.goal;
import static org.twdata.maven.mojoexecutor.MojoExecutor.groupId;
import static org.twdata.maven.mojoexecutor.MojoExecutor.plugin;

/**
 * Common parameters and code for dev and redeploy mojos.
 */
abstract class CommonDevMojo extends AbstractMojo {
    /**
     * Group ID of Apache Maven Plugins.
     */
    public static final String ORG_APACHE_MAVEN_PLUGINS = "org.apache.maven.plugins";
    /**
     * Artifact ID of Maven Dependency Plugin.
     */
    public static final String MAVEN_DEPENDENCY_PLUGIN = "maven-dependency-plugin";
    /**
     * Group ID of the LiveReload helper application.
     */
    static final String LIVERELOAD_GROUP_ID = "com.flowlogix.plugins";
    /**
     * Artifact ID of the LiveReload helper application.
     */
    static final String LIVERELOAD_ARTIFACT_ID = "live-reload";
    private static final String ORG_CODEHAUS_MOJO = "org.codehaus.mojo";
    private static final String EXEC_MAVEN_PLUGIN = "exec-maven-plugin";
    private static final String START_EXECUTION = "start-domain";
    private static final String BUILD_HELPER_PLUGIN = "build-helper-maven-plugin";
    private static final String RESOLVE_MOCKITO_AGENT = "resolve-mockito-agent";
    private static final String MOCKITO_AGENT_PROPERTY = "mockito.agent";

    @Inject
    MavenProject project;

    @Inject
    MavenSession session;

    @Inject
    BuildPluginManager pluginManager;

    @Inject
    RepositorySystem repositorySystem;

    @Parameter(defaultValue = "${mojoExecution}", readonly = true)
    MojoExecution mojoExecution;

    /**
     * Type of the server: wildfly or openliberty. Payara and GlassFish need none, and can be named as well.
     */
    @Parameter(property = "server.type")
    String serverType;

    /**
     * Administration URL to connect to the Server. Defaults to the one that the type of the server uses:
     * http://localhost:4848 for Payara and GlassFish, http://localhost:9990 for WildFly,
     * https://localhost:9443 for Open Liberty, which is its HTTPS port.
     */
    @Parameter(property = "server.adminUrl")
    String serverAminURL;

    /**
     * HTTP port where the application is deployed. Defaults to the one that the type of the server uses:
     * 8080 for Payara, GlassFish and WildFly, 9080 for Open Liberty.
     */
    @Parameter(property = "server.httpPort")
    String serverHttpPort;

    /**
     * Administrator of the Open Liberty server, not used by other servers.
     * The plugin adds this user to a server that it starts.
     */
    @Parameter(defaultValue = ServerFamily.ADMIN_USER, property = "server.adminUser")
    String adminUser;

    /**
     * Password of the administrator of the Open Liberty server, not used by other servers.
     */
    @Parameter(defaultValue = ServerFamily.ADMIN_PASSWORD, property = "server.adminPassword")
    String adminPassword;

    /**
     * Seconds to wait for the server, or for an application on Open Liberty, to start.
     */
    @Parameter(defaultValue = "120", property = "server.startTimeout")
    int startTimeout;

    /**
     * Force deployment even if the server says the application is already deployed.
     */
    @Parameter(defaultValue = "false", property = "server.force")
    boolean force;

    /**
     * Whether to include libraries from server's lib/warlibs directory.
     */
    @Parameter(defaultValue = "true", property = "server.warlibs")
    boolean warlibs;

    /**
     * Whether to enable availability on the deployed application.
     */
    @Parameter(defaultValue = "true", property = "server.availabilityenabled")
    boolean availabilityenabled;

    /**
     * Whether to keep the state of the application on redeploy (secondary option to availabilityenabled).
     */
    @Parameter(defaultValue = "false", property = "server.keepstate")
    boolean keepstate;

    /**
     * Skips the goal, for use in an execution that is bound to the build lifecycle.
     */
    @Parameter(defaultValue = "false")
    boolean skip;

    final Deployer deployer = new Deployer(this);
    final Watcher watcher = new Watcher(this);

    @Getter(value = AccessLevel.PACKAGE, lazy = true)
    private final ServerType type = ServerType.of(serverType);
    @Getter(value = AccessLevel.PACKAGE, lazy = true)
    private final ServerConnector connector = getType().getConnectorFactory().apply(this);
    @Getter(value = AccessLevel.PACKAGE, lazy = true)
    private final String adminURL = StringUtils.defaultIfBlank(serverAminURL, getType().family().adminUrl());
    @Getter(value = AccessLevel.PACKAGE, lazy = true)
    private final String httpPort = StringUtils.defaultIfBlank(serverHttpPort,
            String.valueOf(getType().family().getHttpPort()));

    @Getter(lazy = true)
    private final Path explodedWarDir = Paths.get(project.getBuild().getDirectory(), project.getBuild().getFinalName());
    @Getter(lazy = true)
    private final Path srcMainDir = Paths.get(project.getBasedir().getAbsolutePath(), "src", "main");
    @Getter(lazy = true)
    private final String baseURL = computeBaseURL();
    @Getter(lazy = true)
    private final String appURL = computeApplicationURL();

    boolean callGenericMojo(String groupId, String artifactId, String goal,
                            @Nullable String execution, MavenProject project, MavenSession session,
                            BuildPluginManager pluginManager, Consumer<Xpp3Dom> configurator) {
        try {
            var plugin = Optional.ofNullable(project.getPlugin("%s:%s".formatted(groupId, artifactId)));
            Xpp3Dom configuration = plugin.map(value -> (Xpp3Dom) value.getConfiguration()).orElse(null);
            if (execution != null) {
                PluginExecution pluginExecution = plugin.map(value -> value.getExecutionsAsMap().get(execution)).orElse(null);
                if (pluginExecution == null) {
                    warnMissingExecution(groupId, artifactId, goal, execution, configuration, session);
                } else {
                    configuration = (Xpp3Dom) pluginExecution.getConfiguration();
                }
            }
            if (configuration == null) {
                configuration = configuration();
            } else {
                // detach from the Model
                configuration = new Xpp3Dom(configuration);
            }
            configurator.accept(configuration);
            executeMojo(
                    plugin(groupId(groupId), artifactId(artifactId)),
                    goal(goal),
                    configuration,
                    executionEnvironment(project, session, pluginManager)
            );
            return true;
        } catch (MojoExecutionException e) {
            getLog().debug("Failed to execute %s:%s:%s".formatted(groupId, artifactId, goal), e);
            return false;
        }
    }

    private void warnMissingExecution(String groupId, String artifactId, String goal, String execution,
                                      @Nullable Xpp3Dom configuration, MavenSession session)
            throws MojoExecutionException {
        boolean copyingDependencies = MAVEN_DEPENDENCY_PLUGIN.equals(artifactId)
                && "copy-dependencies".equals(goal) && ORG_APACHE_MAVEN_PLUGINS.equals(groupId);
        if (copyingDependencies && hasDependencyCopyConfiguration(configuration, session)) {
            return;
        }
        if (copyingDependencies) {
            getLog().warn("""
                Copied dependencies are probably incorrect.
                You probably need to add the following to your pom.xml:
                <plugin>
                    <artifactId>maven-dependency-plugin</artifactId>
                    <executions>
                        <execution>
                            <id>default-cli</id>
                            <configuration>
                                <includeScope>runtime</includeScope>
                                <excludeArtifactIds>postgresql, checker-qual, asm</excludeArtifactIds>
                            </configuration>
                        </execution>
                    </executions>
                </plugin>
                """);
        } else {
            getLog().warn("Cannot find execution %s for execution of %s:%s"
                    .formatted(execution, groupId, artifactId));
        }
    }

    private boolean hasDependencyCopyConfiguration(@Nullable Xpp3Dom configuration, MavenSession session)
            throws MojoExecutionException {
        var evaluator = new PluginParameterExpressionEvaluator(session, mojoExecution);
        try {
            var scope = evaluator.evaluate(parameterExpression(configuration, "includeScope"));
            var exclusions = evaluator.evaluate(parameterExpression(configuration, "excludeArtifactIds"));
            return "runtime".equals(scope) && exclusions instanceof String value && !value.isBlank();
        } catch (ExpressionEvaluationException e) {
            throw new MojoExecutionException("Could not evaluate dependency-copy configuration", e);
        }
    }

    private String parameterExpression(@Nullable Xpp3Dom configuration, String name) {
        return Optional.ofNullable(configuration)
                .map(value -> value.getChild(name))
                .map(Xpp3Dom::getValue)
                .orElseGet(() -> "${%s}".formatted(name));
    }

    void addSkipConfiguration(Xpp3Dom configuration) {
        Xpp3Dom skipValue;
        if (configuration.getChild("skip") != null) {
            skipValue = configuration.getChild("skip");
            skipValue.setValue("false");
        } else {
            skipValue = new Xpp3Dom("skip");
            skipValue.setValue("false");
            configuration.addChild(skipValue);
        }
    }

    boolean extractAppServer() {
        return callGenericMojo(ORG_APACHE_MAVEN_PLUGINS, MAVEN_DEPENDENCY_PLUGIN, "unpack",
                "unpack-server", project, session, pluginManager, this::addSkipConfiguration);
    }

    boolean copyDependencies(String location) {
        return callGenericMojo(ORG_APACHE_MAVEN_PLUGINS, MAVEN_DEPENDENCY_PLUGIN, "copy-dependencies",
                "default-cli", project, session, pluginManager, config -> {
                    addSkipConfiguration(config);
                    var outputDirectory = new Xpp3Dom("outputDirectory");
                    outputDirectory.setValue(location);
                    config.addChild(outputDirectory);
                });
    }

    @Override
    public final void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping " + mojoExecution.getGoal());
        } else {
            run();
        }
    }

    /**
     * What the goal does, unless it is skipped.
     */
    protected abstract void run() throws MojoExecutionException, MojoFailureException;

    /**
     * Starts the server the way the project is configured to, then waits until it is ready,
     * because not every server has a start command that does.
     */
    boolean startAppServer() {
        if (!deployer.ping()) {
            if (callGenericMojo(ORG_CODEHAUS_MOJO, EXEC_MAVEN_PLUGIN, "exec",
                    START_EXECUTION, project, session, pluginManager, this::addSkipConfiguration)
                    && awaitServer()) {
                getConnector().serverStarted();
                return true;
            }
            return false;
        }
        getLog().info("Server already running");
        return false;
    }

    /**
     * Executable that the project starts the server with.
     *
     * @return {@code null} when the project does not say how to start the server
     */
    @Nullable String startExecutable() {
        return startConfiguration().map(config -> config.getChild("executable")).map(Xpp3Dom::getValue).orElse(null);
    }

    List<String> startArguments() {
        return startConfiguration().map(config -> config.getChild("arguments")).stream()
                .flatMap(arguments -> Stream.of(arguments.getChildren())).map(Xpp3Dom::getValue).toList();
    }

    private Optional<Xpp3Dom> startConfiguration() {
        return Optional.ofNullable(project.getPlugin("%s:%s".formatted(ORG_CODEHAUS_MOJO, EXEC_MAVEN_PLUGIN)))
                .map(plugin -> plugin.getExecutionsAsMap().get(START_EXECUTION))
                .map(execution -> (Xpp3Dom) execution.getConfiguration());
    }

    boolean stopAppServer() {
        return callGenericMojo(ORG_CODEHAUS_MOJO, EXEC_MAVEN_PLUGIN, "exec",
                "stop-domain", project, session, pluginManager, this::addSkipConfiguration);
    }

    Duration getStartTimeout() {
        return Duration.ofSeconds(startTimeout);
    }

    private boolean awaitServer() {
        boolean started = ServerConnector.await(getStartTimeout(), deployer::ping);
        if (!started) {
            getLog().error("%s did not start in %d seconds".formatted(getType().displayName(), startTimeout));
        }
        return started;
    }

    /**
     * Resolves the LiveReload helper application, for servers that cannot download it themselves.
     *
     * @param additionalRepositories URLs of repositories to look in besides those of the project
     */
    Path resolveLiveReloadHelper(String version, List<String> additionalRepositories)
            throws ArtifactResolutionException {
        // mirrors, proxies and credentials of the settings apply to the additional repositories too
        var repositories = Stream.concat(project.getRemoteProjectRepositories().stream(),
                repositorySystem.newResolutionRepositories(session.getRepositorySession(),
                        IntStream.range(0, additionalRepositories.size()).mapToObj(index -> new RemoteRepository.Builder(
                                "livereload-helper-%d".formatted(index), "default", additionalRepositories.get(index))
                                .build()).toList()).stream())
                .toList();
        // getPath() replaces getFile() from Maven 3.10 on, and Maven 3.9 does not have it
        @SuppressWarnings("deprecation")
        File helper = repositorySystem.resolveArtifact(session.getRepositorySession(), new ArtifactRequest(
                new DefaultArtifact(LIVERELOAD_GROUP_ID, LIVERELOAD_ARTIFACT_ID, "war", version),
                repositories, null)).getArtifact().getFile();
        return helper.toPath();
    }

    boolean compileSources() {
        return callGenericMojo(ORG_APACHE_MAVEN_PLUGINS,
                "maven-compiler-plugin", "compile", null,
                project, session, pluginManager, config -> { });
    }

    boolean explodedWar() {
        return callGenericMojo(ORG_APACHE_MAVEN_PLUGINS,
                "maven-war-plugin", "exploded", null,
                project, session, pluginManager, config -> { });
    }

    boolean runTests() {
        if (callGenericMojo(ORG_APACHE_MAVEN_PLUGINS,
                "maven-compiler-plugin", "testCompile", null,
                project, session, pluginManager, config -> { })) {
            resetSurefireContext();
            return callTestMojo();
        }
        return false;
    }

    /**
     * Runs a test mojo (surefire / failsafe) with the properties its {@code argLine} expects,
     * which are normally set by the lifecycle phases that dev mode does not run.
     */
    private boolean callTestMojo() {
        return withTestProperties(() -> callGenericMojo(ORG_APACHE_MAVEN_PLUGINS,
                "maven-surefire-plugin", "test", null, project, session, pluginManager, config -> { }));
    }

    private <T> T withTestProperties(Supplier<T> action) {
        var props = project.getProperties();
        var saved = new HashMap<String, String>();
        var added = new ArrayList<String>();
        Optional.ofNullable(props.getProperty(MOCKITO_AGENT_PROPERTY)).ifPresentOrElse(
                value -> saved.put(MOCKITO_AGENT_PROPERTY, value), () -> added.add(MOCKITO_AGENT_PROPERTY));
        project.getArtifacts().stream()
                .filter(artifact -> artifact.getFile() != null)
                .forEach(artifact -> {
                    var key = artifact.getDependencyConflictId();
                    var prior = props.getProperty(key);
                    if (prior != null) {
                        saved.put(key, prior);
                    } else {
                        added.add(key);
                    }
                    props.setProperty(key, artifact.getFile().getAbsolutePath());
                });
        try {
            resolveMockitoAgent();
            return action.get();
        } finally {
            added.forEach(props::remove);
            saved.forEach(props::setProperty);
        }
    }

    /**
     * base-pom's surefire {@code argLine} references {@code @{mockito.agent}}, which is computed
     * by the build-helper {@code resolve-mockito-agent} execution in the {@code generate-sources} phase.
     * Dev mode does not run the lifecycle, so run that execution here, otherwise the unresolved
     * {@code @{mockito.agent}} is passed to the JVM as an argument file and the tests fail to start.
     */
    private void resolveMockitoAgent() {
        var buildHelper = project.getPlugin("%s:%s".formatted(ORG_CODEHAUS_MOJO, BUILD_HELPER_PLUGIN));
        if (buildHelper != null && buildHelper.getExecutionsAsMap().containsKey(RESOLVE_MOCKITO_AGENT)) {
            callGenericMojo(ORG_CODEHAUS_MOJO, BUILD_HELPER_PLUGIN, "regex-property",
                    RESOLVE_MOCKITO_AGENT, project, session, pluginManager, config -> { });
        }
    }

    private void resetSurefireContext() {
        try {
            var surefire = project.getPlugin("%s:maven-surefire-plugin".formatted(ORG_APACHE_MAVEN_PLUGINS));
            if (surefire == null) {
                return;
            }
            PluginDescriptor descriptor = pluginManager.loadPlugin(surefire,
                    project.getRemotePluginRepositories(), session.getRepositorySession());
            session.getPluginContext(descriptor, project).clear();
        } catch (PluginResolutionException | PluginDescriptorParsingException
                 | PluginNotFoundException | org.apache.maven.plugin.InvalidPluginDescriptorException e) {
            getLog().warn("Could not reset surefire plugin context", e);
        }
    }

    private String computeBaseURL() {
        return getType().baseURL(getAdminURL(), getHttpPort());
    }

    private String computeApplicationURL() {
        return "%s/%s".formatted(getBaseURL(), project.getBuild().getFinalName());
    }
}
