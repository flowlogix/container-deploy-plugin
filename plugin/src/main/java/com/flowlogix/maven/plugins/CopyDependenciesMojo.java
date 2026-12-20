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

import com.flowlogix.maven.plugins.ServerConnector.ServerLocations;
import lombok.SneakyThrows;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.codehaus.plexus.util.FileUtils;
import java.io.IOException;

/**
 * Goal which copies dependencies to lib/warlibs directory.
 * Works for Payara and GlassFish servers, others have no directory for libraries that all web applications share.
 */
@Mojo(name = "deps", requiresProject = false, threadSafe = true,
        requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
        requiresDependencyCollection = ResolutionScope.COMPILE_PLUS_RUNTIME)
public class CopyDependenciesMojo extends CommonDevMojo {
    @Override
    @SneakyThrows(IOException.class)
    protected void run() throws MojoFailureException {
        ServerLocations locations = deployer.locations();
        if (locations == null) {
            throw new MojoFailureException("Error determining server locations, is the server running?");
        }
        String destination = locations.sharedLibraries();
        if (destination == null) {
            throw new MojoFailureException("The deps goal is not supported on %s, keep the dependencies in the application"
                    .formatted(getType().displayName()));
        }
        FileUtils.cleanDirectory(destination);
        if (!copyDependencies(destination)) {
            throw new MojoFailureException("Failed to copy dependencies");
        }
        getLog().info("Copied dependencies to %s - restart may be required (mvn server:restart)".formatted(destination));
    }
}
