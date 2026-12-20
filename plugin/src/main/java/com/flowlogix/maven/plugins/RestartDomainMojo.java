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
import org.awaitility.Awaitility;
import org.awaitility.Durations;
import org.awaitility.core.ConditionTimeoutException;
import java.time.Duration;

/**
 * Goal which restarts the application server.
 * Works for Payara, GlassFish, WildFly and Open Liberty servers.
 */
@Mojo(name = "restart", requiresProject = false, threadSafe = true)
public class RestartDomainMojo extends CommonDevMojo {
    private static final Duration RESTART_TIMEOUT = Duration.ofSeconds(30);

    @Override
    protected void run() throws MojoFailureException {
        if (!deployer.ping()) {
            throw new MojoFailureException("Server is not running.");
        }
        if (deployer.restart(deployer::printResponse) == CommandResult.ERROR) {
            throw new MojoFailureException("Restart failed, see log for details.");
        }
        try {
            // the first second is for the server to go down, or the one that is about to would answer
            Awaitility.await().pollInSameThread().pollDelay(Durations.ONE_SECOND).pollInterval(Durations.ONE_SECOND)
                    .atMost(RESTART_TIMEOUT).until(deployer::ping);
            getLog().info("Application Server restarted.");
        } catch (ConditionTimeoutException e) {
            getLog().warn("Application Server restart timed out after %d seconds.".formatted(RESTART_TIMEOUT.toSeconds()));
        }
    }
}
