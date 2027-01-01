package com.influencer.payment.api.web;

import com.influencer.payment.api.security.SecurityConfig;
import com.influencer.payment.core.application.port.in.ManageBusinessPayoutAccountUseCase;
import com.influencer.payment.core.application.port.out.BusinessPayoutAccountRepositoryPort;
import com.influencer.payment.core.application.service.BusinessPayoutAccountService;
import com.influencer.payment.core.domain.model.BusinessPayoutAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.stream.Stream;

import static com.influencer.payment.api.web.WebTestSupport.BUSINESS_PROFILE_ID;
import static com.influencer.payment.api.web.WebTestSupport.NOW;
import static com.influencer.payment.api.web.WebTestSupport.USER_ID;
import static com.influencer.payment.api.web.WebTestSupport.admin;
import static com.influencer.payment.api.web.WebTestSupport.business;
import static com.influencer.payment.api.web.WebTestSupport.businessAccount;
import static com.influencer.payment.api.web.WebTestSupport.koc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * /api/v1/business-payout-accounts/mine (BUSINESS). Dùng service THẬT (repository mock) để kiểm luôn rule định dạng
 * BIN / số tài khoản / tên chủ tài khoản ở domain.
 */
@WebMvcTest(controllers = BusinessPayoutAccountController.class)
@Import({SecurityConfig.class, BusinessPayoutAccountControllerRequestTest.RealService.class})
class BusinessPayoutAccountControllerRequestTest {

    private static final String MINE = "/api/v1/business-payout-accounts/mine";

    @TestConfiguration
    static class RealService {
        @Bean
        ManageBusinessPayoutAccountUseCase businessPayoutAccountUseCase(BusinessPayoutAccountRepositoryPort repository) {
            return new BusinessPayoutAccountService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private BusinessPayoutAccountRepositoryPort repository;

    @BeforeEach
    void stub() {
        org.mockito.Mockito.reset(repository);
        when(repository.findByBusinessId(any())).thenReturn(Optional.empty());
        when(repository.save(any(), any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private ResultActions upsert(String body) throws Exception {
        return mvc.perform(put(MINE).with(business()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String body(String bin, String number, String holder) {
        return "{\"bankBin\":" + q(bin) + ",\"accountNumber\":" + q(number) + ",\"accountHolderName\":" + q(holder) + "}";
    }

    private static String q(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    @Nested
    class GetMine {

        @Test
        void notConfiguredYet() throws Exception {
            mvc.perform(get(MINE).with(business())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.configured").value(false))
                    .andExpect(jsonPath("$.bankBin").doesNotExist());
            verify(repository).findByBusinessId(BUSINESS_PROFILE_ID);
        }

        @Test
        void configured() throws Exception {
            when(repository.findByBusinessId(any())).thenReturn(Optional.of(businessAccount()));
            mvc.perform(get(MINE).with(business())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.configured").value(true))
                    .andExpect(jsonPath("$.bankBin").value("970415"))
                    .andExpect(jsonPath("$.accountHolderName").value("CONG TY A"));
        }

        @Test
        void businessWithoutProfileIs403() throws Exception {
            mvc.perform(get(MINE).with(jwt().jwt(j -> j.subject(USER_ID.toString()).claim("role", "business"))
                            .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                    "ROLE_BUSINESS"))))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("AUTH_001"));
        }

        @Test
        void businessProfileIdNotUuidTreatedAsMissing() throws Exception {
            mvc.perform(get(MINE).with(jwt().jwt(j -> j.subject(USER_ID.toString())
                                    .claim("business_profile_id", "not-a-uuid"))
                            .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                                    "ROLE_BUSINESS"))))
                    .andExpect(status().isForbidden());
        }
    }

    @Nested
    class PutMine {

        @Test
        void createsAndNormalizes() throws Exception {
            upsert(body("970415", "0123 4567 89", "  Nguyễn Văn Đức "))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.configured").value(true))
                    .andExpect(jsonPath("$.bankBin").value("970415"))
                    .andExpect(jsonPath("$.accountNumber").value("0123456789"))
                    .andExpect(jsonPath("$.accountHolderName").value("NGUYEN VAN DUC"));
            ArgumentCaptor<BusinessPayoutAccount> saved = ArgumentCaptor.forClass(BusinessPayoutAccount.class);
            verify(repository).save(saved.capture(), eq(USER_ID.toString()));
            assertThat(saved.getValue().getBusinessId()).isEqualTo(BUSINESS_PROFILE_ID);
        }

        @Test
        void updatesExisting() throws Exception {
            BusinessPayoutAccount existing = businessAccount();
            when(repository.findByBusinessId(any())).thenReturn(Optional.of(existing));
            upsert(body("970436", "9876543210", "Cong ty B")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.bankBin").value("970436"));
            verify(repository).save(eq(existing), any());
        }

        @Test
        void boundaries() throws Exception {
            upsert(body("970415", "1234", "AB")).andExpect(status().isOk());
            upsert(body("970415", "1".repeat(30), "A".repeat(100))).andExpect(status().isOk());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.influencer.payment.api.web.BusinessPayoutAccountControllerRequestTest#invalid")
        void invalidIs400(String caseName, String body, String code) throws Exception {
            upsert(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(code));
            verify(repository, never()).save(any(), any());
        }

        @Test
        void noBody() throws Exception {
            mvc.perform(put(MINE).with(business()).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("REQ_002"));
        }

        @Test
        void authAndRole() throws Exception {
            String valid = body("970415", "0123456789", "Cong ty A");
            mvc.perform(put(MINE).contentType(MediaType.APPLICATION_JSON).content(valid))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(MINE)).andExpect(status().isUnauthorized());
            mvc.perform(put(MINE).with(admin()).contentType(MediaType.APPLICATION_JSON).content(valid))
                    .andExpect(status().isForbidden());
            mvc.perform(put(MINE).with(koc()).contentType(MediaType.APPLICATION_JSON).content(valid))
                    .andExpect(status().isForbidden());
            mvc.perform(get(MINE).with(koc())).andExpect(status().isForbidden());
            verifyNoInteractions(repository);
        }
    }

    @Test
    void binWithSurroundingSpacesRejectedBySize() throws Exception {
        // Domain có strip() nhưng @Size(max = 6) chặn trước: " 970415 " (8 ký tự) → 400
        upsert(body(" 970415 ", "0123456789", "A B")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.bankBin").exists());
    }

    static Stream<Arguments> invalid() {
        return Stream.of(
                Arguments.of("object rỗng", "{}", "REQ_001"),
                Arguments.of("bankBin null", body(null, "0123456789", "A B"), "REQ_001"),
                Arguments.of("bankBin rỗng", body("", "0123456789", "A B"), "REQ_001"),
                Arguments.of("bankBin khoảng trắng", body("   ", "0123456789", "A B"), "REQ_001"),
                Arguments.of("bankBin 7 ký tự (@Size)", body("9704150", "0123456789", "A B"), "REQ_001"),
                Arguments.of("bankBin 5 số (domain)", body("97041", "0123456789", "A B"), "REQ_003"),
                Arguments.of("bankBin có chữ (domain)", body("97041a", "0123456789", "A B"), "REQ_003"),
                Arguments.of("accountNumber null", body("970415", null, "A B"), "REQ_001"),
                Arguments.of("accountNumber khoảng trắng", body("970415", "  ", "A B"), "REQ_001"),
                Arguments.of("accountNumber 41 ký tự (@Size)", body("970415", "1".repeat(41), "A B"), "REQ_001"),
                Arguments.of("accountNumber 3 ký tự (domain)", body("970415", "123", "A B"), "REQ_003"),
                Arguments.of("accountNumber 31 ký tự (domain)", body("970415", "1".repeat(31), "A B"), "REQ_003"),
                Arguments.of("accountNumber có gạch (domain)", body("970415", "0123-4567", "A B"), "REQ_003"),
                Arguments.of("holder null", body("970415", "0123456789", null), "REQ_001"),
                Arguments.of("holder rỗng", body("970415", "0123456789", ""), "REQ_001"),
                Arguments.of("holder 101 ký tự (@Size)", body("970415", "0123456789", "A".repeat(101)), "REQ_001"),
                Arguments.of("holder 1 ký tự (domain)", body("970415", "0123456789", "A"), "REQ_003"),
                Arguments.of("holder ký tự lạ (domain)", body("970415", "0123456789", "<script>"), "REQ_003"),
                Arguments.of("JSON hỏng giữa chừng", "{\"bankBin\":970415,\"accountNumber\":\"0123456789\","
                        + "\"accountHolderName\":\"A B\",\"x\":[}", "REQ_002"),
                Arguments.of("bankBin là object", "{\"bankBin\":{},\"accountNumber\":\"0123456789\","
                        + "\"accountHolderName\":\"A B\"}", "REQ_002"),
                Arguments.of("JSON hỏng", "{\"bankBin\":", "REQ_002"));
    }
}
