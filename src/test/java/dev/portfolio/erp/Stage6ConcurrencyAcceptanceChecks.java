package dev.portfolio.erp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import javax.sql.DataSource;
import java.sql.*;
import java.nio.file.*;
import java.nio.channels.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** Selected concurrency acceptance cases, on one new disposable tenant. No schema/trigger change. */
public final class Stage6ConcurrencyAcceptanceChecks {
    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    static final List<String> TABLES=List.of("organization","app_user","membership","app_session","product","inventory","stock_movement","sales_order","order_line","order_event","product_event","idempotency_record","deletion_record");
    static final Path OWNED = Path.of("evidence/stage6-concurrency-owned.safe.json");
    static final List<String> checks = new ArrayList<>();
    static JdbcTemplate root, main;
    static DataSource adminSource;
    static DemoService demo;
    static ErpService service;
    static ErpService.Actor admin, sales;
    static ObjectNode checkpoint;
    static String fixture, space, scope;
    static boolean cleaned, checkpointAccepted;
    static long purgeBlockedMillis;
    record Outcome(int status, Object result) {}
    interface Checked { void run() throws Exception; }
    static void ok(boolean value, String label) { if (!value) throw new AssertionError(label); checks.add(label); }
    static String id() { return UUID.randomUUID().toString(); }
    static ObjectNode object(String... fields) { var out=JSON.createObjectNode();for(int i=0;i<fields.length;i+=2)out.put(fields[i],fields[i+1]);return out; }
    static void regular(Path path) { for(Path at=path.toAbsolutePath();at!=null;at=at.getParent())if(Files.isSymbolicLink(at))throw new IllegalStateException("symlink_rejected"); }
    static void save() throws Exception {
        regular(OWNED);Path temp=Files.createTempFile(OWNED.getParent(),"concurrency-owned-",".tmp");
        try { Files.write(temp,JSON.writeValueAsBytes(checkpoint));try(var channel=FileChannel.open(temp,StandardOpenOption.WRITE)){channel.force(true);}
            Files.move(temp,OWNED,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
    static void phase(String name,String status) throws Exception {
        if(!name.matches("[A-Z_]{1,80}")||!status.matches("[A-Z_]{1,40}"))throw new IllegalStateException("fixed_progress_label_required");
        if(checkpointAccepted){checkpoint.put("phase",name);save();}
        var progress=new LinkedHashMap<String,Object>();progress.put("status",status);progress.put("phase",name);
        progress.put("fixtureId",fixture);progress.put("checks",checks.size());progress.put("cases",List.copyOf(checks));
        progress.put("recordedAt",Instant.now().toString());progress.put("scope","selected native concurrency cases; no HTTP/PDF or whole campaign claim");
        String encoded=JSON.writerWithDefaultPrettyPrinter().writeValueAsString(progress);
        Files.writeString(Path.of("evidence/stage6-concurrency-progress.safe.json"),encoded);
        Path immutable=Path.of("evidence/stage6-concurrency-phase-"+name+"-"+status+".safe.json");regular(immutable);
        if(!Files.exists(immutable))Files.writeString(immutable,encoded,StandardOpenOption.CREATE_NEW);
    }
    static Object scalar(Object v) {
        if(v instanceof byte[] b)return HexFormat.of().formatHex(b);
        if(v instanceof Timestamp t)return t.toInstant().toString();
        if(v instanceof java.time.LocalDateTime t)return t.toString();
        if(v instanceof java.math.BigDecimal n)return n.toPlainString();return v;
    }
    static String projection() throws Exception {
        var all=new LinkedHashMap<String,List<String>>();
        for(String table:TABLES){var rows=new ArrayList<String>();for(var raw:root.queryForList("SELECT * FROM "+table)){
            var normalized=new TreeMap<String,Object>();raw.forEach((k,v)->normalized.put(k,scalar(v)));rows.add(JSON.writeValueAsString(normalized));
        }Collections.sort(rows);all.put(table,rows);}
        return ErpService.sha(JSON.writeValueAsString(all));
    }
    static void cleanup() throws Exception {
        if(!checkpointAccepted||checkpoint==null||!checkpoint.has("visitorHash"))return;
        String hash=checkpoint.path("visitorHash").asText();if(!hash.matches("[a-f0-9]{64}"))throw new IllegalStateException("owned_hash_required");
        var rows=demo.db.queryForList("SELECT id,scope_id,state FROM demo_space WHERE visitor_hash=?",hash);
        if(rows.isEmpty()){checkpoint.put("state","NO_ROW_OBSERVED");save();cleaned=true;return;}
        ok(rows.size()==1,"cleanup_unique_owned_generation");var row=rows.getFirst();String found=row.get("id").toString(),org=row.get("scope_id").toString();
        ok((space==null||space.equals(found))&&(scope==null||scope.equals(org)),"cleanup_exact_owned_space_scope");
        space=found;scope=org;ErpService.uuid(space);ErpService.uuid(scope);checkpoint.put("spaceId",space).put("scopeId",scope);save();
        demo.tx.execute(tx->{demo.control();var current=demo.db.queryForMap("SELECT * FROM demo_space WHERE id=? AND scope_id=? FOR UPDATE",space,scope);
            if(!"DELETED".equals(current.get("state")))demo.drain(current);return null;});demo.tick();
        ok("DELETED".equals(root.queryForObject("SELECT state FROM demo_space WHERE id=?",String.class,space)),"owned_tenant_deleted");
        checkpoint.put("state","DELETED");save();cleaned=true;
    }


    static final java.util.concurrent.atomic.AtomicBoolean armed=new java.util.concurrent.atomic.AtomicBoolean();
    static final java.util.concurrent.atomic.AtomicInteger inserts=new java.util.concurrent.atomic.AtomicInteger();
    static ErpService.Reply command(String key,String method,String path,String tag,JsonNode body,java.util.function.Function<ErpService.Actor,ErpService.Reply> fn){return service.command(admin,key,method,path,tag,body,"MANAGER",fn);}
    static String product(String sku)throws Exception{var b=object("sku",sku,"name","자기 경합 시험 품목","taxType","TAXABLE");b.put("saleUnitPrice",1).put("taxRateBps",5000);var r=command(id(),"POST","/api/v1/products",null,b,a->service.createProduct(a,b));String pid=r.body().get("id").toString();((ArrayNode)checkpoint.get("productIds")).add(pid);save();return pid;}
    static void receipt(String pid,int quantity){var b=JSON.createObjectNode().put("quantity",quantity).put("note","자기 품목만");command(id(),"POST","/api/v1/products/"+pid+"/receipts",null,b,a->service.receipt(a,pid,b));}
    static ErpService.Reply order(String reference,int quantity,String... products)throws Exception{var b=object("reference",reference);var lines=b.putArray("lines");for(String pid:products)lines.addObject().put("productId",pid).put("quantity",quantity);var r=command(id(),"POST","/api/v1/orders",null,b,a->service.createOrder(a,b));((ArrayNode)checkpoint.get("orderIds")).add(r.body().get("id").toString());save();return r;}
    static ErpService.Reply transition(ErpService.Reply old,String target,String key){return transitionAs(admin,old,target,key);}
    static ErpService.Reply transitionAs(ErpService.Actor who,ErpService.Reply old,String target,String key){String oid=old.body().get("id").toString();var b=object("toStatus",target);return service.command(who,key,"POST","/api/v1/orders/"+oid+"/transitions",old.etag(),b,target.equals("SHIPPED")?"MANAGER":null,a->service.transition(a,oid,old.etag(),b));}
    static List<Outcome> race(Callable<Object> left,Callable<Object> right)throws Exception{try(var pool=Executors.newFixedThreadPool(2)){var go=new CountDownLatch(1);var futures=new ArrayList<Future<Outcome>>();for(var call:List.of(left,right))futures.add(pool.submit(()->{go.await();try{return new Outcome(200,call.call());}catch(Problem e){return new Outcome(e.status,null);}}));go.countDown();return List.of(futures.get(0).get(12,TimeUnit.SECONDS),futures.get(1).get(12,TimeUnit.SECONDS));}}
    static long stock(String pid,String column){if(!Set.of("on_hand","reserved").contains(column))throw new IllegalArgumentException();return root.queryForObject("SELECT "+column+" FROM inventory WHERE organization_id=? AND product_id=?",Long.class,scope,pid);}
    static void bad(String label,Checked test)throws Exception{String before=projection();try{test.run();throw new AssertionError("expected_bad_input");}catch(Problem e){ok(e.status==400,label);}ok(before.equals(projection()),label+"_projection_exact");}
    static void run()throws Exception{
        ok(root.queryForObject("SELECT COUNT(*) FROM demo_space WHERE state<>'DELETED'",Long.class)==0,"api_stopped_no_active_tenant");String baseline=projection();
        ok(Money.calculate(1,1,5000).equals(new Money.Amount(1,1,2)),"tax_exact_half_rounds_up");ok(Money.calculate(1,1,4999).equals(new Money.Amount(1,0,1)),"tax_below_half_rounds_down");ok(Money.calculate(1000000000L,100000,10000).equals(new Money.Amount(100000000000000L,100000000000000L,200000000000000L)),"maximum_valid_amount_exact_no_overflow");
        bad("quantity_above_limit_rejected",()->Money.calculate(1,100001,1));bad("price_above_limit_rejected",()->Money.calculate(1000000001L,1,1));
        String visitor=Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.SecureRandom.getSeed(32));checkpoint=object("kind","ERP_CONCURRENCY_ACCEPTANCE_OWNED_V1","fixtureId",fixture,"visitorHash",DemoService.sha(visitor),"state","PROVISIONING");checkpoint.putArray("productIds");checkpoint.putArray("orderIds");checkpointAccepted=true;save();
        var request=object("visitorKey",visitor,"issuedAt",Instant.ofEpochMilli(System.currentTimeMillis()).toString(),"actorKey","managerA");var opened=demo.resolve(request);space=opened.get("spaceId").toString();scope=opened.get("scopeId").toString();checkpoint.put("spaceId",space).put("scopeId",scope).put("state","ACTIVE");save();admin=service.authenticate("Bearer "+opened.get("sessionToken"));
        var salesRequest=request.deepCopy();salesRequest.put("actorKey","salesA");sales=service.authenticate("Bearer "+demo.resolve(salesRequest).get("sessionToken"));
        String p=product("RACE-ONE"),q=product("RACE-TWO");receipt(p,10);receipt(q,10);phase("OWNED","IN_PROGRESS");
        var duplicate=object("reference","DUPLICATE");duplicate.putArray("lines").addObject().put("productId",p).put("quantity",1);((ArrayNode)duplicate.get("lines")).addObject().put("productId",p).put("quantity",1);bad("duplicate_product_lines_rejected",()->command(id(),"POST","/api/v1/orders",null,duplicate,a->service.createOrder(a,duplicate)));
        var one=order("RACE-FIRST",7,p);var two=order("RACE-SECOND",7,p);var competing=race(()->transition(one,"CONFIRMED",id()),()->transitionAs(sales,two,"CONFIRMED",id()));
        ok(competing.stream().filter(x->x.status()==200).count()==1&&competing.stream().filter(x->x.status()==409).count()==1,"two_orders_same_stock_exact_one_confirm_one_conflict");ok(stock(p,"on_hand")==10&&stock(p,"reserved")==7,"two_order_race_never_overreserves");
        var winner=(ErpService.Reply)competing.stream().filter(x->x.status()==200).findFirst().orElseThrow().result();var ending=race(()->transitionAs(sales,winner,"CANCELLED",id()),()->transition(winner,"SHIPPED",id()));
        ok(ending.stream().filter(x->x.status()==200).count()==1&&ending.stream().filter(x->x.status()==412).count()==1,"same_order_cancel_ship_exact_one_effect");var end=(ErpService.Reply)ending.stream().filter(x->x.status()==200).findFirst().orElseThrow().result();long expected="SHIPPED".equals(end.body().get("status"))?3:10;ok(stock(p,"reserved")==0&&stock(p,"on_hand")==expected,"cancel_ship_stock_matches_single_winner");
        phase("ORDER_RACES","IN_PROGRESS");var multi=order("MID-FAILURE",1,p,q);String key=id(),before=projection();inserts.set(0);armed.set(true);
        try{try{transition(multi,"CONFIRMED",key);throw new AssertionError("midline_fault_not_triggered");}catch(Problem e){ok(e.status==503,"second_movement_insert_fault503");}}
        finally{armed.set(false);}ok(inserts.get()==2,"first_movement_executed_before_second_insert_fault");ok(before.equals(projection()),"multi_line_failure_all_thirteen_domain_tables_rollback");
        var succeeded=transition(multi,"CONFIRMED",key);ok(succeeded.status()==200&&stock(p,"reserved")==1&&stock(q,"reserved")==1,"same_original_key_recovers_full_two_line_reservation");String committed=projection();var replay=transition(multi,"CONFIRMED",key);ok(replay.replay()&&committed.equals(projection()),"original_key_replay_no_duplicate_reservation_or_journal");
        phase("MIDLINE_ROLLBACK","IN_PROGRESS");cleanup();ok(baseline.equals(projection()),"original_thirteen_tables_exact_after_cleanup");phase("CLEANED","SELECTED_CASES_PASS");Files.writeString(Path.of("evidence/stage6-concurrency-acceptance.safe.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("result","PASS","cases",checks,"checks",checks.size(),"newTenant",1,"newProducts",2,"newOrders",3,"schemaOrTriggerChanges",false,"counterInjection",false,"fault","test-only JDBC second stock_movement executeUpdate failure; actual first statement and full projection rollback","scope","selected native arithmetic races and multi-line atomicity; not quota HTTP UI or whole campaign")));
    }
    static DataSource bounded(DataSource source){return new AbstractDataSource(){public Connection getConnection()throws SQLException{
        Connection actual=source.getConnection();try(var statement=actual.createStatement()){statement.execute("SET SESSION innodb_lock_wait_timeout=2");}
        return (Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(proxy,method,args)->{try{Object result=method.invoke(actual,args);if(method.getName().equals("prepareStatement")&&args!=null&&args[0] instanceof String sql&&sql.stripLeading().toUpperCase(Locale.ROOT).startsWith("INSERT INTO STOCK_MOVEMENT")&&result instanceof PreparedStatement statement){return java.lang.reflect.Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class[]{PreparedStatement.class},(pr,m,ar)->{if(m.getName().equals("executeUpdate")&&armed.get()&&inserts.incrementAndGet()==2)throw new SQLTransientException("owned_midline_fault","45000");try{return m.invoke(statement,ar);}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}});}return result;}catch(java.lang.reflect.InvocationTargetException e){throw e.getCause();}});
    }public Connection getConnection(String user,String password)throws SQLException{throw new SQLFeatureNotSupportedException();}};}
    public static void main(String[] args) throws Exception {
        boolean cleanupOnly=args.length==1&&"--cleanup-owned".equals(args[0]);if(!(args.length==0||cleanupOnly))throw new IllegalArgumentException("fixed_mode_only");
        Stage6Fixture.run();regular(OWNED);if(!cleanupOnly&&Files.exists(OWNED))throw new IllegalStateException("existing_checkpoint_cleanup_only");
        var runtime=bounded(Stage6Fixture.runtime());adminSource=Stage6Fixture.admin();root=new JdbcTemplate(adminSource);main=new JdbcTemplate(runtime);fixture=RuntimeConfig.value("FIXTURE_ID");
        var managerTx=new JdbcTransactionManager(runtime);demo=new DemoService(main,managerTx,JSON);demo.timer.shutdownNow();demo.timer.awaitTermination(3,TimeUnit.SECONDS);
        service=new ErpService(main,managerTx,JSON);
        Path lockPath=Path.of("evidence/stage6-concurrency-owned.lock");regular(OWNED);regular(lockPath);try(var channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=channel.tryLock()){
            if(lock==null)throw new IllegalStateException("single_owned_test_worker_required");
            try {if(cleanupOnly){if(!Files.isRegularFile(OWNED)||Files.size(OWNED)>65536)throw new IllegalStateException("bounded_owned_checkpoint_required");checkpoint=(ObjectNode)JSON.readTree(Files.readAllBytes(OWNED));
                    ok("ERP_CONCURRENCY_ACCEPTANCE_OWNED_V1".equals(checkpoint.path("kind").asText())&&fixture.equals(checkpoint.path("fixtureId").asText()),"cleanup_same_fixed_fixture_checkpoint");
                    ok(checkpoint.path("visitorHash").asText().matches("[a-f0-9]{64}")&&checkpoint.path("productIds").isArray()&&checkpoint.path("productIds").size()<=2&&checkpoint.path("orderIds").isArray()&&checkpoint.path("orderIds").size()<=3,"cleanup_checkpoint_hash_and_bounded_ids");
                    checkpointAccepted=true;
                    space=checkpoint.path("spaceId").asText(null);scope=checkpoint.path("scopeId").asText(null);cleanup();System.out.println("ERP_CONCURRENCY_OWNED_CLEANUP_ONLY");
                }else run();
            }catch(Throwable failure){String label=failure.getMessage()!=null&&failure.getMessage().matches("[a-z0-9_]{1,150}")?failure.getMessage():"private_details_suppressed";
                if(checkpointAccepted)try{phase(checkpoint.path("phase").asText("STOPPED"),"FAIL");}catch(Exception ignored){/* Preserve original failure; cleanup remains independent. */}
                System.err.println("ERP_CONCURRENCY_STOP label="+label+" completedAssertions="+checks.size());throw new IllegalStateException("concurrency_acceptance_failed");
            }finally{try{if(!cleaned)cleanup();}finally{demo.stop();}}
        }
    }
}
