package com.kizuna.cast.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kizuna.cast.api.dto.CastFieldDefinitionMapperImpl;
import com.kizuna.cast.application.CastFieldDefinitionService;
import com.kizuna.cast.domain.CastFieldDefinition;
import com.kizuna.cast.domain.CastFieldDefinitionPatch;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(CastFieldDefinitionController.class)
@Import({
  CastFieldDefinitionControllerTest.MethodSecurityConfig.class,
  StoreScopeHolder.class,
  CastFieldDefinitionMapperImpl.class
})
class CastFieldDefinitionControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  @Autowired private MockMvc mockMvc;

  @MockitoBean private CastFieldDefinitionService service;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean StoreScopeResolver storeScopeResolver;

  private static final String LABEL = "{\"label\":\"血液型\"}";

  @BeforeEach
  void authorizeStore() {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L)));
    when(storeExistenceCheck.exists(anyLong())).thenReturn(true);
  }

  private static CastFieldDefinition definition(long version) {
    var definition =
        CastFieldDefinition.builder()
            .key("blood")
            .label("血液型")
            .displayOrder(0)
            .isPublic(false)
            .build();
    definition.setId("d1");
    ReflectionTestUtils.setField(definition, "version", version);
    return definition;
  }

  private ResultActions write(MockHttpServletRequestBuilder request, String ifMatch, String body)
      throws Exception {
    request.with(jwtUser(42L, "PERM_CAST_FIELD_DEF_MANAGE")).header("X-Store-ID", "1");
    if (body != null) request.contentType("application/json").content(body);
    if (ifMatch != null) request.header("If-Match", ifMatch);
    return mockMvc.perform(request);
  }

  @Test
  @DisplayName("一覧の各定義は自身の版を返すこと")
  void listCarriesEachDefinitionVersion() throws Exception {
    when(service.list(1L)).thenReturn(List.of(definition(5L)));
    mockMvc
        .perform(
            get("/casts/fields")
                .with(jwtUser(42L, "PERM_CAST_FIELD_DEF_VIEW"))
                .header("X-Store-ID", "1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].version").value(5));
  }

  @Test
  @DisplayName("更新と削除は定義の版を If-Match で受け取り、サービスへ渡すこと")
  void writesTakeTheDefinitionVersionFromIfMatch() throws Exception {
    when(service.update(eq(1L), eq("d1"), eq(2L), any(CastFieldDefinitionPatch.class), eq(42L)))
        .thenReturn(definition(3L));
    write(put("/casts/fields/d1"), "\"2\"", LABEL)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(3));
    write(delete("/casts/fields/d1"), "\"4\"", null).andExpect(status().isNoContent());
    verify(service).delete(1L, "d1", 4L, 42L);
  }

  @Test
  @DisplayName("If-Match の欠落は 428、形式違いは 400 で、サービスに届かないこと")
  void missingIfMatchIs428AndMalformedIs400() throws Exception {
    write(put("/casts/fields/d1"), null, LABEL).andExpect(status().is(428));
    write(delete("/casts/fields/d1"), null, null).andExpect(status().is(428));
    write(put("/casts/fields/d1"), "2", LABEL).andExpect(status().isBadRequest());
    write(delete("/casts/fields/d1"), "W/\"2\"", null).andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @Test
  @DisplayName("見た版より定義が新しければ 412 になること")
  void staleVersionIsPreconditionFailed() throws Exception {
    when(service.update(eq(1L), eq("d1"), eq(2L), any(), eq(42L)))
        .thenThrow(new PreconditionFailedException("カスタムフィールド定義が他の操作で更新されています"));
    write(put("/casts/fields/d1"), "\"2\"", LABEL).andExpect(status().isPreconditionFailed());
  }
}
