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

import com.flowlogix.maven.plugins.OpenLibertyConnector.Management;
import com.flowlogix.maven.plugins.ServerConnector.ServerLocations;
import com.flowlogix.plugins.common.Hosts;
import com.flowlogix.plugins.common.OpenLiberty;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import lombok.SneakyThrows;
import nl.altindag.ssl.SSLFactory;
import org.jspecify.annotations.Nullable;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

/**
 * Management of an Open Liberty server through its {@code restConnector-2.0} feature,
 * which is what Liberty has in place of an administration port.
 * The server is the one to say where it is, so it does not have to be on this machine or in a known directory.
 */
public final class OpenLibertyRest implements Management {
    static final String CONNECTOR = "/IBMJMXConnectorREST";
    static final String DROPINS = OpenLiberty.DROPINS + "/";
    static final String LOG_FILE = "${server.output.dir}/logs/messages.log";
    private static final String SERVER_INFO = "WebSphere:feature=kernel,name=ServerInfo";
    private static final String APPLICATION = "WebSphere:service=com.ibm.websphere.application.ApplicationMBean,name=%s";
    private static final String INVOCATION = "{\"params\":[],\"signature\":[]}";
    private static final String NOT_FOUND = "javax.management.InstanceNotFoundException";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final int STATUS_OK = 200;
    private static final int STATUS_NO_CONTENT = 204;
    private static final int STATUS_BAD_REQUEST = 400;
    private static final int STATUS_UNAUTHORIZED = 401;
    private static final int STATUS_FORBIDDEN = 403;

    private final HttpClient client;
    private final String connector;
    private final String authorization;

    private OpenLibertyRest(URI adminUrl, String user, String password) {
        var builder = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT);
        if (Hosts.isLoopback(adminUrl.getHost())) {
            // a server on this machine identifies itself with a certificate that it made
            builder.sslContext(SSLFactory.builder().withUnsafeTrustMaterial().build().getSslContext());
        }
        client = builder.build();
        connector = adminUrl.toString().replaceFirst("/+$", "") + CONNECTOR;
        authorization = "Basic " + Base64.getEncoder()
                .encodeToString("%s:%s".formatted(user, password).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Waits for the connector to become available, which takes a moment after the server starts
     * or the feature is added to its configuration.
     *
     * @param timeout how long to wait for a connector that does not answer
     * @throws IOException if the connector does not answer in time, or does not accept the administrator
     */
    public static OpenLibertyRest connect(URI adminUrl, String user, String password, Duration timeout)
            throws IOException {
        var rest = new OpenLibertyRest(adminUrl, user, password);
        Optional<String> problem = rest.problem();
        if (problem.isEmpty() || !timeout.isZero() && ServerConnector.await(timeout, () -> rest.problem().isEmpty())) {
            return rest;
        }
        throw new IOException("no answer from its REST connector (%s)".formatted(problem.get()));
    }

    /**
     * Says why the connector is not available yet.
     *
     * @throws IOException if waiting does not help, which is when the server does not accept the administrator
     */
    private Optional<String> problem() throws IOException {
        int status;
        try {
            status = send(request(attribute(SERVER_INFO, "Name")).GET()).statusCode();
        } catch (IOException e) {
            return Optional.of(e.toString());
        }
        if (status == STATUS_UNAUTHORIZED || status == STATUS_FORBIDDEN) {
            throw new IOException("the administrator of the server and its password are not accepted");
        }
        return Optional.of("status " + status).filter(answer -> status != STATUS_OK);
    }

    @Override
    public @Nullable String state(String application) throws IOException {
        var response = send(request(attribute(APPLICATION.formatted(application), "State")).GET());
        if (response.statusCode() == STATUS_BAD_REQUEST && isNotFound(response.body())) {
            return null;
        }
        return value(check(response, "read the state of application " + application));
    }

    @Override
    public void invoke(String application, String operation) throws IOException {
        check(send(request("/mbeans/%s/operations/%s".formatted(encode(APPLICATION.formatted(application)), operation))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(INVOCATION))), "%s application %s".formatted(operation, application));
    }

    @Override
    public void upload(String dropin, byte[] content) throws IOException {
        check(send(request(file(DROPINS + dropin)).header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(content))), "deploy " + dropin);
    }

    @Override
    public void delete(String dropin) throws IOException {
        check(send(request(file(DROPINS + dropin)).DELETE()), "remove " + dropin);
    }

    /**
     * The server does not tell the size of a file by itself, so the log is read to find out.
     */
    @Override
    public long logSize() throws IOException {
        return log(0).getBytes(StandardCharsets.UTF_8).length;
    }

    @Override
    public String log(long position) throws IOException {
        return check(send(request(file(LOG_FILE) + "?startOffset=" + position).GET()), "read the server log");
    }

    @Override
    public ServerLocations locations() throws IOException {
        String installation = serverInfo("InstallDirectory");
        Path server = Path.of(serverInfo("UserDirectory"), "servers", serverInfo("Name"));
        return new ServerLocations(Path.of(installation).toString(), server.toString(),
                server.resolve("logs").resolve("messages.log").toString(), null);
    }

    @Override
    public void close() {
        // nothing is kept open between requests
    }

    private String serverInfo(String attribute) throws IOException {
        return value(check(send(request(attribute(SERVER_INFO, attribute)).GET()), "read " + attribute));
    }

    private static String attribute(String mbean, String attribute) {
        return "/mbeans/%s/attributes/%s".formatted(encode(mbean), attribute);
    }

    private static String file(String path) {
        return "/file/" + encode(path);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder().uri(URI.create(connector + path)).timeout(REQUEST_TIMEOUT)
                .header("Authorization", authorization);
    }

    @SneakyThrows(InterruptedException.class)
    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String check(HttpResponse<String> response, String action) throws IOException {
        if (response.statusCode() != STATUS_OK && response.statusCode() != STATUS_NO_CONTENT) {
            throw new IOException("Open Liberty failed to %s: %s".formatted(action, error(response)));
        }
        return response.body();
    }

    private static String error(HttpResponse<String> response) {
        try {
            return json(response.body()).getString("error");
        } catch (RuntimeException e) {
            return "status " + response.statusCode();
        }
    }

    /**
     * The server sends exceptions as serialized Java objects, which are only looked at here.
     */
    private static boolean isNotFound(String body) {
        try {
            return new String(Base64.getDecoder().decode(json(body).getString("throwable")), StandardCharsets.ISO_8859_1)
                    .contains(NOT_FOUND);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String value(String body) throws IOException {
        try {
            return json(body).getString("value");
        } catch (RuntimeException e) {
            throw new IOException("Unexpected response from Open Liberty: " + body, e);
        }
    }

    private static JsonObject json(String body) {
        try (JsonReader reader = Json.createReader(new StringReader(body))) {
            return reader.readObject();
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
