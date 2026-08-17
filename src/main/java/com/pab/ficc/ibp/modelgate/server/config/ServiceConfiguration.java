package com.pab.ficc.ibp.modelgate.server.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

/**
 * 数据源配置。
 *
 * <p>所有环境统一走标准 JDBC 直连（{@link DriverManagerDataSource}），
 * 连接参数读取 {@code application.yml} 的 {@code datasource.local.*}；
 * 不再按 Spring Profile 区分 Venus/Apollo 与本地两套装配。
 * 多环境差异通过 Spring profile 覆盖 {@code datasource.local.*} 配置值即可。
 *
 * <p>{@link DriverManagerDataSource} 每次取新连接，仅适合轻量调用场景；
 * 若后续需要连接池，可替换为 HikariCP 等实现。
 */
@Configuration
@AutoConfigureAfter(DataSourceAutoConfiguration.class)
public class ServiceConfiguration {

    @Bean(name = "tdsqlDataSource")
    public DataSource tdsqlDataSource(
            @Value("${datasource.local.url}") String url,
            @Value("${datasource.local.username}") String username,
            @Value("${datasource.local.password}") String password) {
        DriverManagerDataSource ds = new DriverManagerDataSource(url, username, password);
        ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
        return ds;
    }
}
