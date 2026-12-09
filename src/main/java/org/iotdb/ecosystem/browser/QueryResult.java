package org.iotdb.ecosystem.browser;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;

public record QueryResult(List<String> columns, List<String> dataTypes, List<List<Object>> rows) {
    public QueryResult {
        columns = List.copyOf(columns);
        dataTypes = List.copyOf(dataTypes);
        rows = rows.stream()
                .map(row -> Collections.unmodifiableList(new ArrayList<>(row)))
                .toList();
    }
}
