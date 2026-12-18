package eu.vnagy.hubstitute.core.persistence;

import eu.vnagy.hubstitute.core.account.Account;
import eu.vnagy.hubstitute.core.org.Membership;
import eu.vnagy.hubstitute.core.token.AccessToken;
import io.ebean.Database;
import io.ebean.DatabaseBuilder;
import io.ebean.spring.txn.SpringJdbcTransactionManager;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Ebean on Spring's data source and Spring's transactions (DESIGN.md §6).
 *
 * <ul>
 *   <li>Spring's {@code DataSourceTransactionManager} owns transactions ({@code @Transactional},
 *       {@code TransactionTemplate}). Ebean joins them through {@link
 *       SpringJdbcTransactionManager}, so Ebean and plain JDBC code share one connection and one
 *       transaction.
 *   <li>Liquibase owns the schema, so Ebean's DDL generation is off, and Ebean starts only after
 *       Liquibase has migrated (the {@link SpringLiquibase} parameter).
 *   <li>Ebean 19 needs a default database in the JVM: its static API looks one up. Registering a
 *       second database with the same name, or a second default one, is an error, and tests start
 *       several Spring contexts in one JVM. So the first instance is the default {@code db}; later
 *       ones get their own names. Code always uses the injected {@link Database}, never the static
 *       default.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class EbeanConfiguration {

  /** Every entity. Ebean doesn't scan the classpath; SchemaTest catches a missing entry. */
  public static final List<Class<?>> ENTITIES =
      List.of(Account.class, Membership.class, AccessToken.class);

  private static final AtomicInteger INSTANCES = new AtomicInteger();

  @Bean
  public Database ebeanDatabase(DataSource dataSource, SpringLiquibase liquibase) {
    DatabaseBuilder builder =
        Database.builder()
            .dataSource(dataSource)
            .externalTransactionManager(new SpringJdbcTransactionManager())
            .ddlGenerate(false)
            .ddlRun(false)
            .runMigration(false);
    int instance = INSTANCES.incrementAndGet();
    if (instance > 1) {
      builder.name("db-" + instance).defaultDatabase(false);
    }
    ENTITIES.forEach(builder::addClass);
    return builder.build();
  }
}
