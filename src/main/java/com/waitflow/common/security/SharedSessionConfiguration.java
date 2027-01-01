package com.waitflow.common.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanClassLoaderAware;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.ConversionService;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializationFailedException;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.session.jdbc.PostgreSqlJdbcIndexedSessionRepositoryCustomizer;

/** 어느 서버로 요청이 가도 로그인이 유지되도록 Session을 PostgreSQL에 둔다. */
@Configuration(proxyBeanMethods = false)
class SharedSessionConfiguration implements BeanClassLoaderAware {

    private static final Logger log = LoggerFactory.getLogger(SharedSessionConfiguration.class);

    private ClassLoader classLoader;

    @Override
    public void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /** 같은 Session에 두 요청이 동시에 처음 값을 넣어도 중복 Key 오류가 나지 않는다. */
    @Bean
    PostgreSqlJdbcIndexedSessionRepositoryCustomizer postgreSqlSessionCustomizer() {
        return new PostgreSqlJdbcIndexedSessionRepositoryCustomizer();
    }

    /**
     * 배포로 Class가 바뀌어 예전 Session을 읽지 못하면 값이 없는 것으로 본다. 그 사용자는 다시 로그인하면
     * 되지만, 오류를 그대로 내보내면 Cookie를 지울 때까지 모든 요청이 500으로 끝난다.
     */
    @Bean(defaultCandidate = false)
    ConversionService springSessionConversionService() {
        GenericConversionService conversionService = new GenericConversionService();
        DeserializingConverter deserializer = new DeserializingConverter(classLoader);
        conversionService.addConverter(Object.class, byte[].class, new SerializingConverter());
        conversionService.addConverter(byte[].class, Object.class, source -> {
            try {
                return deserializer.convert(source);
            } catch (SerializationFailedException exception) {
                log.warn("Session attribute could not be read: {}", rootMessage(exception));
                return null;
            }
        });
        return conversionService;
    }

    private static String rootMessage(Exception exception) {
        Throwable cause = exception.getCause() == null ? exception : exception.getCause();
        return cause.getClass().getSimpleName();
    }
}
