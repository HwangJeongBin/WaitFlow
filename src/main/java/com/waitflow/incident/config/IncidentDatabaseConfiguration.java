package com.waitflow.incident.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 장애 기록과 작업은 예약 요청과 다른 작은 Connection Pool을 쓴다. 기본 Pool이 고갈되는 장애에서도
 * 기록, Issue, 원인 후보 수집이 멈추지 않게 하기 위해서다. Database는 같으므로 Database 자체가
 * 멈추면 함께 멈추고, 그때는 직접 알림만 나간다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnIncidentEnabled
public class IncidentDatabaseConfiguration {

    public static final String DATA_SOURCE = "incidentDataSource";
    public static final String JDBC_CLIENT = "incidentJdbcClient";
    public static final String TRANSACTION_MANAGER = "incidentTransactionManager";

    /** defaultCandidate가 false여야 기본 DataSource의 자동 설정이 그대로 남는다. */
    @Bean(name = DATA_SOURCE, defaultCandidate = false)
    HikariDataSource incidentDataSource(
        JdbcConnectionDetails connection, IncidentProperties properties
    ) {
        HikariDataSource dataSource = DataSourceBuilder.create()
            .type(HikariDataSource.class)
            .driverClassName(connection.getDriverClassName())
            .url(connection.getJdbcUrl())
            .username(connection.getUsername())
            .password(connection.getPassword())
            .build();
        dataSource.setPoolName("incident");
        dataSource.setMaximumPoolSize(properties.database().maximumPoolSize());
        dataSource.setMinimumIdle(1);
        dataSource.setConnectionTimeout(properties.database().connectionTimeout().toMillis());
        return dataSource;
    }

    @Bean(name = JDBC_CLIENT, defaultCandidate = false)
    JdbcClient incidentJdbcClient(@Qualifier(DATA_SOURCE) DataSource dataSource) {
        return JdbcClient.create(dataSource);
    }

    @Bean(name = TRANSACTION_MANAGER, defaultCandidate = false)
    PlatformTransactionManager incidentTransactionManager(
        @Qualifier(DATA_SOURCE) DataSource dataSource
    ) {
        return new JdbcTransactionManager(dataSource);
    }
}
