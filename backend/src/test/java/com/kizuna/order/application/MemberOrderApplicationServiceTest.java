package com.kizuna.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.member.application.MemberLookupService;
import com.kizuna.member.application.MemberLookupService.MemberLookup;
import com.kizuna.order.domain.InvalidOrderApplicationOperationException;
import com.kizuna.order.domain.MemberOrderApplicationView;
import com.kizuna.order.domain.OrderApplication;
import com.kizuna.order.domain.OrderApplicationRepository;
import com.kizuna.order.domain.OrderApplicationStatus;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.exception.StaleSessionException;
import com.kizuna.shared.storescope.StoreExistenceCheck;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class MemberOrderApplicationServiceTest {

  private static final long STORE_ID = 1L;
  private static final long OTHER_STORE_ID = 2L;
  private static final long MEMBER_ID = 100L;
  private static final long USER_ID = 50L;
  private static final long VERSION = 3L;
  private static final String MEMBER_CODE = "123456789012";
  private static final String DECLARED_NAME = "名乗り太郎";
  private static final String TIMEZONE = "Asia/Tokyo";

  @Mock OrderApplicationRepository orderApplicationRepository;
  @Mock OrderApplicationIntake orderApplicationIntake;
  @Mock MemberLookupService memberLookupService;
  @Mock StoreExistenceCheck storeExistenceCheck;
  @Mock BusinessDateService businessDateService;

  @InjectMocks MemberOrderApplicationService service;

  @Captor ArgumentCaptor<OrderApplication> applicationCaptor;

  @BeforeEach
  void stubAuthenticatedMember() {
    lenient()
        .when(businessDateService.currentBusinessDate())
        .thenReturn(LocalDate.now(ZoneId.of(TIMEZONE)));
    lenient()
        .when(memberLookupService.findByUserId(USER_ID))
        .thenReturn(Optional.of(new MemberLookup(MEMBER_ID, MEMBER_CODE)));
  }

  private LocalDate today() {
    return LocalDate.now(ZoneId.of(TIMEZONE));
  }

  private MemberOrderApplicationCommand requestFor(LocalDate date, String castId) {
    return requestFor(STORE_ID, date, castId);
  }

  private MemberOrderApplicationCommand requestFor(Long storeId, LocalDate date, String castId) {
    return new MemberOrderApplicationCommand(storeId, DECLARED_NAME, date, null, 2, castId, null);
  }

  private void stubSavedView() {
    when(orderApplicationRepository.save(any(OrderApplication.class)))
        .thenAnswer(i -> i.getArgument(0));
    MemberOrderApplicationView view = mock(MemberOrderApplicationView.class);
    when(orderApplicationRepository.findMemberView(anyLong(), any())).thenReturn(Optional.of(view));
  }

  @Test
  @DisplayName("申請が予約申請の PENDING 行として、人数と申請会員を持って起きること")
  void requestCreatesPendingApplication() {
    when(storeExistenceCheck.exists(STORE_ID)).thenReturn(true);
    stubSavedView();

    service.request(USER_ID, requestFor(today(), null));

    verify(orderApplicationRepository).save(applicationCaptor.capture());
    OrderApplication saved = applicationCaptor.getValue();
    assertThat(saved.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    assertThat(saved.getRequesterMemberId()).isEqualTo(MEMBER_ID);
    assertThat(saved.getRequesterMemberCode()).isEqualTo(MEMBER_CODE);
    assertThat(saved.getPax()).isEqualTo(2);
    assertThat(saved.getStoreId()).as("店舗文脈が無い経路でも店舗が確定していること").isEqualTo(STORE_ID);
    assertThat(saved.getOrderId()).as("申請時点では受注が生まれていないこと").isNull();
    assertThat(saved.getRequesterDeclaredName())
        .as("店舗へ名乗る名前が申請に残ること（確定時の自動整備が台帳行の氏名に使う）")
        .isEqualTo(DECLARED_NAME);
  }

  @Test
  @DisplayName("退会済みの会員からの申請は会員行を押さえた上でセッション無効として拒み、行を起こさないこと")
  void requestRejectsWithdrawnMember() {
    when(memberLookupService.isWithdrawn(MEMBER_ID)).thenReturn(true);

    assertThatThrownBy(() -> service.request(USER_ID, requestFor(today(), null)))
        .isInstanceOf(StaleSessionException.class);

    InOrder order = Mockito.inOrder(memberLookupService);
    order.verify(memberLookupService).lockForBalanceConfirmation(MEMBER_ID);
    order.verify(memberLookupService).isWithdrawn(MEMBER_ID);
    verify(orderApplicationRepository, never()).save(any());
  }

  @Test
  @DisplayName("存在しない店舗への申請を拒否すること")
  void requestRejectsUnknownStore() {
    when(storeExistenceCheck.exists(STORE_ID)).thenReturn(false);

    assertThatThrownBy(() -> service.request(USER_ID, requestFor(today(), null)))
        .isInstanceOf(ServiceException.class);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  @DisplayName("希望内容の判定を共有の受け付け判定へ、申請先の店舗・希望日・指名のまま委ねること")
  void requestDelegatesTheRequestedVisitToTheSharedIntake() {
    // 判定そのものは OrderApplicationIntakeTest が固定する。ここで見るのは、会員の入口が
    // 自前の判定を持たず、申請先の店舗で共有の判定を通すことだけ
    when(storeExistenceCheck.exists(OTHER_STORE_ID)).thenReturn(true);
    stubSavedView();

    service.request(USER_ID, requestFor(OTHER_STORE_ID, today().plusDays(3), "cast-1"));

    verify(orderApplicationIntake)
        .validateRequestedVisit(OTHER_STORE_ID, today().plusDays(3), "cast-1");
  }

  @Test
  @DisplayName("受け付け判定が撥ねた申請では行が起きないこと")
  void requestDoesNotWriteWhenTheSharedIntakeRejects() {
    when(storeExistenceCheck.exists(STORE_ID)).thenReturn(true);
    doThrow(new ServiceException("過去の日付は申請できません"))
        .when(orderApplicationIntake)
        .validateRequestedVisit(anyLong(), any(), any());

    assertThatThrownBy(() -> service.request(USER_ID, requestFor(today(), null)))
        .isInstanceOf(ServiceException.class);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  @DisplayName("一覧は本人が申請した予約に限って引くこと")
  void listQueriesOwnApplicationsOnly() {
    Pageable pageable = PageRequest.of(1, 20);
    when(orderApplicationRepository.findMemberViews(MEMBER_ID, pageable))
        .thenReturn(Page.empty(pageable));

    service.list(USER_ID, pageable);

    verify(orderApplicationRepository).findMemberViews(MEMBER_ID, pageable);
  }

  @Test
  @DisplayName("希望日を過ぎた PENDING は失効として返り、終端や当日以降の申請は失効でないこと")
  void listDerivesExpiryForStalePendingOnly() {
    MemberOrderApplicationView stale = memberView("a1", today().minusDays(1).toString());
    lenient().when(stale.getStatus()).thenReturn(OrderApplicationStatus.PENDING);
    MemberOrderApplicationView fresh = memberView("a2", today().toString());
    lenient().when(fresh.getStatus()).thenReturn(OrderApplicationStatus.PENDING);
    MemberOrderApplicationView declined = memberView("a3", today().minusDays(1).toString());
    lenient().when(declined.getStatus()).thenReturn(OrderApplicationStatus.DECLINED);
    when(orderApplicationRepository.findMemberViews(anyLong(), any(Pageable.class)))
        .thenReturn(new PageImpl<>(List.of(stale, fresh, declined)));

    Page<MemberOrderApplicationResult> page = service.list(USER_ID, PageRequest.of(0, 20));

    assertThat(page.getContent())
        .extracting(MemberOrderApplicationResult::expired)
        .containsExactly(true, false, false);
  }

  private static MemberOrderApplicationView memberView(String id, String businessDate) {
    MemberOrderApplicationView view = mock(MemberOrderApplicationView.class);
    lenient().when(view.getId()).thenReturn(id);
    lenient().when(view.getBusinessDate()).thenReturn(LocalDate.parse(businessDate));
    return view;
  }

  @Test
  @DisplayName("未処理の申請を本人が取り下げられ、実行者として本人が残ること")
  void withdrawTerminatesPendingApplication() {
    OrderApplication own =
        OrderApplication.builder()
            .status(OrderApplicationStatus.PENDING)
            .businessDate(today())
            .requesterMemberId(MEMBER_ID)
            .build();
    ReflectionTestUtils.setField(own, "version", VERSION);
    when(orderApplicationRepository.findByIdAndRequesterMemberId("a1", MEMBER_ID))
        .thenReturn(Optional.of(own));
    when(orderApplicationRepository.save(any(OrderApplication.class)))
        .thenAnswer(i -> i.getArgument(0));
    var view = mock(MemberOrderApplicationView.class);
    when(view.getVersion()).thenReturn(VERSION + 1);
    when(orderApplicationRepository.findMemberView(MEMBER_ID, "a1")).thenReturn(Optional.of(view));

    assertThat(service.withdraw(USER_ID, "a1", VERSION).version()).isEqualTo(VERSION + 1);

    assertThat(own.getStatus()).isEqualTo(OrderApplicationStatus.WITHDRAWN);
    assertThat(own.getProcessedBy()).isEqualTo(USER_ID);
  }

  @Test
  @DisplayName("取り下げ済みの申請への取り下げは書かずに現況を返すこと（内容を持たない遷移）")
  void withdrawOfAWithdrawnApplicationReturnsItUnchanged() {
    OrderApplication own =
        OrderApplication.builder()
            .status(OrderApplicationStatus.WITHDRAWN)
            .businessDate(today())
            .requesterMemberId(MEMBER_ID)
            .processedBy(USER_ID + 1)
            .build();
    ReflectionTestUtils.setField(own, "version", VERSION);
    when(orderApplicationRepository.findByIdAndRequesterMemberId("a1", MEMBER_ID))
        .thenReturn(Optional.of(own));
    var view = mock(MemberOrderApplicationView.class);
    when(view.getStatus()).thenReturn(OrderApplicationStatus.WITHDRAWN);
    when(orderApplicationRepository.findMemberView(MEMBER_ID, "a1")).thenReturn(Optional.of(view));

    assertThat(service.withdraw(USER_ID, "a1", VERSION).status())
        .isEqualTo(OrderApplicationStatus.WITHDRAWN);
    assertThat(own.getProcessedBy()).isEqualTo(USER_ID + 1);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @ParameterizedTest
  @EnumSource(
      value = OrderApplicationStatus.class,
      names = {"PENDING", "WITHDRAWN", "CONFIRMED"})
  @DisplayName("読んだ版がずれた取り下げは状態に依らず 412 で撥ね、何も書かないこと")
  void withdrawWithAStaleVersionIsAPreconditionFailureWhateverTheStatus(
      OrderApplicationStatus status) {
    OrderApplication own =
        OrderApplication.builder()
            .status(status)
            .businessDate(today())
            .requesterMemberId(MEMBER_ID)
            .build();
    ReflectionTestUtils.setField(own, "version", VERSION + 1);
    when(orderApplicationRepository.findByIdAndRequesterMemberId("a1", MEMBER_ID))
        .thenReturn(Optional.of(own));

    assertThatThrownBy(() -> service.withdraw(USER_ID, "a1", VERSION))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(own.getStatus()).isEqualTo(status);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  @DisplayName("確定・謝絶の後は本人でも取り下げられないこと")
  void withdrawRejectsProcessedApplication() {
    OrderApplication own =
        OrderApplication.builder()
            .status(OrderApplicationStatus.CONFIRMED)
            .businessDate(today())
            .requesterMemberId(MEMBER_ID)
            .build();
    ReflectionTestUtils.setField(own, "version", VERSION);
    when(orderApplicationRepository.findByIdAndRequesterMemberId("a1", MEMBER_ID))
        .thenReturn(Optional.of(own));

    assertThatThrownBy(() -> service.withdraw(USER_ID, "a1", VERSION))
        .isInstanceOf(InvalidOrderApplicationOperationException.class);
    assertThat(own.getStatus()).isEqualTo(OrderApplicationStatus.CONFIRMED);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  @DisplayName("他人の申請は見つからないものとして扱うこと（存在を漏らさない）")
  void withdrawTreatsOthersApplicationAsNotFound() {
    OrderApplication others =
        OrderApplication.builder()
            .status(OrderApplicationStatus.PENDING)
            .businessDate(today())
            .requesterMemberId(999L)
            .build();
    // 申請者の一致は問い合わせが持つ。他人の申請はその本人の会員 id でしか引けない
    lenient()
        .when(orderApplicationRepository.findByIdAndRequesterMemberId("a1", 999L))
        .thenReturn(Optional.of(others));

    assertThatThrownBy(() -> service.withdraw(USER_ID, "a1", VERSION))
        .isInstanceOf(NotFoundException.class);
    verify(orderApplicationRepository).findByIdAndRequesterMemberId("a1", MEMBER_ID);
    assertThat(others.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  @DisplayName("申請者会員が欠落した申請（会員行の削除後）は本人経路から取り下げられないこと")
  void withdrawTreatsDetachedApplicationAsNotFound() {
    OrderApplication detached =
        OrderApplication.builder()
            .status(OrderApplicationStatus.PENDING)
            .businessDate(today())
            .build();
    lenient()
        .when(orderApplicationRepository.findByIdAndRequesterMemberId(eq("a1"), isNull()))
        .thenReturn(Optional.of(detached));

    assertThatThrownBy(() -> service.withdraw(USER_ID, "a1", VERSION))
        .isInstanceOf(NotFoundException.class);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  @DisplayName("会員でない主体は本人経路を使えないこと")
  void rejectsNonMemberPrincipal() {
    when(memberLookupService.findByUserId(USER_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.list(USER_ID, PageRequest.of(0, 20)))
        .isInstanceOf(StaleSessionException.class);
    verify(orderApplicationRepository, never()).findMemberViews(anyLong(), any(Pageable.class));
  }
}
