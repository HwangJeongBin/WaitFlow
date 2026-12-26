package com.waitflow.common.error;

import org.springframework.boot.task.ThreadPoolTaskSchedulerCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.support.TaskUtils;

/** 예약 작업의 예외도 요청 예외와 같은 경로로 알린다. 다음 주기 실행은 기존처럼 계속한다. */
@Configuration(proxyBeanMethods = false)
public class ScheduledTaskErrorConfiguration {

    @Bean
    ThreadPoolTaskSchedulerCustomizer reportScheduledTaskErrors(
        UnhandledExceptionReporter reporter
    ) {
        return scheduler -> scheduler.setErrorHandler(throwable -> {
            TaskUtils.LOG_AND_SUPPRESS_ERROR_HANDLER.handleError(throwable);
            reporter.report(throwable, "scheduled task", null);
        });
    }
}
