package org.iotdb.ecosystem.browser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private HttpServer server;
    private final AtomicReference<String> requestPath = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<JsonNode> payload = new AtomicReference<>();
    private final AtomicReference<String> response = new AtomicReference<>();
    private final AtomicReference<Integer> status = new AtomicReference<>(200);

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            payload.set(JSON.readTree(exchange.getRequestBody()));
            byte[] body = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void treeColumnarResultsBecomeRowsAndUseVersionedRoute() {
        response.set("""
                {"code":200,"expressions":["root.plant.unit.temperature","root.plant.unit.humidity"],
                 "columnNames":[],"dataTypeList":["FLOAT","FLOAT"],"timestamps":[1000,2000],
                 "values":[[21.5,22.0],[48.0,49.5]]}
                """);
        QueryResult result = client(Model.TREE, 2, null).query("SELECT * FROM root.plant.unit");

        assertEquals("/rest/v2/query", requestPath.get());
        assertEquals("Basic " + Base64.getEncoder().encodeToString("reader:secret".getBytes(StandardCharsets.UTF_8)),
                authorization.get());
        assertEquals(100, payload.get().path("row_limit").asInt());
        assertEquals(List.of("Time", "root.plant.unit.temperature", "root.plant.unit.humidity"), result.columns());
        assertEquals(List.of(1000L, 21.5, 48.0), result.rows().get(0));
        assertEquals(List.of(2000L, 22.0, 49.5), result.rows().get(1));
    }

    @Test
    void tableQueriesCarryDatabaseAndPreserveRowOrientedResults() {
        response.set("""
                {"code":200,"column_names":["time","temperature"],"data_types":["TIMESTAMP","FLOAT"],
                 "values":[[3000,19.5],[4000,20.0]]}
                """);
        QueryResult result = client(Model.TABLE, 1, "telemetry").query("SELECT time, temperature FROM readings");

        assertEquals("/rest/table/v1/query", requestPath.get());
        assertEquals("telemetry", payload.get().path("database").asText());
        assertEquals(List.of("time", "temperature"), result.columns());
        assertEquals(List.of(List.of(3000L, 19.5), List.of(4000L, 20.0)), result.rows());
    }

    @Test
    void treeV1QueryUsesItsRowLimitField() {
        response.set("{\"code\":200,\"columnNames\":[\"Database\"],\"values\":[[\"root.plant\"]]}");
        client(Model.TREE, 1, null).listDatabases();
        assertEquals("/rest/v1/query", requestPath.get());
        assertEquals(100, payload.get().path("rowLimit").asInt());
    }

    @Test
    void tablePaginationAppendsValidatedBounds() {
        response.set("""
                {"code":200,"column_names":["time","temperature"],"data_types":["TIMESTAMP","FLOAT"],"values":[]}
                """);
        client(Model.TABLE, 1, "telemetry").queryPage("SELECT * FROM readings", 25, 50);
        assertEquals("SELECT * FROM readings LIMIT 25 OFFSET 50", payload.get().path("sql").asText());
        assertThrows(IllegalArgumentException.class,
                () -> client(Model.TABLE, 1, "telemetry").queryPage("SELECT * FROM readings LIMIT 10", 5, 0));
    }

    @Test
    void treeV1UsesCamelCaseRowLimitAndNonQueryRoute() {
        response.set("{\"code\":200,\"rows\":1}");
        client(Model.TREE, 1, null).execute("CREATE DATABASE root.plant");
        assertEquals("/rest/v1/nonQuery", requestPath.get());
        assertTrue(!payload.get().has("rowLimit"));
        assertEquals("CREATE DATABASE root.plant", payload.get().path("sql").asText());
    }

    @Test
    void serverErrorsAreRaisedAndInvalidConfigurationsFailFast() {
        response.set("{\"code\":507,\"message\":\"storage full\"}");
        RestClient.RestException failure = assertThrows(RestClient.RestException.class,
                () -> client(Model.TREE, 2, null).query("SELECT * FROM root.plant.unit"));
        assertTrue(failure.getMessage().contains("storage full"));
        assertThrows(IllegalArgumentException.class,
                () -> new RestClient(URI.create("http://user@localhost"), "u", "p", Model.TREE, 2, null,
                        100, Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class,
                () -> new RestClient(baseUri(), "u", "p", Model.TABLE, 2, "telemetry", 100,
                        Duration.ofSeconds(5)));
    }

    private RestClient client(Model model, int version, String database) {
        return new RestClient(baseUri(), "reader", "secret", model, version, database, 100,
                Duration.ofSeconds(5), HttpClient.newHttpClient());
    }

    private URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }
}
