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
package com.flowlogix.maven.plugins.its;

import com.flowlogix.maven.plugins.OpenLibertyRest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Talks to a server that answers the way the REST connector of Open Liberty does.
 */
class OpenLibertyRestIT {
    private static final String MBEANS = "/IBMJMXConnectorREST/mbeans/";
    private static final String FILES = "/IBMJMXConnectorREST/file/";
    private static final String APPLICATION_MBEAN = "WebSphere:service=com.ibm.websphere.application.ApplicationMBean,name=";
    private static final String DROPINS = "${server.config.dir}/dropins/";
    private static final String LOG = "first line\nsecond line\n";
    private static final int OK = 200;
    private static final int NO_CONTENT = 204;
    private static final int BAD_REQUEST = 400;
    private static final int UNAUTHORIZED = 401;

    private final Map<String, String> files = new ConcurrentHashMap<>();
    private final Map<String, String> states = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private URI adminUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        adminUrl = URI.create("http://localhost:%d".formatted(server.getAddress().getPort()));
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void readsStateOfApplication() throws IOException {
        states.put("myapp", "STARTED");
        assertThat(connect().state("myapp")).isEqualTo("STARTED");
        assertThat(connect().state("other")).as("application that the server does not know").isNull();
    }

    @Test
    void startsAndStopsApplication() throws IOException {
        states.put("myapp", "STARTED");
        connect().invoke("myapp", "stop");
        assertThat(states).containsEntry("myapp", "STOPPED");
        connect().invoke("myapp", "start");
        assertThat(states).containsEntry("myapp", "STARTED");
    }

    @Test
    void reportsErrorOfTheServer() {
        states.put("myapp", "STARTED");
        assertThatThrownBy(() -> connect().invoke("myapp", "broken")).isInstanceOf(IOException.class)
                .hasMessageContaining("broken application myapp").hasMessageContaining("no such operation");
        assertThatThrownBy(() -> connect().invoke("other", "start")).isInstanceOf(IOException.class)
                .hasMessageContaining(APPLICATION_MBEAN + "other");
    }

    @Test
    void uploadsAndDeletesDropins() throws IOException {
        connect().upload("myapp.war.xml", "<archive/>".getBytes(StandardCharsets.UTF_8));
        assertThat(files).containsEntry("myapp.war.xml", "<archive/>");
        assertThat(requests).contains("POST " + FILES + DROPINS + "myapp.war.xml");
        connect().delete("myapp.war.xml");
        assertThat(files).isEmpty();
    }

    @Test
    void readsLogFromPosition() throws IOException {
        assertThat(connect().logSize()).isEqualTo(LOG.length());
        assertThat(connect().log("first line\n".length())).isEqualTo("second line\n");
    }

    @Test
    void serverSaysWhereItIs() throws IOException {
        assertThat(connect().locations()).extracting("serverRoot", "instanceRoot", "logFile").containsExactly(
                Path.of("/opt/wlp").toString(), Path.of("/opt/wlp/usr/servers/defaultServer").toString(),
                Path.of("/opt/wlp/usr/servers/defaultServer/logs/messages.log").toString());
    }

    @Test
    void wrongPasswordFailsAtOnce() {
        assertThatThrownBy(() -> OpenLibertyRest.connect(adminUrl, "admin", "wrong", Duration.ofMinutes(1)))
                .isInstanceOf(IOException.class).hasMessageContaining("not accepted");
    }

    @Test
    void serverWithoutConnectorFails() {
        server.stop(0);
        assertThatThrownBy(this::connect).isInstanceOf(IOException.class)
                .hasMessageContaining("no answer from its REST connector");
    }

    private OpenLibertyRest connect() throws IOException {
        return OpenLibertyRest.connect(adminUrl, "admin", "secret", Duration.ZERO);
    }

    private void handle(HttpExchange exchange) throws IOException {
        // the server decodes the path once, which is what the raw path is for
        String path = URLDecoder.decode(exchange.getRequestURI().getRawPath(), StandardCharsets.UTF_8);
        String method = exchange.getRequestMethod();
        byte[] body = exchange.getRequestBody().readAllBytes();
        requests.add(method + " " + path);
        String expected = "Basic " + Base64.getEncoder().encodeToString("admin:secret".getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, UNAUTHORIZED, "");
        } else if (path.startsWith(MBEANS + "WebSphere:feature=kernel,name=ServerInfo/attributes/")) {
            String attribute = path.substring(path.lastIndexOf('/') + 1);
            respond(exchange, OK, value(Map.of("Name", "defaultServer", "InstallDirectory", "/opt/wlp/",
                    "UserDirectory", "/opt/wlp/usr/").get(attribute)));
        } else if (path.startsWith(MBEANS + APPLICATION_MBEAN)) {
            String[] parts = path.substring((MBEANS + APPLICATION_MBEAN).length()).split("/");
            if (!states.containsKey(parts[0])) {
                respond(exchange, BAD_REQUEST, "{\"throwable\":\"%s\",\"error\":\"%s\"}".formatted(Base64.getEncoder()
                        .encodeToString("sr javax.management.InstanceNotFoundException"
                                .getBytes(StandardCharsets.ISO_8859_1)), APPLICATION_MBEAN + parts[0]));
            } else if ("attributes".equals(parts[1])) {
                respond(exchange, OK, value(states.get(parts[0])));
            } else if ("broken".equals(parts[2])) {
                respond(exchange, BAD_REQUEST, "{\"error\":\"no such operation\"}");
            } else {
                states.put(parts[0], "stop".equals(parts[2]) ? "STOPPED" : "STARTED");
                respond(exchange, OK, "{\"value\":null,\"type\":null}");
            }
        } else if (path.equals(FILES + "${server.output.dir}/logs/messages.log")) {
            int offset = Integer.parseInt(exchange.getRequestURI().getQuery().replace("startOffset=", ""));
            respond(exchange, OK, LOG.substring(Math.min(offset, LOG.length())));
        } else if (path.startsWith(FILES + DROPINS)) {
            String file = path.substring((FILES + DROPINS).length());
            if ("DELETE".equals(method)) {
                files.remove(file);
            } else {
                files.put(file, new String(body, StandardCharsets.UTF_8));
            }
            respond(exchange, NO_CONTENT, "");
        } else {
            respond(exchange, BAD_REQUEST, "not json");
        }
    }

    private static String value(String value) {
        return "{\"value\":\"%s\",\"type\":\"java.lang.String\"}".formatted(value);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }
}
