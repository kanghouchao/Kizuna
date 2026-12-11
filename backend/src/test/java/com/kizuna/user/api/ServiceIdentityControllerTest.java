package com.kizuna.user.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.ServiceIdentityCommand;
import com.kizuna.user.application.ServiceIdentityService;
import com.kizuna.user.application.ServiceIdentityViews;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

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

  @Test
  @DisplayName("一覧の各行は停止・再開が If-Match に送る版を持つこと")
  void listRowsCarryTheVersion() throws Exception {
    when(serviceIdentityService.list(any(), any()))
        .thenReturn(
            new PageImpl<>(
                List.of(
                    new ServiceIdentityViews.Summary(5L, "夜間バッチ", true, List.of(), Set.of(), 3L))));

    mockMvc
        .perform(get("/service-identities").with(jwtUser(42L, "PERM_SERVICE_ID_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].id").value(5))
        .andExpect(jsonPath("$.content[0].version").value(3));
  }

  @Test
  @DisplayName("授権変更・停止・再開は If-Match の版をサービスへ渡し、本文の版は 400")
  void writesTakeTheVersionFromIfMatch() throws Exception {
    var manage = jwtUser(42L, "PERM_SERVICE_ID_MANAGE");
    when(serviceIdentityService.update(eq(42L), eq(5L), eq(3L), any()))
        .thenReturn(new ServiceIdentityViews.Detail(5L, "夜間バッチ", true, List.of(), Set.of(2L), 4L));

    mockMvc
        .perform(update(UPDATE_BODY).header("If-Match", "\"3\""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(4));
    verify(serviceIdentityService)
        .update(42L, 5L, 3L, new ServiceIdentityCommand.UpdateGrants(Set.of(1L), Set.of(2L)));
    mockMvc
        .perform(post("/service-identities/5/suspension").header("If-Match", "\"4\"").with(manage))
        .andExpect(status().isNoContent());
    verify(serviceIdentityService).suspend(42L, 5L, 4L);
    mockMvc
        .perform(post("/service-identities/5/resumption").header("If-Match", "\"5\"").with(manage))
        .andExpect(status().isNoContent());
    verify(serviceIdentityService).resume(42L, 5L, 5L);

    mockMvc
        .perform(
            update(
                    """
                    {"role_ids":[1],"store_ids":[2],"version":3}
                    """)
                .header("If-Match", "\"3\""))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("If-Match の無い授権変更・停止・再開は 428 でサービスに届かないこと")
  void writesWithoutIfMatchArePreconditionRequired() throws Exception {
    var manage = jwtUser(42L, "PERM_SERVICE_ID_MANAGE");
    mockMvc.perform(update(UPDATE_BODY)).andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(post("/service-identities/5/suspension").with(manage))
        .andExpect(status().isPreconditionRequired());
    mockMvc
        .perform(post("/service-identities/5/resumption").with(manage))
        .andExpect(status().isPreconditionRequired());
    verifyNoInteractions(serviceIdentityService);
  }

  @Test
  @DisplayName("古い版の授権変更・停止・再開は 412")
  void staleVersionsArePreconditionFailed() throws Exception {
    var manage = jwtUser(42L, "PERM_SERVICE_ID_MANAGE");
    var stale = new PreconditionFailedException("古い版");
    when(serviceIdentityService.update(anyLong(), anyLong(), anyLong(), any())).thenThrow(stale);
    doThrow(stale).when(serviceIdentityService).suspend(anyLong(), anyLong(), anyLong());
    doThrow(stale).when(serviceIdentityService).resume(anyLong(), anyLong(), anyLong());

    mockMvc
        .perform(update(UPDATE_BODY).header("If-Match", "\"2\""))
        .andExpect(status().isPreconditionFailed());
    mockMvc
        .perform(post("/service-identities/5/suspension").header("If-Match", "\"2\"").with(manage))
        .andExpect(status().isPreconditionFailed());
    mockMvc
        .perform(post("/service-identities/5/resumption").header("If-Match", "\"2\"").with(manage))
        .andExpect(status().isPreconditionFailed());
  }

  private static final String UPDATE_BODY =
      """
      {"role_ids":[1],"store_ids":[2]}
      """;

  private static MockHttpServletRequestBuilder update(String body) {
    return put("/service-identities/5")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .with(jwtUser(42L, "PERM_SERVICE_ID_MANAGE"));
  }
}
