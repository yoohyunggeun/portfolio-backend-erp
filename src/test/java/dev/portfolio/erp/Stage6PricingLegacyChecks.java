package dev.portfolio.erp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.function.Function;

/** One isolated native domain subset. No HTTP, admission, rate or capacity claim. */
public final class Stage6PricingLegacyChecks {
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<String> TABLES = List.of("organization", "app_user", "membership", "app_session",
        "product", "inventory", "stock_movement", "sales_order", "order_line", "order_event",
        "product_event", "idempotency_record", "deletion_record");
    static final Path OWNED = Path.of("evidence/stage6-pricing-legacy-owned.safe.json");
    static final List<String> checks = new ArrayList<>();
    static JdbcTemplate root, main;
    static DemoService demo;
    static ErpService service;
    static String space, scope, managerToken, managerId, fixture;
    static ObjectNode checkpoint;
    static boolean roleChanged;
    static boolean cleanupComplete;
    static void ok(boolean value, String label) { if (!value) throw new AssertionError(label); checks.add(label); }
    static String id() { return UUID.randomUUID().toString(); }
    static ObjectNode object(String... fields) {
        var value = JSON.createObjectNode();
        for (int i = 0; i < fields.length; i += 2) value.put(fields[i], fields[i + 1]);
        return value;
    }
    static void save() throws Exception {
        for (Path at = OWNED.toAbsolutePath(); at != null; at = at.getParent())
            if (Files.isSymbolicLink(at)) throw new IllegalStateException("owned_checkpoint_symlink_rejected");
        Path temporary = Files.createTempFile(OWNED.getParent(), "pricing-owned-", ".tmp");
        try {
            Files.write(temporary, JSON.writeValueAsBytes(checkpoint));
            try (var channel = java.nio.channels.FileChannel.open(temporary, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(temporary, OWNED, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    static Object scalar(Object value) {
        if (value instanceof byte[] bytes) return HexFormat.of().formatHex(bytes);
        if (value instanceof Timestamp time) return time.toInstant().toString();
        if (value instanceof LocalDateTime time) return time.toString();
        if (value instanceof java.math.BigDecimal decimal) return decimal.toPlainString();
        return value;
    }
    static String projection() throws Exception {
        var all = new LinkedHashMap<String,List<String>>();
        for (String table : TABLES) {
            var rows = new ArrayList<String>();
            for (var row : root.queryForList("SELECT * FROM " + table)) {
                var normalized = new TreeMap<String,Object>(); row.forEach((key,value) -> normalized.put(key, scalar(value)));
                rows.add(JSON.writeValueAsString(normalized));
            }
            Collections.sort(rows); all.put(table, rows);
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(all)));
    }
    static ErpService.Reply command(String key, String method, String path, String etag, JsonNode body,
                                    String role, Function<ErpService.Actor,ErpService.Reply> work) {
        return service.command(service.authenticate("Bearer " + managerToken), key, method, path, etag, body, role, work);
    }
    interface Checked { void run() throws Exception; }
    static void rejected(int status, String code, String label, Checked work) throws Exception {
        String before = projection();
        try { work.run(); throw new AssertionError("expected_pricing_rejection_missing"); }
        catch (Problem problem) { ok(problem.status == status && (code == null || code.equals(problem.code)), label); }
        ok(before.equals(projection()), label + "_all_thirteen_domain_projection_rollback");
    }
    static ObjectNode orderBody(String reference, String product) {
        var value = object("reference", reference);
        value.putArray("lines").addObject().put("productId", product).put("quantity", 2);
        return value;
    }
    static boolean noCost(Object value) throws Exception {
        return !JSON.writeValueAsString(value).contains("\"costUnitPrice\"")
            && !JSON.writeValueAsString(value).contains("\"costAmount\"")
            && !JSON.writeValueAsString(value).contains("\"costTotal\"");
    }
    static void cleanup() throws Exception {
        if (space == null) return;
        var found = demo.db.queryForList("SELECT scope_id,state,visitor_hash FROM demo_space WHERE id=?", space);
        if (found.isEmpty()) return;
        ok(scope.equals(found.getFirst().get("scope_id")) && checkpoint.path("visitorHash").asText().equals(found.getFirst().get("visitor_hash")), "cleanup_exact_owned_scope");
        checkpoint.put("spaceId", space).put("scopeId", scope);
        if ("DELETED".equals(found.getFirst().get("state"))) { cleanupComplete = true; checkpoint.put("state", "DELETED"); save(); return; }
        if (roleChanged) {
            root.update("UPDATE membership SET role='MANAGER' WHERE organization_id=? AND user_id=? AND role='SALES'", scope, managerId);
            roleChanged = false;
        }
        demo.tx.execute(status -> {
            demo.control();
            var row = demo.db.queryForMap("SELECT * FROM demo_space WHERE id=? AND scope_id=? FOR UPDATE", space, scope);
            if (!"DELETED".equals(row.get("state"))) demo.drain(row);
            return null;
        });
        demo.tick();
        ok("DELETED".equals(root.queryForObject("SELECT state FROM demo_space WHERE id=?", String.class, space)), "owned_tenant_cleanup_deleted");
        cleanupComplete = true; checkpoint.put("state", "DELETED"); save();
    }
    static void run() throws Exception {
        ok(!Files.exists(OWNED), "new_case_output_directory_no_replacement");
        ok(root.queryForObject("SELECT COUNT(*) FROM demo_space WHERE state<>'DELETED'", Long.class) == 0, "api_stopped_no_other_active_tenant");
        String original = projection();
        String visitor = Base64.getUrlEncoder().withoutPadding().encodeToString(SecureRandom.getSeed(32));
        checkpoint = object("kind", "ERP_PRICING_LEGACY_OWNED_V1", "fixtureId", fixture,
            "visitorHash", DemoService.sha(visitor), "state", "PROVISIONING"); save();
        // Trusted native fixture creation only. Deliberately not an HTTP admission/rate test.
        var request = object("visitorKey", visitor, "issuedAt", Instant.ofEpochMilli(System.currentTimeMillis()).toString(), "actorKey", "managerA");
        var created = demo.resolve(request); space = created.get("spaceId").toString(); scope = created.get("scopeId").toString();
        managerToken = created.get("sessionToken").toString(); managerId = service.authenticate("Bearer " + managerToken).userId();
        checkpoint.put("spaceId", space).put("scopeId", scope).put("managerId", managerId).put("state", "ACTIVE"); save();

        var productBody = object("sku", "LEGACY-CHECK", "name", "합성 가격 검증 품목", "taxType", "TAXABLE");
        productBody.put("saleUnitPrice", 1000).put("costUnitPrice", 600).put("taxRateBps", 1000);
        String productKey = id();
        var product = command(productKey, "POST", "/api/v1/products", null, productBody, "MANAGER", a -> service.createProduct(a, productBody));
        String productId = product.body().get("id").toString(); checkpoint.put("productId", productId); save();
        var receipt = JSON.createObjectNode().put("quantity", 5).put("note", "자기 합성 품목 입고");
        command(id(), "POST", "/api/v1/products/" + productId + "/receipts", null, receipt, "MANAGER", a -> service.receipt(a, productId, receipt));
        var orderBody = orderBody("LEGACY-NATIVE", productId); String orderKey = id();
        var order = command(orderKey, "POST", "/api/v1/orders", null, orderBody, null, a -> service.createOrder(a, orderBody));
        String orderId = order.body().get("id").toString(); checkpoint.put("orderId", orderId); save();
        ok(((Number)order.body().get("totalAmount")).longValue() == 2200, "normal_initial_pricing_snapshot");

        var unpriced = object("sku", "NO-PRICE", "name", "누락 가격 거부 검증");
        rejected(400, null, "new_product_price_required", () -> command(id(), "POST", "/api/v1/products", null, unpriced, "MANAGER", a -> service.createProduct(a, unpriced)));
        ok(root.update("UPDATE product SET sale_unit_price=NULL,cost_unit_price=NULL,tax_type=NULL,tax_rate_bps=NULL WHERE id=? AND organization_id=?", productId, scope) == 1, "simulate_exact_owned_legacy_product_only");
        ok(root.update("UPDATE order_line SET sale_unit_price=NULL,cost_unit_price=NULL,tax_type=NULL,tax_rate_bps=NULL,supply_amount=NULL,tax_amount=NULL,total_amount=NULL WHERE order_id=? AND product_id=? AND organization_id=?", orderId, productId, scope) == 1, "simulate_exact_owned_legacy_line_only");
        ok(root.update("UPDATE sales_order SET supply_amount=NULL,tax_amount=NULL,total_amount=NULL WHERE id=? AND organization_id=? AND status='DRAFT'", orderId, scope) == 1, "simulate_exact_owned_legacy_order_only");
        var actor = service.authenticate("Bearer " + managerToken);
        var legacyProduct = service.product(actor, productId); var legacyOrder = service.order(actor, orderId);
        ok("LEGACY_UNKNOWN".equals(legacyProduct.get("pricingStatus")) && legacyProduct.get("saleUnitPrice") == null
            && "LEGACY_UNKNOWN".equals(legacyOrder.get("pricingStatus")) && legacyOrder.get("totalAmount") == null, "legacy_null_distinct_from_zero");
        var confirm = object("toStatus", "CONFIRMED");
        rejected(409, "pricing_required", "legacy_confirm_blocked", () -> command(id(), "POST", "/api/v1/orders/" + orderId + "/transitions", order.etag(), confirm, null, a -> service.transition(a, orderId, order.etag(), confirm)));
        var missingOrder = orderBody("UNPRICED-BLOCKED", productId);
        rejected(409, "pricing_required", "unpriced_new_order_snapshot_blocked", () -> command(id(), "POST", "/api/v1/orders", null, missingOrder, null, a -> service.createOrder(a, missingOrder)));

        var explicit = object("taxType", "TAXABLE"); explicit.put("saleUnitPrice", 12345).put("costUnitPrice", 4567).put("taxRateBps", 1000);
        var priced = command(id(), "PATCH", "/api/v1/products/" + productId, product.etag(), explicit, "MANAGER", a -> service.patchProduct(a, productId, product.etag(), explicit));
        ok("COMPLETE".equals(priced.body().get("pricingStatus")), "explicit_product_pricing_complete");
        ok(service.order(actor, orderId).get("totalAmount") == null, "product_pricing_does_not_backfill_old_order");
        var empty = JSON.createObjectNode(); String repriceKey = id();
        var repriced = command(repriceKey, "POST", "/api/v1/orders/" + orderId + "/reprice", order.etag(), empty, null, a -> service.reprice(a, orderId, order.etag(), empty));
        ok(((Number)repriced.body().get("supplyAmount")).longValue() == 24690
            && ((Number)repriced.body().get("taxAmount")).longValue() == 2469
            && ((Number)repriced.body().get("totalAmount")).longValue() == 27159, "legacy_explicit_reprice_exact_krw_amounts");
        String beforeReplay = projection();
        var replay = command(repriceKey, "POST", "/api/v1/orders/" + orderId + "/reprice", order.etag(), empty, null, a -> { throw new AssertionError("reprice_action_reexecuted"); });
        ok(replay.replay() && replay.etag().equals(repriced.etag()) && beforeReplay.equals(projection()), "reprice_same_original_key_no_new_effect");
        var changedPrice = object("taxType", "TAXABLE"); changedPrice.put("saleUnitPrice", 20000).put("costUnitPrice", 9000).put("taxRateBps", 1000);
        command(id(), "PATCH", "/api/v1/products/" + productId, priced.etag(), changedPrice, "MANAGER", a -> service.patchProduct(a, productId, priced.etag(), changedPrice));
        ok(((Number)service.order(actor, orderId).get("totalAmount")).longValue() == 27159, "order_snapshot_not_current_product_price");
        var confirmed = command(id(), "POST", "/api/v1/orders/" + orderId + "/transitions", repriced.etag(), confirm, null, a -> service.transition(a, orderId, repriced.etag(), confirm));
        ok(root.queryForObject("SELECT reserved FROM inventory WHERE product_id=? AND organization_id=?", Long.class, productId, scope) == 2, "repriced_order_reserves_exact_quantity");
        var cancel = object("toStatus", "CANCELLED");
        command(id(), "POST", "/api/v1/orders/" + orderId + "/transitions", confirmed.etag(), cancel, null, a -> service.transition(a, orderId, confirmed.etag(), cancel));
        ok(root.queryForObject("SELECT on_hand FROM inventory WHERE product_id=? AND organization_id=?", Long.class, productId, scope) == 5
            && root.queryForObject("SELECT reserved FROM inventory WHERE product_id=? AND organization_id=?", Long.class, productId, scope) == 0, "cancel_releases_without_consuming_stock");

        ok(root.update("UPDATE membership SET role='SALES' WHERE organization_id=? AND user_id=? AND role='MANAGER'", scope, managerId) == 1, "own_current_role_demoted_only"); roleChanged = true;
        var sales = service.authenticate("Bearer " + managerToken);
        ok(noCost(service.product(sales, productId)) && noCost(service.order(sales, orderId)), "current_sales_product_and_nested_order_cost_removed");
        String beforeCached = projection();
        var oldCreate = service.command(actor, orderKey, "POST", "/api/v1/orders", null, orderBody, null, a -> { throw new AssertionError("cached_create_reexecuted"); });
        ok(oldCreate.replay() && noCost(oldCreate.body()) && ((Number)oldCreate.body().get("totalAmount")).longValue() == 2200
            && beforeCached.equals(projection()), "current_sales_cached_original_snapshot_sanitized");
        rejected(403, "forbidden", "current_role_checked_before_manager_cached_reply", () -> service.command(actor, productKey, "POST", "/api/v1/products", null, productBody, "MANAGER", a -> { throw new AssertionError("forbidden_cached_action"); }));

        cleanup(); ok(original.equals(projection()), "original_thirteen_domain_tables_exact_after_owned_cleanup");
        var proof = new LinkedHashMap<String,Object>(); proof.put("result", "PASS"); proof.put("cases", checks); proof.put("checks", checks.size());
        proof.put("scope", "single owned legacy-pricing native domain transaction subset, not HTTP/admission/load/whole campaign");
        proof.put("existingSeedWrites", 0); proof.put("legacySimulationDirectSqlOnNewOwnedRowsOnly", true);
        proof.put("ddlOrTriggers", false); proof.put("quotaWindowsOrLimitsChanged", false); proof.put("originalDomainTableCount", 13);
        proof.put("operatingChanged", false); proof.put("rootOnlyInTestJob", true);
        Files.writeString(Path.of("evidence/stage6-pricing-legacy.safe.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(proof));
        System.out.println("ERP_PRICING_LEGACY_PASS " + checks.size());
    }
    public static void main(String[] args) throws Exception {
        boolean cleanupOnly = args.length == 1 && "--cleanup-owned".equals(args[0]);
        if (!(args.length == 0 || cleanupOnly)) throw new IllegalArgumentException("fixed_mode_only");
        Stage6Fixture.run(); var source = Stage6Fixture.runtime(); main = new JdbcTemplate(source); root = new JdbcTemplate(Stage6Fixture.admin());
        fixture = RuntimeConfig.value("FIXTURE_ID"); var tx = new DataSourceTransactionManager(source);
        demo = new DemoService(main, tx, JSON); demo.timer.shutdownNow(); demo.timer.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS);
        service = new ErpService(main, tx, JSON);
        try {
            if (cleanupOnly) {
                ok(!Files.isSymbolicLink(OWNED), "owned_checkpoint_not_symlink");
                checkpoint = (ObjectNode) JSON.readTree(Files.readAllBytes(OWNED));
                ok("ERP_PRICING_LEGACY_OWNED_V1".equals(checkpoint.path("kind").asText()) && fixture.equals(checkpoint.path("fixtureId").asText()), "cleanup_checkpoint_same_fixture");
                String hash = checkpoint.path("visitorHash").asText(); ok(hash.matches("[a-f0-9]{64}"), "cleanup_owned_generation_identifier");
                var rows = root.queryForList("SELECT id,scope_id FROM demo_space WHERE visitor_hash=?", hash);
                if (rows.isEmpty()) { checkpoint.put("state", "NO_ROW_OBSERVED"); save(); System.out.println("ERP_PRICING_LEGACY_NO_OWNED_ROW_OBSERVED"); }
                else {
                    ok(rows.size() == 1, "cleanup_unique_owned_row");
                    String foundSpace = rows.getFirst().get("id").toString(), foundScope = rows.getFirst().get("scope_id").toString();
                    ok(!checkpoint.has("spaceId") || foundSpace.equals(checkpoint.path("spaceId").asText()), "cleanup_space_id_matches_intent");
                    ok(!checkpoint.has("scopeId") || foundScope.equals(checkpoint.path("scopeId").asText()), "cleanup_scope_id_matches_intent");
                    ErpService.uuid(foundSpace); ErpService.uuid(foundScope); space = foundSpace; scope = foundScope;
                    managerId = checkpoint.path("managerId").asText(); checkpoint.put("spaceId", space).put("scopeId", scope); save();
                    cleanup(); System.out.println("ERP_PRICING_LEGACY_OWNED_CLEANUP_ONLY");
                }
            } else run();
        } catch (Throwable failure) {
            String label = failure.getMessage() != null && failure.getMessage().matches("[a-z0-9_]{1,140}") ? failure.getMessage() : "private_details_suppressed";
            System.err.println("ERP_PRICING_LEGACY_STOP label=" + label + " completedAssertions=" + checks.size());
            throw new IllegalStateException("erp_pricing_legacy_checks_failed");
        } finally { try { if (!cleanupComplete) cleanup(); } finally { demo.stop(); } }
    }
}
