package com.kizuna.user.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.RoleCommand;
import com.kizuna.user.application.RoleService;
import com.kizuna.user.application.RoleViews;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(RoleController.class)
@Import({RoleControllerTest.MethodSecurityConfig.class, StoreScopeHolder.class})
class RoleControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private RoleService roleService;

  // @WebMvcTest が取り込む店舗スコープの interceptor と引数解決器の依存
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  private static final String UPDATE_BODY =
      """
      {"name":"受付リーダー","permissions":["ORDER_MANAGE"]}
      """;

  private static MockHttpServletRequestBuilder update() {
    return put("/roles/7")
        .contentType(MediaType.APPLICATION_JSON)
        .content(UPDATE_BODY)
        .with(jwtUser(42L, "PERM_ROLE_MANAGE"));
  }

  private static MockHttpServletRequestBuilder remove() {
    return delete("/roles/7").with(jwtUser(42L, "PERM_ROLE_MANAGE"));
  }

  @Test
  void listCarriesTheVersionTheDeleteSendsInIfMatch() throws Exception {
    when(roleService.list()).thenReturn(List.of(new RoleViews.Summary(7L, "受付", false, 3L, 4L)));

    mockMvc
        .perform(get("/roles").with(jwtUser(42L, "PERM_ROLE_MANAGE")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(7))
        .andExpect(jsonPath("$[0].version").value(4));
  }

  @Test
  void updateAndDeleteTakeTheVersionFromIfMatch() throws Exception {
    when(roleService.update(eq(42L), eq(7L), eq(3L), any()))
        .thenReturn(new RoleViews.Detail(7L, "受付リーダー", false, List.of("ORDER_MANAGE"), 4L));

    mockMvc
        .perform(update().header("If-Match", "\"3\""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(4));
    verify(roleService)
        .update(42L, 7L, 3L, new RoleCommand.Update("受付リーダー", Set.of("ORDER_MANAGE")));

    mockMvc.perform(remove().header("If-Match", "\"5\"")).andExpect(status().isNoContent());
    verify(roleService).delete(42L, 7L, 5L);
  }

  @Test
  void writesWithoutIfMatchArePreconditionRequired() throws Exception {
    mockMvc.perform(update()).andExpect(status().isPreconditionRequired());
    mockMvc.perform(remove()).andExpect(status().isPreconditionRequired());
    verifyNoInteractions(roleService);
  }

  @Test
  void aStaleVersionIsPreconditionFailed() throws Exception {
    when(roleService.update(anyLong(), anyLong(), anyLong(), any()))
        .thenThrow(new PreconditionFailedException("古い版"));
    doThrow(new PreconditionFailedException("古い版"))
        .when(roleService)
        .delete(anyLong(), anyLong(), anyLong());

    mockMvc
        .perform(update().header("If-Match", "\"2\""))
        .andExpect(status().isPreconditionFailed())
        .andExpect(jsonPath("$.error").value("古い版"));
    mockMvc
        .perform(remove().header("If-Match", "\"2\""))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  void aVersionLeftInTheBodyIsABadRequest() throws Exception {
    mockMvc
        .perform(
            put("/roles/7")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"name":"受付リーダー","permissions":["ORDER_MANAGE"],"version":3}
                    """)
                .header("If-Match", "\"3\"")
                .with(jwtUser(42L, "PERM_ROLE_MANAGE")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(roleService);
  }
}
