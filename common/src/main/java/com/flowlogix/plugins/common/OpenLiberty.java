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
package com.flowlogix.plugins.common;

/// What everything that configures an Open Liberty server for remote management agrees on.
@SuppressWarnings("checkstyle:InterfaceIsType")
public sealed interface OpenLiberty permits OpenLiberty.NONE {
    /** Server that Liberty creates and starts when it is not given the name of one. */
    String DEFAULT_SERVER = "defaultServer";
    /** Directory that applications are deployed to by uploading them. */
    String DROPINS = "${server.config.dir}/dropins";
    /** Feature that manages the server remotely, an element of {@code featureManager}. */
    String REST_CONNECTOR_FEATURE = "<feature>restConnector-2.0</feature>";
    /** Lets the REST connector upload applications to {@link #DROPINS}, an element of {@code server}. */
    String REMOTE_FILE_ACCESS = "<remoteFileAccess><writeDir>" + DROPINS + "</writeDir></remoteFileAccess>";

    final class NONE implements OpenLiberty { }
}
