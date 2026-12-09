package org.iotdb.ecosystem.browser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RestClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern FIRST_KEYWORD = Pattern.compile("(?is)^\\s*(?:--[^\\n]*(?:\\n|$)|/\\*.*?\\*/\\s*)*([a-z]+)");
    private final URI endpoint;
    private final String authorization;
    private final Model model;
    private final int treeApiVersion;
    private final String database;
    private final int rowLimit;
    private final Duration timeout;
    private final HttpClient client;

    public RestClient(URI endpoint, String username, String password, Model model, int treeApiVersion,
                      String database, int rowLimit, Duration timeout) {
        this(endpoint, username, password, model, treeApiVersion, database, rowLimit, timeout,
                HttpClient.newBuilder().connectTimeout(timeout).build());
    }

    RestClient(URI endpoint, String username, String password, Model model, int treeApiVersion,
               String database, int rowLimit, Duration timeout, HttpClient client) {
        this.endpoint = validateEndpoint(endpoint);
        if (username == null || username.isBlank() || password == null) {
            throw new IllegalArgumentException("Username and password are required");
        }
        this.model = Objects.requireNonNull(model, "Model is required");
        if (treeApiVersion != 1 && treeApiVersion != 2) {
            throw new IllegalArgumentException("Tree API version must be 1 or 2");
        }
        if (model == Model.TABLE && treeApiVersion != 1) {
            throw new IllegalArgumentException("Table REST uses API version 1");
        }
        if (rowLimit < 1 || rowLimit > 1_000_000) {
            throw new IllegalArgumentException("Row limit must be between 1 and 1000000");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Timeout must be positive");
        }
        this.authorization = "Basic " + Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8));
        this.treeApiVersion = treeApiVersion;
        this.database = database;
        this.rowLimit = rowLimit;
        this.timeout = timeout;
        this.client = Objects.requireNonNull(client, "HTTP client is required");
    }

    public QueryResult query(String sql) {
        if (!isQuery(sql)) {
            throw new IllegalArgumentException("A read query is required");
        }
        return decode(post(route("query"), payload(sql, true)));
    }

    public QueryResult queryPage(String sql, int limit, long offset) {
        if (limit < 1 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be positive and offset cannot be negative");
        }
        if (!isSelect(sql) || Pattern.compile("(?i)\\b(limit|offset)\\b").matcher(sql).find()) {
            throw new IllegalArgumentException("Pagination requires a SELECT without an existing LIMIT or OFFSET");
        }
        String normalized = sql.trim().replaceFirst(";+$", "");
        return query(normalized + " LIMIT " + limit + " OFFSET " + offset);
    }

    public void execute(String sql) {
        if (isQuery(sql)) {
            throw new IllegalArgumentException("A non-query statement is required");
        }
        post(route("nonQuery"), payload(sql, false));
    }

    public QueryResult listDatabases() {
        return query("SHOW DATABASES");
    }

    public QueryResult listTables() {
        if (model != Model.TABLE) {
            throw new IllegalStateException("Table listing is only available in Table model");
        }
        if (database == null || database.isBlank()) {
            throw new IllegalStateException("A database is required to list tables");
        }
        return decode(post(route("query"), payload("SHOW TABLES", true)));
    }

    private Map<String, Object> payload(String sql, boolean query) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL is required");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sql", sql);
        if (query) {
            payload.put(model == Model.TREE && treeApiVersion == 1 ? "rowLimit" : "row_limit", rowLimit);
        }
        if (model == Model.TABLE) {
            if (query && (database == null || database.isBlank())) {
                throw new IllegalStateException("A database is required for Table queries");
            }
            payload.put("database", isCreateDatabase(sql) ? "" : Objects.toString(database, ""));
        }
        return payload;
    }

    private String route(String operation) {
        if (model == Model.TABLE) {
            return "/rest/table/v1/" + operation;
        }
        return "/rest/v" + treeApiVersion + "/" + operation;
    }

    private JsonNode post(String path, Map<String, Object> payload) {
        final String body;
        try {
            body = JSON.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new RestException("Unable to encode request", exception);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint.toString() + path.substring(1)))
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode root = JSON.readTree(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new RestException("HTTP " + response.statusCode() + ": " + message(root));
            }
            JsonNode code = root.path("code");
            if (!code.isMissingNode() && !code.isNull() && !code.asText().equals("200") && !code.asText().equals("0")) {
                throw new RestException("Server error " + code.asText() + ": " + message(root));
            }
            return root;
        } catch (IOException exception) {
            throw new RestException("REST request failed", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new RestException("REST request was interrupted", exception);
        }
    }

    private static QueryResult decode(JsonNode root) {
        JsonNode data = root.path("data").isObject() ? root.path("data") : root;
        List<String> columns = strings(firstArray(data, "column_names", "columnNames", "expressions", "columns"));
        List<String> types = strings(firstArray(data, "data_types", "dataTypes", "dataTypeList", "column_types", "columnTypes"));
        List<JsonNode> timestamps = nodes(data.path("timestamps"));
        List<JsonNode> rawRows = nodes(firstArray(data, "values", "rows"));
        boolean columnar = data.has("expressions") && data.path("values").isArray();
        List<List<Object>> rows = new ArrayList<>();
        if (columnar) {
            int count = timestamps.isEmpty() ? (rawRows.isEmpty() ? 0 : rawRows.get(0).size()) : timestamps.size();
            for (int row = 0; row < count; row++) {
                List<Object> values = new ArrayList<>();
                if (!timestamps.isEmpty()) {
                    values.add(scalar(timestamps.get(row)));
                }
                for (JsonNode column : rawRows) {
                    values.add(row < column.size() ? scalar(column.get(row)) : null);
                }
                rows.add(values);
            }
            if (!timestamps.isEmpty() && (columns.isEmpty() || !columns.get(0).equalsIgnoreCase("time"))) {
                columns.add(0, "Time");
                types.add(0, "TIMESTAMP");
            }
        } else {
            for (JsonNode rawRow : rawRows) {
                List<Object> row = new ArrayList<>();
                if (rawRow.isArray()) {
                    rawRow.forEach(value -> row.add(scalar(value)));
                } else if (rawRow.isObject()) {
                    for (String column : columns) {
                        row.add(scalar(rawRow.path(column)));
                    }
                } else {
                    row.add(scalar(rawRow));
                }
                rows.add(row);
            }
            if (!timestamps.isEmpty() && rows.size() == timestamps.size()
                    && (columns.isEmpty() || !columns.get(0).equalsIgnoreCase("time"))) {
                columns.add(0, "Time");
                types.add(0, "TIMESTAMP");
                for (int index = 0; index < rows.size(); index++) {
                    rows.get(index).add(0, scalar(timestamps.get(index)));
                }
            }
        }
        while (types.size() < columns.size()) {
            types.add("");
        }
        for (List<Object> row : rows) {
            while (row.size() < columns.size()) {
                row.add(null);
            }
            if (row.size() > columns.size() && !columns.isEmpty()) {
                row.subList(columns.size(), row.size()).clear();
            }
        }
        return new QueryResult(columns, types, rows);
    }

    private static JsonNode firstArray(JsonNode node, String... fields) {
        JsonNode empty = null;
        for (String field : fields) {
            if (node.path(field).isArray()) {
                if (!node.path(field).isEmpty()) {
                    return node.path(field);
                }
                empty = node.path(field);
            }
        }
        return empty == null ? JSON.createArrayNode() : empty;
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.isNull() ? "" : value.asText()));
        return values;
    }

    private static List<JsonNode> nodes(JsonNode array) {
        List<JsonNode> values = new ArrayList<>();
        if (array.isArray()) {
            array.forEach(values::add);
        }
        return values;
    }

    private static Object scalar(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isBoolean()) return node.booleanValue();
        if (node.isIntegralNumber()) return node.longValue();
        if (node.isFloatingPointNumber()) return node.doubleValue();
        return node.asText();
    }

    private static boolean isQuery(String sql) {
        String keyword = firstKeyword(sql);
        return List.of("SELECT", "SHOW", "LIST", "DESCRIBE", "DESC", "EXPLAIN").contains(keyword);
    }

    private static boolean isSelect(String sql) {
        return "SELECT".equals(firstKeyword(sql));
    }

    private static String firstKeyword(String sql) {
        if (sql == null) return "";
        Matcher matcher = FIRST_KEYWORD.matcher(sql);
        return matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : "";
    }

    private static boolean isCreateDatabase(String sql) {
        return sql != null && sql.stripLeading().matches("(?is)^CREATE\\s+DATABASE\\b.*");
    }

    private static URI validateEndpoint(URI uri) {
        if (uri == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("Endpoint must be an HTTP(S) URI without user info, query, or fragment");
        }
        String value = uri.toString().replaceFirst("/+$", "");
        return URI.create(value + "/");
    }

    private static String message(JsonNode root) {
        for (String field : List.of("message", "error", "status")) {
            if (root.path(field).isValueNode() && !root.path(field).asText().isBlank()) {
                return root.path(field).asText();
            }
        }
        return "Request failed";
    }

    public static final class RestException extends RuntimeException {
        public RestException(String message) {
            super(message);
        }

        public RestException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
