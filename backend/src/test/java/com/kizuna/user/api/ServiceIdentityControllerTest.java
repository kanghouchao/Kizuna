package com.kizuna.user.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.ServiceIdentityService;
import com.kizuna.user.application.StoreScopeResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ServiceIdentityController.class)
@Import({ServiceIdentityControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class ServiceIdentityControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private ServiceIdentityService serviceIdentityService;

  // @WebMvcTest が取り込む店舗スコープの interceptor と引数解決器の依存
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("同じ用途名の作成は 409 で、details に display_name を載せること")
  void duplicateDisplayNameIsConflictNamingTheField() throws Exception {
    String message = "この用途名は既に使われています";
    when(serviceIdentityService.create(anyLong(), any()))
        .thenThrow(new DuplicateValueException("display_name", message));

    mockMvc
        .perform(
            post("/service-identities")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"display_name":"夜間バッチ","role_ids":[1],"store_ids":[]}
                    """)
                .with(jwtUser(42L, "PERM_SERVICE_ID_MANAGE")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.details.display_name").value(message));
  }
}
