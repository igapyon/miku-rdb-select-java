package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

public final class Main {
    static final ObjectMapper JSON = new ObjectMapper();
    static final long MAX_BYTES = 64L * 1024 * 1024;
    static final int MAX_ROWS = 10000;
    static final String USAGE = "Usage: java -jar miku-rdb-select.jar query --project-root DIR --config FILE --input FILE|-";
    public static void main(String[] args) { System.exit(run(args, System.in, System.out, System.err)); }

    static int run(String[] args, InputStream stdin, PrintStream stdout, PrintStream stderr) {
        if (args.length == 1 && "--help".equals(args[0])) { stdout.println(USAGE); return 0; }
        if (args.length == 1 && "--version".equals(args[0])) { stdout.println("0.1.0-SNAPSHOT"); return 0; }
        Path inputPath = null, rowsPath = null, statusPath = null, metadataPath = null;
        boolean metadataWritten = false;
        ObjectNode status = JSON.createObjectNode();
        int rows = 0; long bytes = 0;
        try {
            if (args.length != 7 || !"query".equals(args[0])) throw new IllegalArgumentException(USAGE);
            Map<String,String> opts = new HashMap<>();
            for (int i=1;i<args.length;i+=2) {
                if (!Arrays.asList("--project-root","--config","--input").contains(args[i]) || opts.put(args[i],args[i+1]) != null)
                    throw new IllegalArgumentException("Invalid options");
            }
            if (opts.size()!=3) throw new IllegalArgumentException(USAGE);
            Path root=Paths.get(opts.get("--project-root")).toRealPath();
            byte[] input = "-".equals(opts.get("--input")) ? readBounded(stdin, 1024*1024) : readBounded(Files.newInputStream(Paths.get(opts.get("--input"))),1024*1024);
            JsonNode request = JSON.readTree(input);
            if (request==null || !request.isObject() || !request.path("sql").isTextual() || request.path("sql").asText().trim().isEmpty() || !request.path("parameters").isArray())
                throw new IllegalArgumentException("Expected sql and parameters array");
            rejectUnknown(request, "sql", "parameters");
            for (JsonNode parameter : request.path("parameters")) validateParameter(parameter);
            JsonNode connection;
            try (InputStream configInput = Files.newInputStream(Paths.get(opts.get("--config")))) {
                connection = JSON.readTree(configInput);
            }
            if (connection == null || !connection.isObject())
                throw new IllegalArgumentException("Invalid connection settings");
            rejectUnknown(connection, "url", "driverClass", "driverJar", "user", "passwordEnv");
            for (String field : Arrays.asList("url", "driverClass", "driverJar")) {
                if (!connection.path(field).isTextual() || connection.path(field).asText().trim().isEmpty())
                    throw new IllegalArgumentException("Missing connection settings");
            }
            for (String field : Arrays.asList("user", "passwordEnv")) {
                if (connection.has(field) && (!connection.path(field).isTextual() || connection.path(field).asText().trim().isEmpty()))
                    throw new IllegalArgumentException("Invalid connection settings");
            }
            String date=LocalDate.now(ZoneId.of("Asia/Tokyo")).format(DateTimeFormatter.BASIC_ISO_DATE);
            Path dir=root.resolve("workplace").resolve(date).resolve("miku-rdb-query");
            String prefix="miku-rdb-query-"+date+"-";
            for (int number=1; number<=99999; number++) {
                String stem=prefix+String.format(Locale.ROOT,"%05d",number);
                Path candidate=dir.resolve(stem+".json");
                if (!ignoredAndUntracked(root, candidate) || !ignoredAndUntracked(root, dir.resolve(stem+"-rows.jsonl")) || !ignoredAndUntracked(root,dir.resolve(stem+"-status.json")) || !ignoredAndUntracked(root,dir.resolve(stem+"-metadata.json")))
                    throw new IllegalArgumentException("Output paths must be Git-ignored and untracked");
                Files.createDirectories(dir);
                boolean occupied=false;
                try (DirectoryStream<Path> stream=Files.newDirectoryStream(dir,stem+"*")) { occupied=stream.iterator().hasNext(); }
                if (occupied) continue;
                try { Files.write(candidate,input,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE); inputPath=candidate; break; }
                catch (FileAlreadyExistsException e) { /* another process reserved it */ }
            }
            if (inputPath==null) throw new IOException("Daily sequence exhausted");
            String stem=inputPath.getFileName().toString().replaceFirst("\\.json$","");
            rowsPath=dir.resolve(stem+"-rows.jsonl"); statusPath=dir.resolve(stem+"-status.json");
            metadataPath=dir.resolve(stem+"-metadata.json");
            status.put("schemaVersion",1); status.put("queryId",stem);
            URL url=Paths.get(connection.path("driverJar").asText()).toAbsolutePath().toUri().toURL();
            try (URLClassLoader loader=new URLClassLoader(new URL[]{url},Main.class.getClassLoader())) {
                Driver driver=(Driver)Class.forName(connection.path("driverClass").asText(),true,loader).getDeclaredConstructor().newInstance();
                Properties properties=new Properties();
                if(connection.path("user").isTextual()) properties.setProperty("user",connection.path("user").asText());
                if(connection.path("passwordEnv").isTextual()) {
                    String password=System.getenv(connection.path("passwordEnv").asText());
                    if(password==null) throw new IllegalArgumentException("Password environment variable is missing");
                    properties.setProperty("password",password);
                }
                try (Connection db=driver.connect(connection.path("url").asText(),properties)) {
                    if(db==null) throw new SQLException("Driver does not accept connection URL");
                    boolean oracle = db.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("oracle");
                    try (PreparedStatement ps=db.prepareStatement(request.path("sql").asText())) {
                        ps.setQueryTimeout(180);
                        int index=1; for(JsonNode p:request.path("parameters")) bind(ps,index++,p);
                        try (ResultSet rs=ps.executeQuery(); OutputStream out=Files.newOutputStream(rowsPath,StandardOpenOption.CREATE_NEW)) {
                            ResultSetMetaData md=rs.getMetaData();
                            Files.write(metadataPath, JSON.writeValueAsBytes(columnMetadata(md,stem)),
                                    StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                            metadataWritten = true;
                            Set<String> labels=new HashSet<>();
                            for(int i=1;i<=md.getColumnCount();i++) if(!labels.add(md.getColumnLabel(i))) throw new SQLException("Duplicate column label");
                            String outcome="success";
                            while(rs.next()) {
                                if(rows==MAX_ROWS) { outcome="row_limit"; break; }
                                ObjectNode row=JSON.createObjectNode();
                                for(int i=1;i<=md.getColumnCount();i++) putColumn(row,md.getColumnLabel(i),readColumn(rs,md,i,oracle));
                                LimitedBuffer buffer = new LimitedBuffer(MAX_BYTES - bytes);
                                try { JSON.writeValue(buffer, row); buffer.write('\n'); }
                                catch (OutputLimit ex) { outcome="byte_limit"; break; }
                                byte[] line=buffer.bytes();
                                out.write(line); bytes+=line.length; rows++;
                            }
                            status.put("status",outcome); status.put("resultComplete","success".equals(outcome));
                        }
                    }
                }
            }
        } catch (Exception ex) {
            String outcome=ex instanceof SQLTimeoutException ? "timeout" : ex instanceof SQLException ? "sql_error" : ex instanceof IllegalArgumentException ? "rejected" : "internal_error";
            status.put("status",outcome); status.put("resultComplete",false);
            stderr.println("Query failed: "+outcome);
        }
        status.put("rowsEmitted",rows); status.put("bytesEmitted",bytes);
        if(statusPath!=null) {
            try {
                Files.write(statusPath,JSON.writeValueAsBytes(status),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                ObjectNode result=JSON.createObjectNode(); result.put("input",inputPath.toString()); result.put("status",statusPath.toString());
                if(rowsPath!=null && Files.exists(rowsPath)) result.put("rows",rowsPath.toString());
                if(metadataWritten) result.put("metadata",metadataPath.toString());
                stdout.println(JSON.writeValueAsString(result));
            } catch(IOException ex) { stderr.println("Cannot write status"); return 6; }
        }
        String outcome=status.path("status").asText();
        if("success".equals(outcome))return 0;
        if("rejected".equals(outcome))return 2;
        if("row_limit".equals(outcome)||"byte_limit".equals(outcome))return 3;
        if("timeout".equals(outcome))return 4;
        if("sql_error".equals(outcome))return 5;
        return 6;
    }
    static ObjectNode columnMetadata(ResultSetMetaData md, String queryId) throws SQLException {
        ObjectNode result = JSON.createObjectNode();
        result.put("schemaVersion", 1);
        result.put("queryId", queryId);
        ArrayNode columns = result.putArray("columns");
        for (int index = 1; index <= md.getColumnCount(); index++) {
            ObjectNode column = columns.addObject();
            column.put("index", index);
            column.put("label", md.getColumnLabel(index));
            column.put("jdbcType", md.getColumnType(index));
            column.put("typeName", md.getColumnTypeName(index));
            try { column.put("precision", md.getPrecision(index)); }
            catch (SQLFeatureNotSupportedException ex) { column.putNull("precision"); }
            try { column.put("scale", md.getScale(index)); }
            catch (SQLFeatureNotSupportedException ex) { column.putNull("scale"); }
            int nullable;
            try { nullable = md.isNullable(index); }
            catch (SQLFeatureNotSupportedException ex) { nullable = ResultSetMetaData.columnNullableUnknown; }
            column.put("nullable", nullable == ResultSetMetaData.columnNoNulls ? "no"
                    : nullable == ResultSetMetaData.columnNullable ? "yes" : "unknown");
        }
        return result;
    }

    static final class OutputLimit extends IOException {}
    static final class LimitedBuffer extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final long max;
        LimitedBuffer(long max) { this.max=max; }
        @Override public void write(int value) throws IOException {
            if ((long)buffer.size()+1>max) throw new OutputLimit();
            buffer.write(value);
        }
        @Override public void write(byte[] value,int offset,int length) throws IOException {
            if ((long)buffer.size()+length>max) throw new OutputLimit();
            buffer.write(value,offset,length);
        }
        byte[] bytes() { return buffer.toByteArray(); }
    }
    static byte[] readBounded(InputStream in,int limit)throws IOException {
        try(InputStream stream=in; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[8192]; int n; while((n=stream.read(buf))!=-1){if(out.size()+n>limit)throw new IllegalArgumentException("Input too large");out.write(buf,0,n);} return out.toByteArray();
        }
    }
    static boolean ignoredAndUntracked(Path root,Path path)throws Exception {
        String relative=root.relativize(path).toString();
        Process p=new ProcessBuilder("git","-C",root.toString(),"check-ignore","-q","--",relative).start(); if(p.waitFor()!=0)return false;
        Process tracked=new ProcessBuilder("git","-C",root.toString(),"ls-files","--error-unmatch","--",relative).redirectErrorStream(true).start();
        try(InputStream in=tracked.getInputStream()){while(in.read()!=-1){}}
        return tracked.waitFor()!=0;
    }
    static void rejectUnknown(JsonNode node,String... keys) {
        Set<String> allowed=new HashSet<>(Arrays.asList(keys)); Iterator<String> fields=node.fieldNames();
        while(fields.hasNext()) if(!allowed.contains(fields.next()))throw new IllegalArgumentException("Unknown field");
    }
    static void validateParameter(JsonNode p) {
        if(!p.isObject() || !p.path("type").isTextual() || !p.has("value"))throw new IllegalArgumentException("Invalid parameter");
        rejectUnknown(p,"type","value");
        if(!Arrays.asList("INTEGER","BIGINT","DECIMAL","VARCHAR","DATE","TIMESTAMP").contains(p.path("type").asText()))throw new IllegalArgumentException("Unsupported type");
    }
    static void bind(PreparedStatement ps,int index,JsonNode p)throws SQLException {
        String type=p.path("type").asText(); JsonNode value=p.get("value");
        int sqltype="INTEGER".equals(type)?Types.INTEGER:"BIGINT".equals(type)?Types.BIGINT:"DECIMAL".equals(type)?Types.DECIMAL:"DATE".equals(type)?Types.DATE:"TIMESTAMP".equals(type)?Types.TIMESTAMP:Types.VARCHAR;
        if(value.isNull()){ps.setNull(index,sqltype);return;}
        try {
            switch(type) {
                case "INTEGER": if(!value.canConvertToInt() || !value.isIntegralNumber())throw new IllegalArgumentException(); ps.setInt(index,value.intValue()); break;
                case "BIGINT": if(!value.canConvertToLong() || !value.isIntegralNumber())throw new IllegalArgumentException(); ps.setLong(index,value.longValue());break;
                case "DECIMAL": if(!value.isTextual())throw new IllegalArgumentException();ps.setBigDecimal(index,new BigDecimal(value.asText()));break;
                case "DATE": if(!value.isTextual())throw new IllegalArgumentException();ps.setDate(index,java.sql.Date.valueOf(value.asText()));break;
                case "TIMESTAMP": if(!value.isTextual())throw new IllegalArgumentException();ps.setTimestamp(index,Timestamp.valueOf(value.asText().replace('T',' ')));break;
                default: if(!value.isTextual())throw new IllegalArgumentException();ps.setString(index,value.asText());
            }
        } catch(IllegalArgumentException ex) {throw new IllegalArgumentException("Invalid parameter value");}
    }
    static Object readColumn(ResultSet rs, ResultSetMetaData md, int index, boolean oracle) throws SQLException {
        int type = md.getColumnType(index);
        String name = md.getColumnTypeName(index);
        if (oracle && name != null && name.toUpperCase(Locale.ROOT).contains("TIME ZONE"))
            throw new SQLException("Unsupported time-zone column");
        // Oracle DATE contains a time component even when reported as JDBC DATE.
        if (oracle && "DATE".equalsIgnoreCase(name)) return rs.getTimestamp(index);
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NVARCHAR: case Types.LONGNVARCHAR:
                return rs.getString(index);
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: {
                int value = rs.getInt(index);
                return rs.wasNull() ? null : Integer.valueOf(value);
            }
            case Types.BIGINT: {
                long value = rs.getLong(index);
                return rs.wasNull() ? null : Long.valueOf(value);
            }
            case Types.NUMERIC: case Types.DECIMAL:
                return rs.getBigDecimal(index);
            case Types.REAL: {
                float value = rs.getFloat(index);
                if (rs.wasNull()) return null;
                if (Float.isNaN(value) || Float.isInfinite(value)) throw new SQLException("Unsupported non-finite number");
                return Float.valueOf(value);
            }
            case Types.FLOAT: case Types.DOUBLE: {
                double value = rs.getDouble(index);
                if (rs.wasNull()) return null;
                if (Double.isNaN(value) || Double.isInfinite(value)) throw new SQLException("Unsupported non-finite number");
                return Double.valueOf(value);
            }
            case Types.BIT: case Types.BOOLEAN: {
                boolean value = rs.getBoolean(index);
                return rs.wasNull() ? null : Boolean.valueOf(value);
            }
            case Types.DATE: return rs.getDate(index);
            case Types.TIME: return rs.getTime(index);
            case Types.TIMESTAMP: return rs.getTimestamp(index);
            case Types.NULL: return null;
            default: throw new SQLException("Unsupported JDBC column type");
        }
    }
    static void putColumn(ObjectNode row,String label,Object value)throws SQLException {
        if(value==null)row.putNull(label);
        else if(value instanceof String)row.put(label,(String)value);
        else if(value instanceof BigDecimal)row.put(label,((BigDecimal)value).toPlainString());
        else if(value instanceof Number || value instanceof Boolean)row.set(label,JSON.valueToTree(value));
        else if(value instanceof java.sql.Date || value instanceof Timestamp || value instanceof Time)row.put(label,value.toString());
        else throw new SQLException("Unsupported column type");
    }
}
