package dev.portfolio.erp;
import org.flywaydb.core.Flyway;
final class Migrate{static void run(){String url=Guard.env("ERP_DB_URL");if(!url.startsWith("jdbc:mysql://127.0.0.1:3411/erp_sandbox?"))throw new IllegalStateException("dedicated_only");Flyway.configure().dataSource(url,"root",Guard.env("ERP_ROOT_PASSWORD")).locations("classpath:db/migration").load().migrate();}}
