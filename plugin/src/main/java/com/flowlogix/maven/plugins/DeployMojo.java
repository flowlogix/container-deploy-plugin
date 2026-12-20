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

import com.flowlogix.maven.plugins.Deployer.CommandResult;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/**
 * Goal which deploys application to the server.
 * Works for Payara, GlassFish, WildFly and Open Liberty servers.
 */
@Mojo(name = "deploy", requiresProject = false, threadSafe = true,
        requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
        requiresDependencyCollection = ResolutionScope.COMPILE_PLUS_RUNTIME)
public class DeployMojo extends CommonDevMojo {
    @Parameter(property = "name", defaultValue = "${project.build.finalName}")
    String name;

    @Override
    protected void run() throws MojoFailureException {
        getLog().info("Packaging application for deployment...");
        compileSources();
        explodedWar();
        getLog().info("Application URL at " + getAppURL());
        getLog().info("Deploying application...");
        if (deployer.deploy(name, getExplodedWarDir(), null, deployer::printResponse) != CommandResult.SUCCESS) {
            throw new MojoFailureException("Deployment failed, see log for details.");
        }
        getLog().info("Application deployed.");
    }
}
