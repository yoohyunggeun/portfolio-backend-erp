package dev.portfolio.erp;
import java.sql.*;import java.security.SecureRandom;import java.nio.file.*;import java.util.*;import java.time.*;import com.fasterxml.jackson.databind.ObjectMapper;import org.flywaydb.core.Flyway;
final class Bootstrap{
 static String secret(){byte[] b=new byte[32];new SecureRandom().nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
 static void run()throws Exception{
  String url=Guard.env("ERP_DB_URL"),password=Guard.env("ERP_DB_PASSWORD"),rootPassword=Guard.env("ERP_ROOT_PASSWORD");Path descriptor=Path.of(Guard.env("ERP_DESCRIPTOR"));if(Files.exists(descriptor)||!password.matches("[A-Za-z0-9_-]{43}")||!rootPassword.matches("[A-Za-z0-9_-]{43}"))throw new IllegalStateException("fresh_fixture_required");
  try(Connection c=DriverManager.getConnection(url.replace("/erp_sandbox?","/?"),"root","");Statement st=c.createStatement()){
   try(ResultSet r=st.executeQuery("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='erp_sandbox'")){r.next();if(r.getInt(1)!=0)throw new IllegalStateException("existing_schema_rejected");}st.execute("CREATE DATABASE erp_sandbox CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs");
  }
  Flyway.configure().dataSource(url,"root","").locations("classpath:db/migration").target("005").load().migrate();
  String orgA="41000000-0000-0000-0000-000000000001",orgB="41000000-0000-0000-0000-000000000002",managerA="42000000-0000-0000-0000-000000000001",salesA="42000000-0000-0000-0000-000000000002",managerB="42000000-0000-0000-0000-000000000003";Map<String,String> sessions=new LinkedHashMap<>();
  try(Connection c=DriverManager.getConnection(url,"root","");Statement st=c.createStatement()){
   st.executeUpdate("INSERT INTO organization VALUES('"+orgA+"','유통 데모 A'),('"+orgB+"','독립 데모 B')");st.executeUpdate("INSERT INTO app_user VALUES('"+managerA+"','재고 관리자'),('"+salesA+"','영업 담당'),('"+managerB+"','B 관리자')");
   st.executeUpdate("INSERT INTO membership VALUES('"+orgA+"','"+managerA+"','MANAGER'),('"+orgA+"','"+salesA+"','SALES'),('"+orgB+"','"+managerB+"','MANAGER')");
   for(String role:List.of("managerA","salesA","managerB","expired","revoked")){String token=secret();sessions.put(role,token);try(PreparedStatement p=c.prepareStatement("INSERT INTO app_session VALUES(?,?,?,?,?)")){p.setString(1,ErpService.sha(token));p.setString(2,role.equals("managerB")?orgB:orgA);p.setString(3,role.equals("salesA")?salesA:role.equals("managerB")?managerB:managerA);p.setTimestamp(4,Timestamp.from(Instant.now().plusSeconds(role.equals("expired")?-60:3600)));p.setTimestamp(5,role.equals("revoked")?Timestamp.from(Instant.now()):null);p.executeUpdate();}}
   st.execute("CREATE USER 'erp_runtime'@'localhost' IDENTIFIED BY '"+password+"'");
   for(String table:List.of("organization","app_user","membership","app_session","product","inventory","sales_order","order_line","stock_movement","order_event","product_event","idempotency_record","deletion_record","flyway_schema_history"))st.execute("GRANT SELECT ON erp_sandbox."+table+" TO 'erp_runtime'@'localhost'");
   st.execute("GRANT UPDATE(token_hash) ON erp_sandbox.app_session TO 'erp_runtime'@'localhost'");st.execute("GRANT UPDATE(role) ON erp_sandbox.membership TO 'erp_runtime'@'localhost'");
   for(String table:List.of("product","inventory","sales_order"))st.execute("GRANT INSERT,UPDATE ON erp_sandbox."+table+" TO 'erp_runtime'@'localhost'");
   for(String table:List.of("order_line","stock_movement","order_event","product_event","idempotency_record"))st.execute("GRANT INSERT ON erp_sandbox."+table+" TO 'erp_runtime'@'localhost'");
   st.execute("GRANT UPDATE(sale_unit_price,cost_unit_price,tax_type,tax_rate_bps,supply_amount,tax_amount,total_amount) ON erp_sandbox.order_line TO 'erp_runtime'@'localhost'");

   for(String table:List.of("product","inventory","sales_order","order_line","order_event","product_event"))st.execute("GRANT DELETE ON erp_sandbox."+table+" TO 'erp_runtime'@'localhost'");
   st.execute("GRANT INSERT ON erp_sandbox.deletion_record TO 'erp_runtime'@'localhost'");
   st.execute("GRANT UPDATE(order_id,deleted_order_id) ON erp_sandbox.stock_movement TO 'erp_runtime'@'localhost'");
   st.execute("GRANT UPDATE(response_json,response_status,etag) ON erp_sandbox.idempotency_record TO 'erp_runtime'@'localhost'");
   st.execute("ALTER USER 'root'@'localhost' IDENTIFIED BY '"+rootPassword+"'");
  }
  Map<String,Object> f=new LinkedHashMap<>();f.put("syntheticOnly",true);f.put("apiUrl","http://127.0.0.1:3410");f.put("organizationA",orgA);f.put("organizationB",orgB);f.put("managerAUser",managerA);f.put("salesAUser",salesA);f.put("managerBUser",managerB);f.put("sessions",sessions);f.put("sessionExpiresAt",Instant.now().plusSeconds(3600).toString());f.put("dbUrl",url);f.put("dbRootPassword",rootPassword);f.put("dbRuntimePassword",password);new ObjectMapper().writeValue(descriptor.toFile(),f);
 }
}
