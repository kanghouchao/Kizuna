package com.kizuna.memberconsole.api;

import static com.kizuna.shared.web.JwtRequests.jwtUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.kizuna.customer.application.CustomerMemberLinkDirectory.MemberLinks;
import com.kizuna.member.application.MemberDirectoryService.MemberProfile;
import com.kizuna.member.application.MemberDirectoryService.MemberSummary;
import com.kizuna.member.application.MemberStatusFilter;
import com.kizuna.member.domain.MemberAlreadyWithdrawnException;
import com.kizuna.memberconsole.application.MemberConsoleService;
import com.kizuna.memberconsole.application.MemberDetail;
import com.kizuna.point.domain.PointEntry;
import com.kizuna.settings.application.SystemConfigService;
import com.kizuna.shared.exception.CommonExceptionHandler;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.user.application.StoreScopeResolver;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** 会員コンソールの入口が MEMBER_VIEW / MEMBER_WITHDRAW で仕切られ、状態の既定・検索語・店舗集合・操作者を service へ渡すことの単体テスト。 */
@WebMvcTest(MemberConsoleController.class)
@Import({
  MemberConsoleControllerTest.MethodSecurityConfig.class,
  CommonExceptionHandler.class,
  StoreScopeHolder.class
})
class MemberConsoleControllerTest {

  @TestConfiguration
  @EnableMethodSecurity
  static class MethodSecurityConfig {}

  private static final long STAFF_USER_ID = 42L;

  @Autowired private MockMvc mockMvc;

  @MockitoBean private MemberConsoleService memberConsoleService;
  @MockitoBean private SystemConfigService systemConfigService;
  @MockitoBean private StoreExistenceCheck storeExistenceCheck;
  @MockitoBean private StoreScopeResolver storeScopeResolver;

  @Test
  @DisplayName("MEMBER_VIEW が無い職員には一覧も詳細も 403 で、service に到達しないこと")
  void listAndDetailRequireMemberView() throws Exception {
    mockMvc
        .perform(get("/members").with(staff("PERM_STAFF_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(get("/members/7").with(staff("PERM_STAFF_MANAGE")))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(get("/members/7/point-entries").with(staff("PERM_STAFF_MANAGE")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(memberConsoleService);
  }

  @Test
  @DisplayName("一覧の状態の既定は有効（未退会）で、検索語は無しとして渡ること")
  void listDefaultsToActive() throws Exception {
    when(memberConsoleService.list(any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of(summary(1L, null, false))));

    mockMvc
        .perform(get("/members").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].member_code").value("123456789012"));

    verify(memberConsoleService).list(eq(MemberStatusFilter.ACTIVE), eq(null), any(Pageable.class));
  }

  @Test
  @DisplayName("一覧の行は検証の有無だけを真偽値で持ち、検証日時は載らないこと")
  void listCarriesEmailVerifiedAsBoolean() throws Exception {
    when(memberConsoleService.list(any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of(summary(1L, null, false), summary(2L, null, true))));

    mockMvc
        .perform(get("/members").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].email_verified").value(false))
        .andExpect(jsonPath("$.content[1].email_verified").value(true))
        .andExpect(jsonPath("$.content[1].email_verified_at").doesNotExist());
  }

  @Test
  @DisplayName("詳細は代行退会の If-Match に送る会員行の版を返すこと")
  void detailCarriesMemberVersion() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L)));
    when(memberConsoleService.detail(eq(7L), any())).thenReturn(detail(null));

    mockMvc
        .perform(get("/members/7").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").value(4));
  }

  @Test
  @DisplayName("詳細は検証日時を返し、未検証の会員では項目ごと消えること")
  void detailCarriesEmailVerifiedAtOnlyWhenVerified() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L)));
    OffsetDateTime verifiedAt = OffsetDateTime.parse("2026-10-26T10:00:00+09:00");
    when(memberConsoleService.detail(eq(7L), any())).thenReturn(detail(verifiedAt));
    String body =
        mockMvc
            .perform(get("/members/7").with(staff("PERM_MEMBER_VIEW")))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(OffsetDateTime.parse(JsonPath.<String>read(body, "$.email_verified_at")))
        .isAtSameInstantAs(verifiedAt);

    when(memberConsoleService.detail(eq(7L), any())).thenReturn(detail(null));
    mockMvc
        .perform(get("/members/7").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email_verified_at").doesNotExist());
  }

  @Test
  @DisplayName("状態と検索語を指定すると、そのまま service へ渡ること")
  void listPassesStatusAndSearch() throws Exception {
    when(memberConsoleService.list(any(), any(), any())).thenReturn(new PageImpl<>(List.of()));

    mockMvc
        .perform(
            get("/members?status=WITHDRAWN&search=hanako@example.com")
                .with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk());

    verify(memberConsoleService)
        .list(eq(MemberStatusFilter.WITHDRAWN), eq("hanako@example.com"), any(Pageable.class));
  }

  @Test
  @DisplayName("目録に無い状態は束縛の段階で 400 になること")
  void unknownStatusIsRejected() throws Exception {
    mockMvc
        .perform(get("/members?status=DELETED").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(memberConsoleService);
  }

  @Test
  @DisplayName("詳細は要求ごとに解決した授権店舗集合を service へ渡すこと")
  void detailPassesResolvedStoreScope() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(3L)));
    ArgumentCaptor<StoreScope> scope = ArgumentCaptor.forClass(StoreScope.class);
    when(memberConsoleService.detail(eq(7L), scope.capture())).thenReturn(detail(null));

    mockMvc
        .perform(get("/members/7").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.member_code").value("123456789012"))
        .andExpect(jsonPath("$.other_store_link_count").value(2));

    assertThat(scope.getValue().storeIds()).containsExactly(3L);
  }

  @Test
  @DisplayName("店舗集合を解決できない主体の詳細は 403 で、service に到達しないこと")
  void detailWithoutScopeIsForbidden() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(null);

    mockMvc
        .perform(get("/members/7").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isForbidden());
    verifyNoInteractions(memberConsoleService);
  }

  @Test
  @DisplayName("存在しない会員の詳細は 404 であること")
  void detailOfMissingMemberIsNotFound() throws Exception {
    when(storeScopeResolver.resolve(any())).thenReturn(new StoreScope(Set.of(1L)));
    when(memberConsoleService.detail(anyLong(), any()))
        .thenThrow(new NotFoundException("会員が見つかりません"));

    mockMvc
        .perform(get("/members/999").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isNotFound());
  }

  @Test
  @DisplayName("明細は記帳の新しい順を既定の並びとして service へ渡し、Page で返すこと")
  void pointEntriesAreAPageNewestFirst() throws Exception {
    var pageable = ArgumentCaptor.forClass(Pageable.class);
    when(memberConsoleService.entries(eq(7L), pageable.capture()))
        .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

    mockMvc
        .perform(get("/members/7/point-entries").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.total_elements").value(0));

    assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
    assertThat(pageable.getValue().getSort())
        .isEqualTo(Sort.by(Sort.Direction.DESC, PointEntry::getCreatedAt, PointEntry::getId));
  }

  @Test
  @DisplayName("MEMBER_WITHDRAW を持つ職員は If-Match の版と理由を添えて代行退会でき、操作者はトークンの利用者 ID であること")
  void staffWithMemberWithdrawCanWithdraw() throws Exception {
    mockMvc
        .perform(withdrawal("{\"reason\":\"本人からの電話依頼\"}").with(staff("PERM_MEMBER_WITHDRAW")))
        .andExpect(status().isNoContent());

    verify(memberConsoleService).withdraw(7L, 5L, STAFF_USER_ID, "本人からの電話依頼");
  }

  @Test
  @DisplayName("If-Match の無い代行退会は 428 で、service に到達しないこと")
  void missingIfMatchIsPreconditionRequired() throws Exception {
    mockMvc
        .perform(
            post("/members/7/withdrawal")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"理由\"}")
                .with(staff("PERM_MEMBER_WITHDRAW")))
        .andExpect(status().isPreconditionRequired());

    verify(memberConsoleService, never()).withdraw(anyLong(), anyLong(), anyLong(), anyString());
  }

  @Test
  @DisplayName("見た版より会員行が新しければ代行退会は 412 で返ること")
  void staleVersionIsPreconditionFailed() throws Exception {
    doThrow(new PreconditionFailedException("会員が他の操作で更新されています"))
        .when(memberConsoleService)
        .withdraw(anyLong(), anyLong(), anyLong(), anyString());

    mockMvc
        .perform(withdrawal("{\"reason\":\"再度\"}").with(staff("PERM_MEMBER_WITHDRAW")))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  @DisplayName("MEMBER_VIEW だけの職員の代行退会は 403 で、service に到達しないこと")
  void memberViewOnlyCannotWithdraw() throws Exception {
    mockMvc
        .perform(withdrawal("{\"reason\":\"理由\"}").with(staff("PERM_MEMBER_VIEW")))
        .andExpect(status().isForbidden());

    verify(memberConsoleService, never()).withdraw(anyLong(), anyLong(), anyLong(), anyString());
  }

  @Test
  @DisplayName("理由が空なら 400 で、退会処理には到達しないこと")
  void blankReasonIsRejected() throws Exception {
    mockMvc
        .perform(withdrawal("{\"reason\":\"  \"}").with(staff("PERM_MEMBER_WITHDRAW")))
        .andExpect(status().isBadRequest());

    verify(memberConsoleService, never()).withdraw(anyLong(), anyLong(), anyLong(), anyString());
  }

  @Test
  @DisplayName("退会済みの再退会は 409 で返ること")
  void secondWithdrawalConflicts() throws Exception {
    doThrow(new MemberAlreadyWithdrawnException())
        .when(memberConsoleService)
        .withdraw(anyLong(), anyLong(), anyLong(), anyString());

    mockMvc
        .perform(withdrawal("{\"reason\":\"再度\"}").with(staff("PERM_MEMBER_WITHDRAW")))
        .andExpect(status().isConflict());
  }

  private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
      withdrawal(String body) {
    return post("/members/7/withdrawal")
        .contentType(MediaType.APPLICATION_JSON)
        .header("If-Match", "\"5\"")
        .content(body);
  }

  private static RequestPostProcessor staff(String... authorities) {
    return jwtUser(STAFF_USER_ID, authorities);
  }

  private static MemberSummary summary(long id, OffsetDateTime withdrawnAt, boolean emailVerified) {
    return new MemberSummary(
        id,
        "123456789012",
        "会員 花子",
        "hanako@example.com",
        "BRONZE",
        OffsetDateTime.now(),
        withdrawnAt,
        emailVerified);
  }

  private static MemberDetail detail(OffsetDateTime emailVerifiedAt) {
    return new MemberDetail(
        new MemberProfile(
            7L,
            4L,
            "123456789012",
            10L,
            "会員 花子",
            "hanako@example.com",
            emailVerifiedAt,
            false,
            "SILVER",
            OffsetDateTime.now(),
            null,
            null,
            null,
            false,
            null,
            List.of()),
        300L,
        List.of(),
        new MemberLinks(List.of(), 2L));
  }
}
