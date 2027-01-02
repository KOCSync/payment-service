package com.influencer.payment.api.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Body JSON của REST API (public + /internal): số hoặc boolean gửi vào field String → 400 (REQ_002),
 * không lặng lẽ đổi {@code 12345678} thành {@code "12345678"}. Chiều chuỗi → số ({@code "amount":"5000"}) giữ nguyên.
 * <p>
 * Chỉ áp cho converter của Spring MVC: thay bằng converter mới dùng bản copy của ObjectMapper, không sửa bean
 * ObjectMapper/converter dùng chung (RestClient gọi PayOS, webhook PayOS đọc body dạng chuỗi rồi {@code readTree}).
 */
@Configuration
public class StrictJsonMvcConfig implements WebMvcConfigurer {

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (int i = 0; i < converters.size(); i++) {
            if (converters.get(i) instanceof MappingJackson2HttpMessageConverter jackson) {
                MappingJackson2HttpMessageConverter replacement =
                        new MappingJackson2HttpMessageConverter(strict(jackson.getObjectMapper()));
                replacement.setSupportedMediaTypes(jackson.getSupportedMediaTypes());
                converters.set(i, replacement);
            }
        }
    }

    static ObjectMapper strict(ObjectMapper shared) {
        ObjectMapper strict = shared.copy();
        strict.coercionConfigFor(LogicalType.Textual)
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
        return strict;
    }
}
