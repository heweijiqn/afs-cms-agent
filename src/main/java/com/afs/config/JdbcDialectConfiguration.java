package com.afs.config;

import com.afs.db.DialectJdbcTemplate;
import com.afs.db.RewritingDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Makes H2-only SQL portable without touching the 33 call sites.
 *
 * <p>The datasource is wrapped through a {@link BeanPostProcessor} rather than re-declared as a
 * bean: declaring it would create a cycle (a DataSource bean that needs a DataSource) and would
 * leave MyBatis holding the original. Post-processing the auto-configured {@code dataSource} means
 * every consumer — JdbcTemplate, MyBatis, raw JDBC — sees the rewriting wrapper.
 */
@Configuration
public class JdbcDialectConfiguration {

    @Bean
    static BeanPostProcessor datasourceRewriter() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof DataSource source
                        && !(bean instanceof RewritingDataSource)
                        && "dataSource".equals(beanName)) {
                    return new RewritingDataSource(source);
                }
                return bean;
            }
        };
    }

    @Bean
    @Primary
    JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new DialectJdbcTemplate(dataSource);
    }
}
