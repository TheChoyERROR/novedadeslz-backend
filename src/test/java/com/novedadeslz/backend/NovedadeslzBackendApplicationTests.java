package com.novedadeslz.backend;

import com.novedadeslz.backend.config.AsyncConfig;
import com.novedadeslz.backend.controller.LambdaCleanupController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class NovedadeslzBackendApplicationTests {

	@Test
	void regularServiceSchedulesCleanupAndUsesAsyncNotifications(@Autowired ApplicationContext context) {
		assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isNotEmpty();
		assertThat(context.containsBean(AsyncConfig.NOTIFICATIONS_EXECUTOR)).isTrue();
		assertThat(context.getBeansOfType(LambdaCleanupController.class)).isEmpty();
	}

}
