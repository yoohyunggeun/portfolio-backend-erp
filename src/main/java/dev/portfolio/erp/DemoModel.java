package dev.portfolio.erp;
import java.time.*;import java.sql.Timestamp;import java.util.*;
/** Fixed organization adapter. Entire visitor cleanup differs from business purge. */
final class DemoModel{
 static boolean task(){return false;}
 static String dbUrl(){return Guard.env("ERP_DB_URL");}
 static Map<String,String> roles(){return Map.of("managerA","MANAGER","salesA","SALES");}
 static String display(String key){return key.equals("managerA")?"재고 관리자":"영업 담당";}
 static void seed(DemoService d,String space,String scope,Instant end){
  d.db.update("INSERT INTO organization(id,name) VALUES(?,?)",scope,"나의 재고·주문 체험");
  for(var r:new TreeMap<>(roles()).entrySet()){String id=UUID.randomUUID().toString();d.db.update("INSERT INTO app_user(id,display_name) VALUES(?,?)",id,display(r.getKey()));d.db.update("INSERT INTO membership VALUES(?,?,?)",scope,id,r.getValue());d.db.update("INSERT INTO demo_actor(space_id,actor_key,user_id,role,display_name) VALUES(?,?,?,?,?)",space,r.getKey(),id,r.getValue(),display(r.getKey()));d.db.update("INSERT INTO app_session(token_hash,organization_id,user_id,expires_at,revoked_at) VALUES(?,?,?,?,NULL)",DemoService.sha(d.token(space,r.getKey())),scope,id,Timestamp.from(end));}
  String item=UUID.randomUUID().toString();d.db.update("INSERT INTO product(id,organization_id,sku,name,version,created_at,updated_at,cost_unit_price,sale_unit_price,tax_type,tax_rate_bps) VALUES(?,?,?,?,1,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),6000,10000,'TAXABLE',1000)",item,scope,"BOX-STANDARD","표준 포장 상자");d.db.update("INSERT INTO inventory(product_id,organization_id) VALUES(?,?)",item,scope);
 }
 static void clean(DemoService d,String space,String scope){
  if(d.db.queryForObject("SELECT COUNT(*) FROM demo_space WHERE id=? AND scope_id=? AND state='DRAINING'",Long.class,space,scope)!=1)throw new IllegalStateException("demo_cleanup_scope");
  var actors=d.db.queryForList("SELECT user_id FROM demo_actor WHERE space_id=?",space);
  for(var a:actors)if(d.db.queryForObject("SELECT COUNT(*) FROM membership WHERE user_id=? AND organization_id<>?",Long.class,a.get("user_id"),scope)!=0)throw new IllegalStateException("demo_cross_scope_actor");
  for(String table:List.of("idempotency_record","deletion_record","stock_movement","order_event","product_event","order_line","sales_order","inventory","product"))d.db.update("DELETE FROM "+table+" WHERE organization_id=?",scope);
  d.db.update("DELETE FROM demo_request WHERE space_id=?",space);d.db.update("DELETE FROM demo_lease WHERE space_id=?",space);
  d.db.update("DELETE FROM app_session WHERE organization_id=?",scope);d.db.update("DELETE FROM membership WHERE organization_id=?",scope);d.db.update("DELETE FROM organization WHERE id=?",scope);d.db.update("DELETE FROM demo_actor WHERE space_id=?",space);
  for(var a:actors)d.db.update("DELETE FROM app_user WHERE id=?",a.get("user_id"));
 }
}
