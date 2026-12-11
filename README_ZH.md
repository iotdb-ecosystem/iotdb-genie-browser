> **已归档。** 功能已合并到 [`iotdb-data-browser`](https://github.com/iotdb-ecosystem/iotdb-data-browser) 与 [`iotdb-rest-dashboard`](https://github.com/iotdb-ecosystem/iotdb-rest-dashboard)。

# IoTDB Genie 浏览器客户端

面向数据浏览器和工作台的轻量 Java REST 客户端。

## 能力

- 树模型通过 REST v1 或 v2 查询。
- 表模型通过 Table REST v1 查询。
- 支持 Basic 认证、请求超时、响应校验和带类型的结果映射。
- 支持数据库/表元数据查询，以及带边界校验的 SELECT 分页。

## 环境要求

- Java 17+
- Maven 3.9+

## 构建与测试

```sh
mvn test
```

## 示例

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

树模型支持 REST v1/v2；表模型使用 Table REST v1，查询时需提供数据库名。本仓库提供客户端库，不包含图形界面。

## 上游来源

本项目是 [`peterchenhdu/td-genie`](https://github.com/peterchenhdu/td-genie) 的 Apache IoTDB 对应实现，该上游是面向 TDengine 的GUI集成。上游采用 Apache-2.0 协议，本项目改编自上游的部分沿用该协议，署名见 [NOTICE](NOTICE)。
