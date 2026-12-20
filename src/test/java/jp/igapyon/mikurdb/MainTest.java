package jp.igapyon.mikurdb;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
  @TempDir Path root;
  @Test void queryWritesRowsAndCompleteStatus() throws Exception {
    Process git = new ProcessBuilder("git","init","-q",root.toString()).start();
    assertEquals(0,git.waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    String url="jdbc:h2:file:"+root.resolve("db").toString();
    try(Connection c=DriverManager.getConnection(url,"sa",""); Statement s=c.createStatement()){
      s.execute("CREATE TABLE orders (id INT, customer INT)");
      s.execute("INSERT INTO orders VALUES (1,42), (2,99)");
    }
    Path config=root.resolve("connection.json");
    String jar=Paths.get(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    com.fasterxml.jackson.databind.node.ObjectNode cfg=Main.JSON.createObjectNode();
    com.fasterxml.jackson.databind.node.ObjectNode conn=cfg;
    conn.put("url",url+";ACCESS_MODE_DATA=r"); conn.put("driverClass","org.h2.Driver");conn.put("driverJar",jar);conn.put("user","sa");conn.put("id","orders");conn.put("displayName","Orders DB");
    Files.write(config,Main.JSON.writeValueAsBytes(cfg));
    String request="{\"sql\":\"SELECT id FROM orders WHERE customer = ?\",\"parameters\":[{\"type\":\"INTEGER\",\"value\":42}]}";
    ByteArrayOutputStream out=new ByteArrayOutputStream(),err=new ByteArrayOutputStream();
    int code=Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(err));
    assertEquals(0,code,err.toString("UTF-8"));
    JsonNode result=Main.JSON.readTree(out.toByteArray());
    assertFalse(result.has("databaseMetadata"));
    byte[] statusBytes=Files.readAllBytes(Paths.get(result.path("status").asText()));
    assertTrue(new String(statusBytes,StandardCharsets.UTF_8).contains("\n  \"schemaVersion\""));
    JsonNode status=Main.JSON.readTree(statusBytes);
    assertTrue(status.path("resultComplete").asBoolean());assertEquals(1,status.path("rowsEmitted").asInt());
    assertEquals("complete",status.path("phase").asText());
    assertTrue(result.has("connection"));
    byte[] connectionBytes=Files.readAllBytes(Paths.get(result.path("connection").asText()));
    assertTrue(new String(connectionBytes,StandardCharsets.UTF_8).contains("\n  \"id\""));
    JsonNode connectionSnapshot=Main.JSON.readTree(connectionBytes);
    assertEquals("orders",connectionSnapshot.path("id").asText());
    assertEquals(1,Main.JSON.readTree(Files.readAllBytes(Paths.get(result.path("rows").asText()))).path("ID").asInt());
    Path resultMetadataPath=Paths.get(result.path("metadata").asText());
    JsonNode metadata=Main.JSON.readTree(Files.readAllBytes(resultMetadataPath));
    assertEquals(1L,Files.readAllLines(resultMetadataPath,StandardCharsets.UTF_8).stream().filter(line->line.startsWith("    {")).count());
    assertEquals(2,metadata.path("schemaVersion").asInt());
    assertEquals(status.path("queryId"),metadata.path("queryId"));
    JsonNode column=metadata.path("columns").get(0);
    assertEquals(1,column.path("index").asInt());
    assertEquals("ID",column.path("columnLabel").asText());
    assertEquals("ID",column.path("columnName").asText());
    assertEquals(Types.INTEGER,column.path("columnType").asInt());
    assertEquals("INTEGER",column.path("columnTypeName").asText());
    assertTrue(column.has("precision"));assertTrue(column.has("scale"));
    assertTrue(java.util.Arrays.asList("yes","no","unknown").contains(column.path("nullable").asText()));
    out.reset();
    String empty="{\"sql\":\"SELECT id FROM orders WHERE customer = -1\",\"parameters\":[]}";
    assertEquals(0,Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream(empty.getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(err)));
    JsonNode emptyResult=Main.JSON.readTree(out.toByteArray());
    JsonNode emptyStatus=Main.JSON.readTree(Files.readAllBytes(Paths.get(emptyResult.path("status").asText())));
    assertEquals(0,emptyStatus.path("rowsEmitted").asInt());
    assertEquals("ID",Main.JSON.readTree(Files.readAllBytes(Paths.get(emptyResult.path("metadata").asText()))).path("columns").get(0).path("columnLabel").asText());
  }
  @Test void databaseMetadataIsOptInAndOneColumnPerLine() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    String url="jdbc:h2:file:"+root.resolve("db").toString();
    try(Connection c=DriverManager.getConnection(url,"sa",""); Statement s=c.createStatement()) {
      s.execute("CREATE TABLE orders (id INT, customer INT)");
      s.execute("INSERT INTO orders VALUES (1,42)");
    }
    String jar=Paths.get(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    com.fasterxml.jackson.databind.node.ObjectNode cfg=Main.JSON.createObjectNode();
    cfg.put("url",url+";ACCESS_MODE_DATA=r");cfg.put("driverClass","org.h2.Driver");cfg.put("driverJar",jar);cfg.put("user","sa");
    Path config=root.resolve("connection.json");Files.write(config,Main.JSON.writeValueAsBytes(cfg));
    String request="{\"sql\":\"SELECT id, customer FROM orders\",\"parameters\":[],\"metadata\":{\"database\":true}}";
    ByteArrayOutputStream out=new ByteArrayOutputStream(),err=new ByteArrayOutputStream();
    int code=Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(err));
    assertEquals(0,code,err.toString("UTF-8"));
    JsonNode result=Main.JSON.readTree(out.toByteArray());
    assertTrue(result.path("databaseMetadata").asText().endsWith("-database-metadata.json"));
    Path metadataPath=Paths.get(result.path("databaseMetadata").asText());
    String contents=new String(Files.readAllBytes(metadataPath),StandardCharsets.UTF_8);
    JsonNode metadata=Main.JSON.readTree(contents);
    assertEquals(2,metadata.path("columns").size());
    assertEquals(Paths.get(result.path("input").asText()).getFileName().toString().replaceFirst("\\.json$",""),metadata.path("queryId").asText());
    assertEquals(2L,Files.readAllLines(metadataPath,StandardCharsets.UTF_8).stream().filter(line->line.startsWith("    {")).count());
    assertEquals("matched",metadata.path("columns").get(0).path("sourceStatus").asText());
    assertEquals("ID",metadata.path("columns").get(0).path("columnName").asText());
  }

  @Test void connectionFailureStatusKeepsConnectPhase() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    String jar=Paths.get(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    com.fasterxml.jackson.databind.node.ObjectNode config=Main.JSON.createObjectNode();
    config.put("url","jdbc:h2:invalid:bad");
    config.put("driverClass","org.h2.Driver");
    config.put("driverJar",jar);
    Path configPath=root.resolve("connection.json");
    Files.write(configPath,Main.JSON.writeValueAsBytes(config));
    String request="{\"sql\":\"SELECT 1\",\"parameters\":[]}";
    ByteArrayOutputStream stdout=new ByteArrayOutputStream();
    ByteArrayOutputStream stderr=new ByteArrayOutputStream();

    int exit=Main.run(new String[]{"query","--project-root",root.toString(),"--config",configPath.toString(),"--input","-"},
        new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)),new PrintStream(stdout),new PrintStream(stderr));

    assertEquals(5,exit);
    JsonNode paths=Main.JSON.readTree(stdout.toByteArray());
    JsonNode status=Main.JSON.readTree(Files.readAllBytes(Paths.get(paths.path("status").asText())));
    assertEquals("connect",status.path("phase").asText());
    assertEquals("sql_error",status.path("status").asText());
    assertEquals("JDBC_ERROR",status.path("diagnosticCode").asText());
    assertFalse(status.path("resultComplete").asBoolean());
    assertTrue(status.has("sqlState"));
    assertTrue(status.has("vendorCode"));
    assertFalse(stderr.toString("UTF-8").contains("jdbc:h2:invalid:bad"));
  }

  @Test void rejectsWhenOutputIsNotIgnored() throws Exception {
    Process git=new ProcessBuilder("git","init","-q",root.toString()).start();assertEquals(0,git.waitFor());
    Path config=root.resolve("config.json");
    Files.write(config,"{\"url\":\"x\",\"driverClass\":\"x\",\"driverJar\":\"x\"}".getBytes(StandardCharsets.UTF_8));
    String request="{\"sql\":\"SELECT 1\",\"parameters\":[]}";
    assertEquals(2,Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)),new PrintStream(new ByteArrayOutputStream()),new PrintStream(new ByteArrayOutputStream())));
  }

  @Test void enforcesRowLimitAndUsesNewSequence() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    String jar=Paths.get(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    com.fasterxml.jackson.databind.node.ObjectNode cfg=Main.JSON.createObjectNode();
    com.fasterxml.jackson.databind.node.ObjectNode conn=cfg;
    conn.put("url","jdbc:h2:mem:limit");conn.put("driverClass","org.h2.Driver");conn.put("driverJar",jar);
    Path config=root.resolve("config.json");Files.write(config,Main.JSON.writeValueAsBytes(cfg));
    String[] args={"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"};
    String request="{\"sql\":\"SELECT X FROM SYSTEM_RANGE(1, 10001)\",\"parameters\":[]}";
    ByteArrayOutputStream out=new ByteArrayOutputStream();
    assertEquals(3,Main.run(args,new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(new ByteArrayOutputStream())));
    JsonNode first=Main.JSON.readTree(out.toByteArray());
    JsonNode status=Main.JSON.readTree(Files.readAllBytes(Paths.get(first.path("status").asText())));
    assertEquals("row_limit",status.path("status").asText());
    assertEquals("complete",status.path("phase").asText());
    assertEquals("X",Main.JSON.readTree(Files.readAllBytes(Paths.get(first.path("metadata").asText()))).path("columns").get(0).path("columnLabel").asText());
    assertEquals(10000,status.path("rowsEmitted").asInt());
    assertFalse(status.path("resultComplete").asBoolean());
    out.reset();
    assertEquals(0,Main.run(args,new ByteArrayInputStream("{\"sql\":\"SELECT 1\",\"parameters\":[]}".getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(new ByteArrayOutputStream())));
    JsonNode second=Main.JSON.readTree(out.toByteArray());
    assertNotEquals(first.path("input").asText(),second.path("input").asText());
    assertTrue(second.path("input").asText().endsWith("-00002.json"));
    out.reset();
    String exact="{\"sql\":\"SELECT X FROM SYSTEM_RANGE(1, 10000)\",\"parameters\":[]}";
    assertEquals(0,Main.run(args,new ByteArrayInputStream(exact.getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(new ByteArrayOutputStream())));
    JsonNode exactResult=Main.JSON.readTree(out.toByteArray());
    JsonNode exactStatus=Main.JSON.readTree(Files.readAllBytes(Paths.get(exactResult.path("status").asText())));
    assertTrue(exactStatus.path("resultComplete").asBoolean());
    assertEquals(10000,exactStatus.path("rowsEmitted").asInt());
  }

  @Test void boundedBufferCountsEncodedBytes() throws Exception {
    ByteArrayOutputStream output=new ByteArrayOutputStream();
    JsonlWriter writer=new JsonlWriter(output,Main.JSON,12);
    writer.write(Main.JSON.createObjectNode().put("v","あ"));
    assertEquals(output.size(),writer.bytes());
    assertEquals(1,writer.rows());
    ByteArrayOutputStream limitedOutput=new ByteArrayOutputStream();
    JsonlWriter limited=new JsonlWriter(limitedOutput,Main.JSON,8);
    assertThrows(JsonlWriter.LimitExceeded.class,
        ()->limited.write(Main.JSON.createObjectNode().put("key","abcdef")));
    assertEquals(0,limitedOutput.size());
  }

  @Test void concurrentQueriesReserveDistinctNames() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    String jar=Paths.get(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    com.fasterxml.jackson.databind.node.ObjectNode cfg=Main.JSON.createObjectNode();
    com.fasterxml.jackson.databind.node.ObjectNode conn=cfg;
    conn.put("url","jdbc:h2:mem:concurrent");conn.put("driverClass","org.h2.Driver");conn.put("driverJar",jar);
    Path config=root.resolve("config.json");Files.write(config,Main.JSON.writeValueAsBytes(cfg));
    String[] args={"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"};
    java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(4);
    java.util.List<java.util.concurrent.Future<String>> tasks=new java.util.ArrayList<>();
    try {
      for(int i=0;i<4;i++) tasks.add(pool.submit(()->{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        int exit=Main.run(args,new ByteArrayInputStream("{\"sql\":\"SELECT 1\",\"parameters\":[]}".getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(new ByteArrayOutputStream()));
        assertEquals(0,exit);
        return Main.JSON.readTree(out.toByteArray()).path("input").asText();
      }));
      java.util.Set<String> names=new java.util.HashSet<>();
      for(java.util.concurrent.Future<String> task:tasks)names.add(task.get());
      assertEquals(4,names.size());
    } finally { pool.shutdownNow(); }
  }

  @Test void timestampUsesStandardJdbcGetterAndOracleDatePreservesTime() throws Exception {
    Timestamp timestamp=Timestamp.valueOf("2026-12-19 14:25:30.123");
    ResultSet rs=(ResultSet)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSet.class},(proxy,method,args)-> {
      if(method.getName().equals("getTimestamp")) return timestamp;
      if(method.getName().equals("getObject")) throw new AssertionError("Unexpected getObject");
      throw new UnsupportedOperationException(method.getName());
    });
    ResultSetMetaData metadata=(ResultSetMetaData)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(proxy,method,args)-> {
      if(method.getName().equals("getColumnType")) return Types.TIMESTAMP;
      if(method.getName().equals("getColumnTypeName")) return "TIMESTAMP";
      throw new UnsupportedOperationException(method.getName());
    });
    assertEquals(timestamp,Main.readColumn(rs,metadata,1,true));
    ResultSetMetaData zonedMetadata=(ResultSetMetaData)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(proxy,method,args)-> {
      if(method.getName().equals("getColumnType")) return Types.TIMESTAMP;
      if(method.getName().equals("getColumnTypeName")) return "TIMESTAMP WITH TIME ZONE";
      throw new UnsupportedOperationException(method.getName());
    });
    assertThrows(SQLException.class,()->Main.readColumn(rs,zonedMetadata,1,true));
    ResultSetMetaData dateMetadata=(ResultSetMetaData)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(proxy,method,args)-> {
      if(method.getName().equals("getColumnType")) return Types.DATE;
      if(method.getName().equals("getColumnTypeName")) return "DATE";
      throw new UnsupportedOperationException(method.getName());
    });
    assertEquals(timestamp,Main.readColumn(rs,dateMetadata,1,true));
    com.fasterxml.jackson.databind.node.ObjectNode row=Main.JSON.createObjectNode();
    Main.putColumn(row,"date",Main.readColumn(rs,dateMetadata,1,true));
    assertEquals("2026-12-19 14:25:30.123",row.path("date").asText());
  }

  @Test void jdbcTypesRetainNullPrecisionAndOutputRepresentation() throws Exception {
    try(Connection db=DriverManager.getConnection("jdbc:h2:mem:typed");
        Statement st=db.createStatement();
        ResultSet rs=st.executeQuery("SELECT CAST('日本' AS VARCHAR) AS S, CAST(0 AS INTEGER) AS I, CAST(NULL AS INTEGER) AS NI, CAST(9223372036854775807 AS BIGINT) AS L, CAST(12345678901234567890.12345 AS DECIMAL(25,5)) AS D, CAST(NULL AS DECIMAL(25,5)) AS ND, CAST(FALSE AS BOOLEAN) AS B, CAST(NULL AS BOOLEAN) AS NB, CAST(1.25 AS REAL) AS F, CAST(2.5 AS DOUBLE) AS DBL, DATE '2026-12-19' AS DT, TIMESTAMP '2026-12-19 14:25:30' AS TS")) {
      assertTrue(rs.next());
      ResultSetMetaData md=rs.getMetaData();
      com.fasterxml.jackson.databind.node.ObjectNode row=Main.JSON.createObjectNode();
      for(int i=1;i<=md.getColumnCount();i++) Main.putColumn(row,md.getColumnLabel(i),Main.readColumn(rs,md,i,false));
      assertEquals("日本",row.path("S").asText());
      assertEquals(0,row.path("I").asInt());assertTrue(row.path("NI").isNull());
      assertEquals(Long.MAX_VALUE,row.path("L").asLong());
      assertEquals("12345678901234567890.12345",row.path("D").asText());
      assertTrue(row.path("ND").isNull());assertFalse(row.path("B").asBoolean());assertTrue(row.path("NB").isNull());
      assertEquals(1.25,row.path("F").asDouble(),0.00001);
      assertEquals(2.5,row.path("DBL").asDouble(),0.00001);
      assertEquals("2026-12-19",row.path("DT").asText());
      assertTrue(row.path("TS").asText().startsWith("2026-12-19 14:25:30"));
    }
  }
  @Test void unsupportedJdbcTypesAreRejectedWithoutRetrievingValues() throws Exception {
    ResultSet rs=(ResultSet)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSet.class},(proxy,method,args)-> {
      throw new AssertionError("Unexpected result retrieval: "+method.getName());
    });
    ResultSetMetaData md=(ResultSetMetaData)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(proxy,method,args)-> {
      if(method.getName().equals("getColumnType")) return Types.CLOB;
      if(method.getName().equals("getColumnTypeName")) return "CLOB";
      throw new UnsupportedOperationException(method.getName());
    });
    assertThrows(SQLException.class,()->Main.readColumn(rs,md,1,false));
  }


  @Test void unknownMetadataValuesArePreserved() throws Exception {
    ResultSetMetaData md=(ResultSetMetaData)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(proxy,method,args)-> {
      switch(method.getName()) {
        case "getColumnCount": return 1;
        case "getColumnLabel": case "getColumnName": return "A";
        case "getCatalogName": case "getSchemaName": case "getTableName": return "";
        case "getColumnType": return Types.NUMERIC;
        case "getColumnTypeName": return "NUMBER";
        case "getPrecision": case "getScale": throw new SQLFeatureNotSupportedException();
        case "isNullable": return ResultSetMetaData.columnNullableUnknown;
        default: throw new UnsupportedOperationException(method.getName());
      }
    });
    JsonNode column=Main.columnMetadata(md,"query").path("columns").get(0);
    assertTrue(column.path("precision").isNull());assertTrue(column.path("scale").isNull());
    assertEquals("unknown",column.path("nullable").asText());
  }
  @Test void unsupportedResultTypesAreRejectedBeforeFetchingRows() throws Exception {
    ResultSetMetaData md=(ResultSetMetaData)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(proxy,method,args)-> {
      switch(method.getName()) {
        case "getColumnCount": return 1;
        case "getColumnLabel": return "CLOB_VALUE";
        case "getColumnType": return Types.CLOB;
        case "getColumnTypeName": return "CLOB";
        default: throw new UnsupportedOperationException(method.getName());
      }
    });
    SQLException error=assertThrows(SQLException.class,()->Main.validateResultMetadata(md,false));
    assertEquals("MKR03",error.getSQLState());
    assertEquals("JDBC_ERROR",Main.diagnosticCode(error));
    assertEquals("JDBC_TIMEOUT",Main.diagnosticCode(new SQLTimeoutException()));
  }
  @Test void metadataOnlyCollisionDoesNotOverwriteEarlierRun() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    String date=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
    Path dir=root.resolve("workplace").resolve(date).resolve("miku-rdb-query"); Files.createDirectories(dir);
    Path old=dir.resolve("miku-rdb-query-"+date+"-00001-metadata.json");
    Files.write(old,"old".getBytes(StandardCharsets.UTF_8));
    String jar=Paths.get(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    com.fasterxml.jackson.databind.node.ObjectNode cfg=Main.JSON.createObjectNode();
    com.fasterxml.jackson.databind.node.ObjectNode conn=cfg;
    conn.put("url","jdbc:h2:mem:metadata_collision");conn.put("driverClass","org.h2.Driver");conn.put("driverJar",jar);
    Path config=root.resolve("config.json");Files.write(config,Main.JSON.writeValueAsBytes(cfg));
    ByteArrayOutputStream out=new ByteArrayOutputStream();
    int exit=Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream("{\"sql\":\"SELECT 1\",\"parameters\":[]}".getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(new ByteArrayOutputStream()));
    assertEquals(0,exit);
    assertTrue(Main.JSON.readTree(out.toByteArray()).path("metadata").asText().endsWith("-00002-metadata.json"));
    assertEquals("old",new String(Files.readAllBytes(old),StandardCharsets.UTF_8));
    out.reset();
    String duplicate="{\"sql\":\"SELECT 1 AS X, 2 AS X\",\"parameters\":[]}";
    exit=Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream(duplicate.getBytes(StandardCharsets.UTF_8)),new PrintStream(out),new PrintStream(new ByteArrayOutputStream()));
    assertEquals(5,exit);
    JsonNode failed=Main.JSON.readTree(out.toByteArray());
    JsonNode failedStatus=Main.JSON.readTree(Files.readAllBytes(Paths.get(failed.path("status").asText())));
    assertFalse(failedStatus.path("resultComplete").asBoolean());
    assertEquals("JDBC_ERROR",failedStatus.path("diagnosticCode").asText());
    assertEquals("MKR01",failedStatus.path("sqlState").asText());
    assertEquals("metadata",failedStatus.path("phase").asText());
    assertEquals(2,Main.JSON.readTree(Files.readAllBytes(Paths.get(failed.path("metadata").asText()))).path("columns").size());
  }
  @Test void metadataMustAlsoBeIgnored() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),("/workplace/**\n!/workplace/**/\n!/workplace/**/*-metadata.json\n").getBytes(StandardCharsets.UTF_8));
    String date=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
    Path dir=root.resolve("workplace").resolve(date).resolve("miku-rdb-query");
    assertTrue(Main.ignoredAndUntracked(root,dir.resolve("miku-rdb-query-"+date+"-00001.json")));
    assertFalse(Main.ignoredAndUntracked(root,dir.resolve("miku-rdb-query-"+date+"-00001-metadata.json")));
    Path config=root.resolve("config.json");
    Files.write(config,"{\"url\":\"x\",\"driverClass\":\"x\",\"driverJar\":\"x\"}".getBytes(StandardCharsets.UTF_8));
    int exit=Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream("{\"sql\":\"SELECT 1\",\"parameters\":[]}".getBytes(StandardCharsets.UTF_8)),new PrintStream(new ByteArrayOutputStream()),new PrintStream(new ByteArrayOutputStream()));
    assertEquals(2,exit);
    assertFalse(Files.exists(dir));
  }


  @Test void rejectsLegacyConnectionFlagAndNestedConfiguration() throws Exception {
    assertEquals(0,new ProcessBuilder("git","init","-q",root.toString()).start().waitFor());
    Files.write(root.resolve(".gitignore"),"workplace/\n".getBytes(StandardCharsets.UTF_8));
    Path config=root.resolve("config.json");
    Files.write(config,"{\"connections\":{\"test\":{\"url\":\"jdbc:h2:mem:test\",\"driverClass\":\"org.h2.Driver\",\"driverJar\":\"example.jar\"}}}".getBytes(StandardCharsets.UTF_8));
    String query="{\"sql\":\"SELECT 1\",\"parameters\":[]}";
    PrintStream out=new PrintStream(new ByteArrayOutputStream()), err=new PrintStream(new ByteArrayOutputStream());
    assertEquals(2,Main.run(new String[]{"query","--project-root",root.toString(),"--config",config.toString(),"--input","-"},new ByteArrayInputStream(query.getBytes(StandardCharsets.UTF_8)),out,err));
    assertEquals(2,Main.run(new String[]{"query","--project-root",root.toString(),"--connection","test","--config",config.toString(),"--input","-"},new ByteArrayInputStream(query.getBytes(StandardCharsets.UTF_8)),out,err));
    assertFalse(Files.exists(root.resolve("workplace")));
  }


  @Test void nonPositiveQueryTimeoutDefaultsToThirtySeconds() {
    assertEquals(30, QueryLimits.normalizeQueryTimeoutSeconds(0));
    assertEquals(30, QueryLimits.normalizeQueryTimeoutSeconds(-1));
    assertEquals(30, QueryLimits.normalizeQueryTimeoutSeconds(Integer.MIN_VALUE));
    assertEquals(1, QueryLimits.normalizeQueryTimeoutSeconds(1));
    assertEquals(180, QueryLimits.normalizeQueryTimeoutSeconds(180));
  }

  @Test void connectionConfigValidatesQueryTimeout() throws Exception {
    Path file = root.resolve("config.json");
    String base = "\"url\":\"jdbc:h2:mem:test\",\"driverClass\":\"org.h2.Driver\",\"driverJar\":\"h2.jar\"";
    Files.write(file, ("{" + base + "}").getBytes(StandardCharsets.UTF_8));
    assertEquals(180, ConnectionConfig.read(file.toString()).queryTimeoutSeconds);
    for (String value : new String[] {"0", "-1", "-2147483648"}) {
      Files.write(file, ("{" + base + ",\"queryTimeoutSeconds\":" + value + "}").getBytes(StandardCharsets.UTF_8));
      assertEquals(30, ConnectionConfig.read(file.toString()).queryTimeoutSeconds);
    }
    Files.write(file, ("{" + base + ",\"queryTimeoutSeconds\":42}").getBytes(StandardCharsets.UTF_8));
    assertEquals(42, ConnectionConfig.read(file.toString()).queryTimeoutSeconds);
    assertEquals(42, ConnectionConfig.read(file.toString()).snapshot.path("queryTimeoutSeconds").asInt());
    assertTrue(ConnectionConfig.read(file.toString()).snapshot.path("oracleReadTimeoutSeconds").isNull());
    assertEquals(136, ConnectionConfig.read(file.toString()).snapshot.path("processTimeoutSeconds").asInt());
    Files.write(file, ("{" + base + ",\"queryTimeoutSeconds\":1073741}").getBytes(StandardCharsets.UTF_8));
    assertEquals(1073741, ConnectionConfig.read(file.toString()).queryTimeoutSeconds);
    Files.write(file, ("{" + base + ",\"queryTimeoutSeconds\":42}").getBytes(StandardCharsets.UTF_8));
    assertEquals(136000L, Main.processTimeoutMillis(ConnectionConfig.read(file.toString()).queryTimeoutSeconds));
    for (String value : new String[] {"1.5", "null", "\"10\"", "1073742", "2147483647", "2147483648"}) {
      Files.write(file, ("{" + base + ",\"queryTimeoutSeconds\":" + value + "}").getBytes(StandardCharsets.UTF_8));
      assertThrows(IllegalArgumentException.class, () -> ConnectionConfig.read(file.toString()));
    }
  }

  @Test void configuresOracleThinReadTimeoutOnly() {
    java.util.Properties oracle = new java.util.Properties();
    JdbcSession.configureReadTimeout("jdbc:oracle:thin:@localhost:1521/service", oracle, 42);
    assertEquals("84000", oracle.getProperty("oracle.jdbc.ReadTimeout"));
    java.util.Properties h2 = new java.util.Properties();
    JdbcSession.configureReadTimeout("jdbc:h2:mem:test", h2, 42);
    assertNull(h2.getProperty("oracle.jdbc.ReadTimeout"));
    java.util.Properties oci = new java.util.Properties();
    JdbcSession.configureReadTimeout("jdbc:oracle:oci:@service", oci, 42);
    assertNull(oci.getProperty("oracle.jdbc.ReadTimeout"));
  }

  @Test void processWatchdogHaltsStalledJvmAndAllowsNormalExit() throws Exception {
    String javaBin = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
    String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    Process stalled = new ProcessBuilder(javaBin, "-cp", classpath, WatchdogProbe.class.getName()).start();
    try {
      assertTrue(stalled.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(7, stalled.exitValue());
    } finally { stalled.destroyForcibly(); }
    Process normal = new ProcessBuilder(javaBin, "-cp", classpath, WatchdogProbe.class.getName(), "normal").start();
    try {
      assertTrue(normal.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(0, normal.exitValue());
    } finally { normal.destroyForcibly(); }
    Process extended = new ProcessBuilder(javaBin, "-cp", classpath, WatchdogProbe.class.getName(), "extend").start();
    try {
      assertTrue(extended.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(0, extended.exitValue());
    } finally { extended.destroyForcibly(); }
  }

  @Test void reportsReleaseVersion() throws Exception {
    ByteArrayOutputStream output=new ByteArrayOutputStream();
    assertEquals(0,Main.run(new String[]{"--version"},new ByteArrayInputStream(new byte[0]),new PrintStream(output),new PrintStream(new ByteArrayOutputStream())));
    assertEquals("0.4.6",output.toString("UTF-8").trim());
  }

}
