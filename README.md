> **Archived.** Consolidated into [`iotdb-data-browser`](https://github.com/iotdb-ecosystem/iotdb-data-browser) and [`iotdb-rest-dashboard`](https://github.com/iotdb-ecosystem/iotdb-rest-dashboard).

# IoTDB Genie Browser Client

A small Java client layer for browser and workbench applications that need to connect to Apache IoTDB through REST.

## Capabilities

- Tree model queries through REST v1 or v2.
- Table model queries through Table REST v1.
- Basic authentication, bounded requests, response validation, and typed result mapping.
- Database and table metadata queries, plus validated `LIMIT` / `OFFSET` pagination for SELECT statements.

## Requirements

- Java 17+
- Maven 3.9+

## Build and test

```sh
mvn test
```

## Example

```java
var client = new RestClient(
    URI.create("http://localhost:18080"),
    "root",
    "root",
    Model.TABLE,
    1,
    "telemetry",
    1000,
    Duration.ofSeconds(10));

QueryResult page = client.queryPage("SELECT * FROM readings", 100, 0);
```

The Tree model accepts API version `1` or `2`; the Table model uses API version `1` and requires a database for reads. This project supplies a client library, not a graphical application.

## Provenance

This project is the Apache IoTDB counterpart of [`peterchenhdu/td-genie`](https://github.com/peterchenhdu/td-genie), a TDengine GUI tool integration. Upstream is licensed under Apache-2.0; any upstream code adapted for IoTDB remains under that license. Attribution is recorded in [NOTICE](NOTICE).
