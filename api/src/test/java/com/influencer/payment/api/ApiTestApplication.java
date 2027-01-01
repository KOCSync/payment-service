package com.influencer.payment.api;

import com.influencer.payment.api.security.WebSecurityProperties;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** Cấu hình gốc cho test slice @WebMvcTest của module api (module api không có @SpringBootApplication). */
@SpringBootApplication
@EnableConfigurationProperties(WebSecurityProperties.class)
public class ApiTestApplication {
}
