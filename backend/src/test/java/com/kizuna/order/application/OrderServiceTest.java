package com.kizuna.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.cast.domain.CastEnrollment;
import com.kizuna.cast.domain.CastEnrollmentStatus;
import com.kizuna.customer.application.CustomerProvisioningService;
import com.kizuna.customer.application.CustomerReferenceResolver;
import com.kizuna.customer.domain.Customer;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerMemberLink;
import com.kizuna.customer.domain.CustomerMemberLinkRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.customer.domain.LinkReason;
import com.kizuna.customer.domain.LinkStatus;
import com.kizuna.medium.lookup.MediumLookup;
import com.kizuna.order.api.dto.ContactSnapshotRequest;
import com.kizuna.order.api.dto.CustomerSelectionRequest;
import com.kizuna.order.api.dto.OrderApplicationConfirmationRequest;
import com.kizuna.order.api.dto.OrderCreateRequest;
import com.kizuna.order.api.dto.OrderMapper;
import com.kizuna.order.api.dto.OrderUpdateRequest;
import com.kizuna.order.domain.AcquisitionSource;
import com.kizuna.order.domain.IllegalOrderStateTransitionException;
import com.kizuna.order.domain.InvalidOrderFeeLineException;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderAcquisition;
import com.kizuna.order.domain.OrderApplication;
import com.kizuna.order.domain.OrderApplicationRepository;
import com.kizuna.order.domain.OrderApplicationStatus;
import com.kizuna.order.domain.OrderCourses;
import com.kizuna.order.domain.OrderFeeLineDraft;
import com.kizuna.order.domain.OrderFeeLineKind;
import com.kizuna.order.domain.OrderReceiptToken;
import com.kizuna.order.domain.OrderReceiptTokenRepository;
import com.kizuna.order.domain.OrderReceiptTokenStatus;
import com.kizuna.order.domain.OrderRepository;
import com.kizuna.order.domain.OrderStatus;
import com.kizuna.order.domain.OrderView;
import com.kizuna.order.domain.ReceptionRoute;
import com.kizuna.order.infrastructure.OrderSearchQuery;
import com.kizuna.order.infrastructure.ReceiptTokenGenerator;
import com.kizuna.point.application.PointLedgerService;
import com.kizuna.point.application.PointLedgerService.PointQuote;
import com.kizuna.service.application.OrderServiceCatalog;
import com.kizuna.service.application.OrderServiceTerms;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shift.application.ConfirmedShiftLookupService;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.application.ReceptionistEligibilityService;
import com.kizuna.user.domain.PermissionCode;
import com.kizuna.user.domain.RoleRepository;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

  @Mock BusinessAudit businessAudit;
  @Mock BusinessContactPermissions businessContactPermissions;
  @Mock GuestApplicationConsent guestConsent;
  @Mock OrderRepository orderRepository;
  @Mock OrderApplicationRepository orderApplicationRepository;
  @Mock OrderSearchQuery orderSearchQuery;
  @Mock CustomerRepository customerRepository;
  @Mock CustomerContactRepository customerContactRepository;
  @Mock CustomerMemberLinkRepository customerMemberLinkRepository;
  @Mock CustomerReferenceResolver customerReferenceResolver;
  @Mock OrderReceiptTokenRepository orderReceiptTokenRepository;
  @Mock ReceiptTokenGenerator receiptTokenGenerator;
  @Mock NominatableCastLookup nominatableCast;
  @Mock ConfirmedShiftLookupService confirmedShiftLookupService;
  @Mock PointLedgerService pointLedgerService;
  @Mock AttributionMaterializer materializer;
  private final UserRepository userRepository = Mockito.mock(UserRepository.class);

  private final RoleRepository roleRepository = Mockito.mock(RoleRepository.class);

  @Spy
  private ReceptionistEligibilityService receptionistEligibilityService =
      new ReceptionistEligibilityService(userRepository, roleRepository);

  @Mock BusinessDateService businessDateService;
  private final OrderMapper mapper = Mappers.getMapper(OrderMapper.class);

  @Mock private OrderSpecialServices specialServices;
  @Mock private OrderConfirmation confirmation;
  @Mock MediumLookup mediumLookup;

  @InjectMocks OrderService service;

  @BeforeEach
  void wireCustomerProvisioning() {
    Mockito.lenient().when(pointLedgerService.usageUnit()).thenReturn(100);
    Mockito.lenient()
        .when(pointLedgerService.quote(anyLong(), anyInt(), anyInt()))
        .thenReturn(new PointQuote(100000L, 100, 0, null));

    var catalog = Mockito.mock(OrderServiceCatalog.class);
    Mockito.lenient()
        .when(catalog.current(eq(STORE_ID), nullable(String.class), any()))
        .thenReturn(
            new OrderServiceTerms(
                "course", "revision", 1, "基本", 60, 0, 0, OffsetDateTime.now(), false));
    ReflectionTestUtils.setField(
        service,
        "calculation",
        new OrderCalculation(
            catalog, confirmation, new OrderFeeLineSelection(catalog), specialServices));
    Mockito.lenient()
        .when(orderRepository.findByIdAndStoreIdForUpdate(nullable(String.class), eq(STORE_ID)))
        .thenAnswer(
            inv ->
                orderRepository
                    .findByIdAndStoreId(inv.getArgument(0), STORE_ID)
                    .map(OrderServiceTest::loaded));
    Mockito.lenient()
        .when(orderRepository.findLockTargets(nullable(String.class), eq(STORE_ID)))
        .thenAnswer(
            inv ->
                orderRepository
                    .findByIdAndStoreId(inv.getArgument(0), STORE_ID)
                    .map(OrderServiceTest::loaded)
                    .map(OrderServiceTest::lockTargets));
    Mockito.lenient()
        .when(
            orderApplicationRepository.findByIdAndStoreIdForUpdate(
                nullable(String.class), eq(STORE_ID)))
        .thenAnswer(
            inv ->
                orderApplicationRepository
                    .findByIdAndStoreId(inv.getArgument(0), STORE_ID)
                    .map(OrderServiceTest::loaded));

    ReflectionTestUtils.setField(
        service,
        "queryService",
        new OrderQueryService(
            orderRepository,
            orderApplicationRepository,
            orderSearchQuery,
            customerRepository,
            customerContactRepository,
            nominatableCast,
            receptionistEligibilityService,
            businessDateService,
            guestConsent,
            businessContactPermissions,
            specialServices,
            mediumLookup));
    ReflectionTestUtils.setField(
        service,
        "customerProvisioningService",
        new CustomerProvisioningService(
            customerRepository, customerMemberLinkRepository, customerReferenceResolver));
  }

  /** 読み出した行は必ず版を持つ。組み立てただけの行には、要求が {@code If-Match} で送る現在の版を持たせる。 */
  private static <T> T loaded(T entity) {
    if (ReflectionTestUtils.getField(entity, "version") == null)
      ReflectionTestUtils.setField(entity, "version", CURRENT_VERSION);
    return entity;
  }

  /** 受注をロックせずに読んだ参照先。押さえるまでに変わらなければ、押さえた受注と同じ値になる。 */
  private static OrderRepository.LockTargets lockTargets(Order order) {
    String customerId = order.getCustomerId();
    String castId = order.getCastId();
    Long version = order.getVersion();
    var targets = mock(OrderRepository.LockTargets.class);
    lenient().when(targets.getVersion()).thenReturn(version);
    lenient().when(targets.getCustomerId()).thenReturn(customerId);
    lenient().when(targets.getCastId()).thenReturn(castId);
    return targets;
  }

  @Captor ArgumentCaptor<Map<String, String>> beforeAudit;
  @Captor ArgumentCaptor<Map<String, String>> afterAudit;
  @Captor ArgumentCaptor<Order> orderCaptor;
  @Captor ArgumentCaptor<Customer> customerCaptor;
  @Captor ArgumentCaptor<CustomerMemberLink> linkCaptor;

  private static final long STORE_ID = 7L;

  /** 作成・確定の実行者。受付担当を明示する要求では補完へ到達しない。 */
  private static final long ACTOR_ID = 42L;

  /** 受付担当ヘルパーが持つ既定ロール id。@BeforeEach で ORDER_MANAGE を含むものとして緩く stub する。 */
  private static final long STAFF_ROLE_ID = 30L;

  @BeforeEach
  void stubReceptionistRole() {
    // 受付担当検証・受付候補一覧はいずれも「ORDER_MANAGE を含むロール id 集合」を照会する。happy path 用に
    // 既定ロールを含む前提で lenient stub し、検証へ到達しないテストで UnnecessaryStubbing を出さない。
    lenient()
        .when(roleRepository.findIdsByPermissionCode(PermissionCode.ORDER_MANAGE.name()))
        .thenReturn(Set.of(STAFF_ROLE_ID));
    lenient()
        .when(materializer.materialize(anyLong(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(new AttributionMaterializer.Result(0, 0, null, false));
  }

  private User receptionist(UserType userType, Set<Long> storeIds) {
    return User.builder()
        .email("receptionist@kizuna.test")
        .password("pw")
        .displayName("受付担当")
        .enabled(true)
        .userType(userType)
        .roleIds(userType == UserType.STAFF ? Set.of(STAFF_ROLE_ID) : Set.of())
        .storeIds(storeIds)
        .build();
  }

  /** 現店舗(store_id=1)を授権し ORDER_MANAGE 権限を持つ受付担当者。 */
  private User authorizedReceptionist() {
    return receptionist(UserType.STAFF, Set.of(STORE_ID));
  }

  /**
   * 述語が「成立する」と答えたときに返るキャスト。
   *
   * <p>成立の条件そのもの（店舗一致・在籍中）を固定するのは {@link NominatableCastLookupTest} で、ここは空か否かの翻訳だけを見る。
   */
  private static CastEnrollment nominatable(String castId) {
    CastEnrollment cast = CastEnrollment.builder().status(CastEnrollmentStatus.ENROLLED).build();
    cast.setId(castId);
    cast.setStoreId(STORE_ID);
    return cast;
  }

  @Test
  void createSavesOrderWithAssociations() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "c1", null));
    req.setCastId("g1");
    req.setReceptionistId(1L);

    Customer selected = Customer.builder().build();
    selected.setId("c1");
    when(customerRepository.findByIdAndStoreIdForUpdate("c1", STORE_ID))
        .thenReturn(Optional.of(selected));
    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(userRepository.findById(1L)).thenReturn(Optional.of(authorizedReceptionist()));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId()).isEqualTo("c1");
    assertThat(orderCaptor.getValue().getCastId()).isEqualTo("g1");
    assertThat(orderCaptor.getValue().getReceptionistId()).isEqualTo(1L);
    assertThat(orderCaptor.getValue().getStoreId()).isEqualTo(STORE_ID);
    assertThat(orderCaptor.getValue().getFeeLines())
        .isNotEmpty()
        .allSatisfy(line -> assertThat(line.getStoreId()).isEqualTo(STORE_ID));
    captureAudit("ORDER_CREATED");
    assertThat(beforeAudit.getValue()).isEmpty();
    assertThat(afterAudit.getValue())
        .containsEntry("status", "CONFIRMED")
        .containsEntry("customer_id", "c1")
        .containsEntry("cast_enrollment_id", "g1");
  }

  @Test
  void createRejectsACustomerThatCannotBeResolved() {
    // 不在の顧客も他店舗の顧客も、解決口が同じ 404 に落とす（存在の有無は漏れない）
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "missing", null));
    req.setCastId("g1");
    req.setReceptionistId(1L);

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(customerRepository.findByIdAndStoreIdForUpdate("missing", STORE_ID))
        .thenThrow(new NotFoundException("顧客が見つかりません"));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("顧客が見つかりません");
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void createRejectsACustomerMergedWhileItWaitedBeforeTakingTheSourceOrder() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "c1", null));
    req.setCastId("g1");
    req.setReplacementForOrderId("source");

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(customerRepository.findByIdAndStoreIdForUpdate("c1", STORE_ID))
        .thenReturn(Optional.of(Customer.builder().build()));
    when(customerRepository.isMerged(STORE_ID, "c1")).thenReturn(true);

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("顧客が見つかりません");
    verify(orderRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @Test
  void createKeepsTheReportedContactWhenNoPhoneIsGiven() {
    // 電話番号を録入しなければ照合も顧客の作成も起きない。名前だけの録入もこの経路を通るので、
    // 写しの条件は「照合が複数一致したか」ではなく「顧客が着いたか」で決める
    OrderCreateRequest req = phoneOrderRequest(null, "電話番号なしの来客");

    stubCreateHappyPath();

    service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId()).isNull();
    assertThat(orderCaptor.getValue().getContactName()).isEqualTo("電話番号なしの来客");
    assertThat(orderCaptor.getValue().getContactPhoneNumber()).isNull();
    verifyNoInteractions(customerRepository);
  }

  private OrderCreateRequest phoneOrderRequest(String phoneNumber, String customerName) {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setContactSnapshot(new ContactSnapshotRequest(customerName, phoneNumber, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);
    return req;
  }

  /** 顧客照合の後に続く検証（指名・受付担当）と応答の組み立てを通す stub。 */
  private void stubCreateHappyPath() {
    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(userRepository.findById(1L)).thenReturn(Optional.of(authorizedReceptionist()));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));
  }

  @Test
  void createRejectsNewCustomerWhenTheActorCannotManageCustomers() {
    // 受注の端点は受注管理権限だけで通るので、顧客の新規登録に要る権限はサービスへ渡された真偽値で見る
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(
            CustomerSelectionRequest.Mode.NEW,
            null,
            new CustomerSelectionRequest.NewCustomer("新規のお客様")));
    req.setCastId("g1");
    req.setReceptionistId(1L);
    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(userRepository.findById(1L)).thenReturn(Optional.of(authorizedReceptionist()));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, false))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("顧客管理権限");
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void createRejectsACastThatIsNotNominatable() {
    // 候補に出さないだけでは、キャスト ID を直接送る要求を防げない。店舗が起こす受注は常に新しい指名を
    // 立てるため据え置きの余地が無く、無条件に要求する
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("retired");
    req.setReceptionistId(1L);

    when(nominatableCast.findForUpdate(STORE_ID, "retired")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        // 対象は店舗スタッフなので、列挙を防ぐ 404 ではなく理由と対処の分かる 400 で返す
        .isInstanceOf(ServiceException.class)
        .isNotInstanceOf(NotFoundException.class)
        .hasMessageContaining("在籍中のキャスト");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void createRejectsReceptionistAuthorizedForDifferentStore() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    // 別店舗(store_id=2)専用スコープ: 現店舗(=1)を授権しない
    when(userRepository.findById(1L))
        .thenReturn(Optional.of(receptionist(UserType.STAFF, Set.of(2L))));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当者が見つかりません");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void createRejectsCastRoleReceptionist() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    // 全店舗授権でも CAST 本人種別は受付担当者になれない
    when(userRepository.findById(1L))
        .thenReturn(Optional.of(receptionist(UserType.CAST, Set.of())));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当者が見つかりません");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void createRejectsStaffWithoutOrderManagePermission() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    // 店舗を授権していても、ロールが ORDER_MANAGE を含まない STAFF（HQ 系ロールのみ等）は受付担当者になれない。
    User staffWithoutOrderManage =
        User.builder()
            .email("hq@kizuna.test")
            .password("pw")
            .displayName("HQ系スタッフ")
            .enabled(true)
            .userType(UserType.STAFF)
            .roleIds(Set.of(31L))
            .storeIds(Set.of(STORE_ID))
            .build();
    when(userRepository.findById(1L)).thenReturn(Optional.of(staffWithoutOrderManage));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当者が見つかりません");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void createRejectsStoppedReceptionist() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    // 停止(enabled=false)された STAFF はロール・店舗授権を保持したままだが、受付担当者にはなれない。
    User stopped = authorizedReceptionist();
    stopped.stop();
    when(userRepository.findById(1L)).thenReturn(Optional.of(stopped));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当者が見つかりません");
    verify(orderRepository, never()).save(any());
  }

  @ParameterizedTest
  @EnumSource(
      value = ReceptionRoute.class,
      names = {"MEMBER_WEB", "GUEST_WEB"})
  void createRejectsEveryWebApplicationReceptionRoute(ReceptionRoute route) {
    // Web 申請の経路は申請の確定だけが書く値。代理入力で経路記録を偽装させない
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);
    req.setReceptionRoute(route);

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("Web 申請");
    // 台帳を触るより先に撥ねる（拒否の健全さを巻き戻しに委ねない）
    verifyNoInteractions(customerRepository, customerReferenceResolver);
    verify(orderRepository, never()).save(any());
  }

  @Test
  void createAcceptsPhoneAsTheReceptionRoute() {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setReceptionistId(1L);
    req.setReceptionRoute(ReceptionRoute.PHONE);

    stubCreateHappyPath();

    service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true);

    verify(orderRepository).save(any(Order.class));
  }

  @Test
  void createAssignsTheActorAsReceptionistWhenTheSlotIsOmitted() {
    // 受付担当は既定で実行者本人。毎回自分を探して選ぶ手間を省く
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");

    User actor = authorizedReceptionist();
    actor.setId(ACTOR_ID);
    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(userRepository.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getReceptionistId()).isEqualTo(ACTOR_ID);
  }

  @Test
  void createRejectsAnOmittedReceptionistWhenTheActorIsNotEligible() {
    // 受付候補でない実行者（店舗を授権する HQ 管理者など）は黙って未設定にせず撥ねる。
    // 確定操作が未設定を許すのは会員の申請が既に成立しているからで、こちらは受注をこれから起こす
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");

    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(userRepository.findById(ACTOR_ID))
        .thenReturn(Optional.of(receptionist(UserType.STAFF, Set.of(2L))));

    assertThatThrownBy(() -> service.create(STORE_ID, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .isNotInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当を指定してください");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void updateModifiesAssociations() {
    Order existing =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .build();

    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(existing));
    when(nominatableCast.findForUpdate(STORE_ID, "g2")).thenReturn(Optional.of(nominatable("g2")));
    when(userRepository.findById(2L)).thenReturn(Optional.of(authorizedReceptionist()));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g2");
    req.setReceptionistId(2L);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(existing.getCastId()).isEqualTo("g2");
    assertThat(existing.getReceptionistId()).isEqualTo(2L);
  }

  @Test
  void updateRejectsTerminalOrders() {
    // 汎用更新は終端状態を全拒する。受注には変更履歴が無いので、ここを開けておくことは
    // 「誰が・いつ・何を」のどれも残さずに確定した記録を動かす裏口になる（ADR 0013）
    for (OrderStatus terminal : List.of(OrderStatus.COMPLETED, OrderStatus.CANCELLED)) {
      Order order =
          Order.builder()
              .status(OrderStatus.CONFIRMED)
              .course(OrderCourses.course("基本", 60, 0))
              .status(terminal)
              .pax(2)
              .build();
      when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));

      OrderUpdateRequest req = new OrderUpdateRequest();
      req.setPax(9);

      assertThatThrownBy(
              () ->
                  service.update(
                      STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
          .as("状態 %s の受注が編集を撥ねること", terminal)
          .isInstanceOf(ServiceException.class)
          .hasMessage(
              terminal == OrderStatus.CANCELLED ? "取消済みの受注は編集できません" : "終端の内容は専用訂正で変更してください");
      assertThat(order.getPax()).as("撥ねた要求が内容を書き換えないこと").isEqualTo(2);
    }
    verify(orderRepository, never()).save(any(Order.class));
    verifyNoInteractions(businessAudit);
  }

  @Test
  void updateAppliesPatchFields() {
    Order existing =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .build();

    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(existing));
    when(nominatableCast.findForUpdate(STORE_ID, "g2")).thenReturn(Optional.of(nominatable("g2")));
    when(userRepository.findById(2L)).thenReturn(Optional.of(authorizedReceptionist()));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g2");
    req.setReceptionistId(2L);
    req.setPax(3);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(existing.getPax()).isEqualTo(3);
    captureAudit("ORDER_UPDATED");
    assertThat(beforeAudit.getValue()).containsEntry("pax", "");
    assertThat(afterAudit.getValue()).containsEntry("pax", "3");
  }

  @Test
  void cancelRecordsTheReasonActorAndTime() {
    Order confirmed =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .build();
    User actor = authorizedReceptionist();
    actor.setId(ACTOR_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(confirmed));
    when(userRepository.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));

    service.cancel(STORE_ID, "o1", CURRENT_VERSION, "客都合。当日夕方に体調不良の連絡あり", ACTOR_ID);

    assertThat(confirmed.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(confirmed.getCancelledReason()).isEqualTo("客都合。当日夕方に体調不良の連絡あり");
    assertThat(confirmed.getCancelledBy()).isEqualTo(ACTOR_ID);
    assertThat(confirmed.getCancelledAt()).isNotNull();
    captureAudit("ORDER_CANCELLED");
    assertThat(beforeAudit.getValue()).containsEntry("status", "CONFIRMED");
    assertThat(afterAudit.getValue())
        .containsEntry("status", "CANCELLED")
        .containsEntry("redacted_fields_changed", "cancelled_reason");
    assertThat(afterAudit.getValue().toString()).doesNotContain(confirmed.getCancelledReason());
  }

  @Test
  void cancelRejectsAnOrderThatIsNotConfirmed() {
    for (OrderStatus status : List.of(OrderStatus.COMPLETED, OrderStatus.CANCELLED)) {
      Order order =
          Order.builder()
              .status(OrderStatus.CONFIRMED)
              .course(OrderCourses.course("基本", 60, 0))
              .status(status)
              .build();
      when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
      assertThatThrownBy(() -> service.cancel(STORE_ID, "o1", CURRENT_VERSION, "理由", ACTOR_ID))
          .as("状態 %s からの取消が拒否されること", status)
          .isInstanceOf(IllegalOrderStateTransitionException.class);
      assertThat(order.getStatus()).isEqualTo(status);
    }
    verify(orderRepository, never()).save(any(Order.class));
    verifyNoInteractions(businessAudit);
  }

  @Test
  void cancelWithAStaleVersionIsAPreconditionFailureEvenWhenAlreadyCancelled() {
    Order order =
        Order.builder()
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CANCELLED)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));

    assertThatThrownBy(() -> service.cancel(STORE_ID, "o1", CURRENT_VERSION - 1, "理由", ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    verify(orderRepository, never()).save(any(Order.class));
    verifyNoInteractions(businessAudit);
  }

  @Test
  void updateCorrectsTheContactOfAnUnlinkedOrder() {
    // 顧客の着いていない受注は録入された連絡先が唯一の名乗りなので、誤記はここでしか直せない
    Order existing =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .contactName("誤記の名前")
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(existing));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setContactSnapshot(new ContactSnapshotRequest("正しい名前", "09099998888", null, null));

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(existing.getContactName()).isEqualTo("正しい名前");
    assertThat(existing.getContactPhoneNumber()).isEqualTo("+819099998888");
  }

  @Test
  void updateLeavesALinkedOrderEditableWhenNoContactIsSent() {
    // 連絡先を送らない編集まで巻き添えで撥ねない（顧客が着いた受注の人数・備考は直せる必要がある）
    Order linked =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .customerId("c1")
            .pax(2)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(linked));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setPax(9);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(linked.getPax()).isEqualTo(9);
  }

  @Test
  void updateRejectsSwitchingToACastThatIsNotNominatable() {
    // 対象は店舗スタッフなので、列挙を防ぐ 404 ではなく理由と対処の分かる 400 で返す。
    // 成立しない理由（不在・他店舗・在籍停止）の判定は NominatableCastLookupTest が持つ
    Order existing =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(existing));
    when(nominatableCast.findForUpdate(STORE_ID, "none")).thenReturn(Optional.empty());
    when(userRepository.findById(2L)).thenReturn(Optional.of(authorizedReceptionist()));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("none");
    req.setReceptionistId(2L);

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .isNotInstanceOf(NotFoundException.class)
        .hasMessageContaining("在籍中のキャスト");
    // 撥ねる要求は集約を触る前に止める（拒否の健全さをトランザクションの巻き戻しだけに委ねない）
    assertThat(existing.getCastId()).isNull();
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void updateLeavesAnUnchangedNominationAlone() {
    // この経路は指名済みの受注に cast_id の再送を必須にしている。据え置きにまで在籍中を要求すると、
    // 指名者が在籍停止になった確定済みの受注が人数・備考の修正も完了への遷移もできなくなる
    Order confirmed =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .castId("g1")
            .receptionistId(3L)
            .pax(2)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(confirmed));
    stubWriteBackResponse();

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g1");
    req.setReceptionistId(3L);
    req.setPax(5);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(confirmed.getPax()).isEqualTo(5);
    assertThat(confirmed.getCastId()).isEqualTo("g1");
    verify(nominatableCast, never()).findForUpdate(any(), anyString());
  }

  private OrderCreateRequest createRequest(AcquisitionSource source, String mediumId) {
    OrderCreateRequest req = new OrderCreateRequest();
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    req.setCastId("g1");
    req.setAcquisitionSource(source);
    req.setMediumId(mediumId);
    return req;
  }

  @Test
  void createRecordsTheRouteAndTheSelectedMedium() {
    User actor = authorizedReceptionist();
    actor.setId(ACTOR_ID);
    when(nominatableCast.findForUpdate(STORE_ID, "g1")).thenReturn(Optional.of(nominatable("g1")));
    when(userRepository.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));

    service.create(
        STORE_ID, mapper.toCommand(createRequest(AcquisitionSource.MEDIA, "m1")), ACTOR_ID, true);

    verify(mediumLookup).requireSelectable(STORE_ID, "m1", null);
    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getAcquisition())
        .isEqualTo(new OrderAcquisition(AcquisitionSource.MEDIA, "m1"));
  }

  @Test
  void createRejectsAMediumOutsideTheMediaRouteBeforeLookingItUp() {
    assertThatThrownBy(
            () ->
                service.create(
                    STORE_ID,
                    mapper.toCommand(createRequest(AcquisitionSource.REPEAT, "m1")),
                    ACTOR_ID,
                    true))
        .isInstanceOf(ServiceException.class)
        .hasMessage("媒体は知った経路が媒体のときだけ指定できます");
    verifyNoInteractions(mediumLookup);
    verify(orderRepository, never()).save(any());
  }

  @Test
  void createRejectsAnUnselectableMediumBeforeAnythingIsWritten() {
    when(mediumLookup.requireSelectable(STORE_ID, "m1", null))
        .thenThrow(new ConflictException("停止中の媒体は選択できません"));
    assertThatThrownBy(
            () ->
                service.create(
                    STORE_ID,
                    mapper.toCommand(createRequest(AcquisitionSource.MEDIA, "m1")),
                    ACTOR_ID,
                    true))
        .isInstanceOf(ConflictException.class)
        .hasMessage("停止中の媒体は選択できません");
    verify(orderRepository, never()).save(any());
  }

  private Order orderWithMedium() {
    return Order.builder()
        .status(OrderStatus.CONFIRMED)
        .course(OrderCourses.course("基本", 60, 0))
        .acquisitionSource(AcquisitionSource.MEDIA)
        .mediumId("m1")
        .pax(2)
        .build();
  }

  @Test
  void updateWithoutARouteKeepsTheRouteAndMediumWithoutLookingThemUp() {
    var order = orderWithMedium();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubWriteBackResponse();
    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setPax(5);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(order.getAcquisition())
        .isEqualTo(new OrderAcquisition(AcquisitionSource.MEDIA, "m1"));
    verifyNoInteractions(mediumLookup);
  }

  @Test
  void updateTellsTheLookupTheCurrentMediumSoAStoppedOneCanBeKeptAndOtherRoutesClearIt() {
    var order = orderWithMedium();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubWriteBackResponse();
    OrderUpdateRequest keep = new OrderUpdateRequest();
    keep.setAcquisitionSource(AcquisitionSource.MEDIA);
    keep.setMediumId("m1");

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(keep), ACTOR_ID, true);
    verify(mediumLookup).requireSelectable(STORE_ID, "m1", "m1");

    OrderUpdateRequest referral = new OrderUpdateRequest();
    referral.setAcquisitionSource(AcquisitionSource.REFERRAL);
    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(referral), ACTOR_ID, true);
    assertThat(order.getAcquisition())
        .isEqualTo(new OrderAcquisition(AcquisitionSource.REFERRAL, null));
  }

  @Test
  void updateRejectsAMediumSentWithoutARoute() {
    var order = orderWithMedium();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setMediumId("m2");

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessage("媒体は知った経路が媒体のときだけ指定できます");
    assertThat(order.getMediumId()).isEqualTo("m1");
  }

  @Test
  void updateLeavesAnUnchangedReceptionistAlone() {
    // 指名と同じ理由。この経路は受付担当の付いた受注に receptionist_id の再送を必須にしているため、
    // 据え置きにまで適格を要求すると、担当者が退職・権限剥奪・他店異動になった受注が人数・備考の
    // 修正もできなくなる。据え置かれた受付担当は割り当てた時点で検証済みで、FK も掛かっている
    Order confirmed =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .receptionistId(3L)
            .pax(2)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(confirmed));
    stubWriteBackResponse();

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setReceptionistId(3L);
    req.setPax(5);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(confirmed.getPax()).isEqualTo(5);
    assertThat(confirmed.getReceptionistId()).isEqualTo(3L);
    // 適格の問い合わせそのものへ行かないこと。「適格な利用者を返す」で緑にすると、
    // 適格でなくなった担当者で撥ねる退行を見逃す
    verify(userRepository, never()).findById(anyLong());
  }

  @Test
  void updateRejectsReceptionistAuthorizedForDifferentStore() {
    Order existing =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(existing));
    // 別店舗(store_id=2)専用スコープ: 現店舗(=1)を授権しない
    when(userRepository.findById(2L))
        .thenReturn(Optional.of(receptionist(UserType.STAFF, Set.of(2L))));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g2");
    req.setReceptionistId(2L);

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当者が見つかりません");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void updateRejectsCastRoleReceptionist() {
    Order existing =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(existing));
    // 全店舗授権でも CAST 本人種別は受付担当者になれない
    when(userRepository.findById(2L))
        .thenReturn(Optional.of(receptionist(UserType.CAST, Set.of())));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g2");
    req.setReceptionistId(2L);

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("受付担当者が見つかりません");
    verify(orderRepository, never()).save(any());
  }

  @Test
  void updateEditsConfirmedNominationFreeOrderWithoutSettingCast() {
    // 指名を外したまま確定した受注は、キャストを作り出さずに人数・備考を直せなければならない
    Order confirmed =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .receptionRoute(ReceptionRoute.MEMBER_WEB)
            .requesterMemberCode("123456789012")
            .receptionistId(3L)
            .pax(2)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(confirmed));
    stubWriteBackResponse();

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setReceptionistId(3L);
    req.setPax(5);
    req.setRemarks("人数を直した");

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(confirmed.getPax()).isEqualTo(5);
    assertThat(confirmed.getRemarks()).isEqualTo("人数を直した");
    assertThat(confirmed.getCastId()).as("指名なしのままであること").isNull();
    verify(nominatableCast, never()).findForUpdate(any(), anyString());
  }

  @Test
  void updateEditsOrderWhoseReceptionistWasNeverAssigned() {
    // 確定した実行者が受付候補の条件を満たさなければ受付担当は未設定のまま残る。その行も編集できなければならない
    Order confirmed =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .receptionRoute(ReceptionRoute.MEMBER_WEB)
            .requesterMemberCode("123456789012")
            .pax(2)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(confirmed));
    stubWriteBackResponse();

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setPax(4);

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(confirmed.getPax()).isEqualTo(4);
    assertThat(confirmed.getReceptionistId()).as("未設定のままであること").isNull();
    verify(userRepository, never()).findById(any());
  }

  @Test
  void updateClearsTheBreakdownWhenTheRequestCarriesAnEmptyFeeLineList() {
    // 空配列は「内訳を空にする」で、省略（null）だけが「変更しない」。取り違えると内訳を消す口が消える。
    // 指名・受付担当を添えるのは、既に付いている受注では省略が「外す」と区別できず撥ねられるため
    // （汎用更新の契約）— 内訳だけを送る要求はこの守衛に先に捕まる。
    Order storeOrder =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .castId("g1")
            .receptionistId(1L)
            .build();
    storeOrder.replaceStoreFeeLines(
        List.of(new OrderFeeLineDraft(OrderFeeLineKind.CREDIT_SURCHARGE, "オプション A", 2000)));
    assertThat(storeOrder.getTotalFee()).as("前提: 内訳と合計が入っていること").isEqualTo(2000);

    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(storeOrder));
    stubWriteBackResponse();

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g1");
    req.setReceptionistId(1L);
    req.setFeeLines(List.of());

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    assertThat(storeOrder.editableFeeLines()).isEmpty();
    assertThat(storeOrder.getTotalFee()).as("内訳が空なら合計も 0 であること").isZero();
  }

  @Test
  void updateRejectsRemovingAnExistingNomination() {
    // 店舗が起こした受注は必ず指名を持つ。省略で外せると、汎用更新が指名解除の裏口になる
    Order storeOrder =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .castId("g1")
            .pax(2)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(storeOrder));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setPax(9);

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("指名を外すことはできません");
    // 撥ねる要求は集約を触る前に止める（拒否の健全さをトランザクションの巻き戻しだけに委ねない）
    assertThat(storeOrder.getPax()).isEqualTo(2);
    assertThat(storeOrder.getCastId()).isEqualTo("g1");
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void updateRejectsRemovingAnExistingReceptionist() {
    Order storeOrder =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .castId("g1")
            .receptionistId(3L)
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(storeOrder));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g1");
    req.setPax(9);

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("受付担当を外すことはできません");
    assertThat(storeOrder.getReceptionistId()).isEqualTo(3L);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void updateTreatsABlankCastIdAsAnOmittedNomination() {
    // 編集画面の未選択がそのまま空文字で乗ってくる。存在しないキャストとして 404 を返すより、
    // 指名なしの要求として同じ判定（外せない）に載せる方が呼び手にとって意味が通る
    Order storeOrder =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .castId("g1")
            .build();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(storeOrder));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("");
    req.setPax(9);

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("指名を外すことはできません");
    verify(nominatableCast, never()).findForUpdate(any(), anyString());
  }

  /** 確定・謝絶の判定に使う「現在の営業日」。申請の希望日はこの日を基準に失効を導出する。 */
  private static final LocalDate CURRENT_BUSINESS_DATE = LocalDate.of(2026, 8, 10);

  /** 確定・謝絶の対象となる未処理の予約申請（希望日は当日 = 失効していない）。 */
  private static OrderApplication.OrderApplicationBuilder pendingApplication() {
    return OrderApplication.builder()
        .status(OrderApplicationStatus.PENDING)
        .businessDate(CURRENT_BUSINESS_DATE)
        .requesterMemberCode("123456789012");
  }

  private static OrderApplicationConfirmationRequest confirmation() {
    OrderApplicationConfirmationRequest request = new OrderApplicationConfirmationRequest();
    request.setBusinessDate(CURRENT_BUSINESS_DATE);
    request.setPax(2);

    return request;
  }

  private void stubBusinessDate() {
    when(businessDateService.currentBusinessDate()).thenReturn(CURRENT_BUSINESS_DATE);
  }

  /** 生成される受注の保存を成功させ、ID 採番の代わりに固定 id を与える。 */
  private void stubOrderCreation() {
    when(orderRepository.save(any(Order.class)))
        .thenAnswer(
            i -> {
              Order order = i.getArgument(0);
              order.setId("order-1");
              return order;
            });
    when(orderApplicationRepository.save(any(OrderApplication.class)))
        .thenAnswer(i -> i.getArgument(0));
    when(orderRepository.findViewById(STORE_ID, "order-1"))
        .thenReturn(Optional.of(mock(OrderView.class)));
  }

  private void stubConfirmActor() {
    User actor = authorizedReceptionist();
    actor.setId(ACTOR_ID);
    when(userRepository.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
  }

  @Test
  void confirmCreatesAConfirmedOrderAndWritesItBackToTheApplication() {
    OrderApplication application =
        pendingApplication()
            .requesterMemberId(100L)
            .requesterDeclaredName("名乗り太郎")
            .castId("cast-希望")
            .remarks("窓際の席を希望")
            .build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    when(customerMemberLinkRepository.findByStoreIdAndMemberIdAndStatus(
            STORE_ID, 100L, LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    stubConfirmActor();
    Customer provisioned = Customer.builder().name("名乗り太郎").build();
    provisioned.setId("cust-new");
    when(customerRepository.save(any(Customer.class))).thenReturn(provisioned);
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    Order created = orderCaptor.getValue();
    assertThat(created.getStatus()).as("受注は出生即 CONFIRMED であること").isEqualTo(OrderStatus.CONFIRMED);
    assertThat(created.getStoreId()).isEqualTo(STORE_ID);
    assertThat(created.getFeeLines())
        .isNotEmpty()
        .allSatisfy(line -> assertThat(line.getStoreId()).isEqualTo(STORE_ID));
    assertThat(created.getReceptionRoute())
        .as("会員ポータル由来の申請の確定は MEMBER_WEB を名乗ること")
        .isEqualTo(ReceptionRoute.MEMBER_WEB);
    assertThat(created.getRequesterMemberId()).isEqualTo(100L);
    assertThat(created.getRequesterMemberCode()).isEqualTo("123456789012");
    assertThat(created.getRequesterDeclaredName()).isEqualTo("名乗り太郎");
    assertThat(created.getBusinessDate()).as("受注の内容は確定内容から取ること").isEqualTo(CURRENT_BUSINESS_DATE);
    assertThat(created.getPax()).isEqualTo(2);
    // 確定は受注の出生なので、コースの快照はこの経路でも写らなければならない
    assertThat(created.getCourse().name()).isEqualTo("基本");
    assertThat(created.getCourse().durationMinutes()).isEqualTo(60);
    assertThat(created.getCastId()).as("確定内容が指名を持たなければ受注も指名なしであること").isNull();

    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.CONFIRMED);
    assertThat(application.getOrderId()).as("申請行へ生成した受注の id が回写されること").isEqualTo("order-1");
    assertThat(application.getProcessedBy()).isEqualTo(ACTOR_ID);
    assertThat(application.getCastId()).as("申請原文は確定で書き換わらないこと").isEqualTo("cast-希望");
    assertThat(application.getRemarks()).isEqualTo("窓際の席を希望");
    captureAudit("ORDER_CREATED");
    assertThat(beforeAudit.getValue()).isEmpty();
    assertThat(afterAudit.getValue()).containsEntry("requester_member_id", "100");
    captureAudit("ORDER_APPLICATION_CONFIRMED");
    assertThat(beforeAudit.getValue())
        .containsEntry("status", "PENDING")
        .containsEntry("order_id", "");
    assertThat(afterAudit.getValue())
        .containsEntry("status", "CONFIRMED")
        .containsEntry("order_id", "order-1");
    assertThat(afterAudit.getValue().toString()).doesNotContain("名乗り太郎", "窓際の席を希望");
  }

  @Test
  void confirmRecordsGuestWebForAnApplicationWithoutAMemberCode() {
    // 受付経路は入口を写す。会員コードのスナップショットを持たない申請が公開店面のゲスト申請である
    OrderApplication application =
        OrderApplication.builder()
            .status(OrderApplicationStatus.PENDING)
            .businessDate(CURRENT_BUSINESS_DATE)
            .contactName("ゲスト花子")
            .contactPhoneNumber("09012345678")
            .build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    stubConfirmActor();
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(guestConfirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getReceptionRoute()).isEqualTo(ReceptionRoute.GUEST_WEB);
  }

  @Test
  void confirmRecordsMemberWebEvenAfterTheMemberRowWasDeleted() {
    // 会員行の削除で requesterMemberId は欠落するが、会員コードは残る。入口の記録がゲストへ倒れてはならない
    OrderApplication application = pendingApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    stubConfirmActor();
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getReceptionRoute()).isEqualTo(ReceptionRoute.MEMBER_WEB);
  }

  private OrderApplicationConfirmationRequest guestConfirmation() {
    var request = confirmation();
    request.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.NONE, null, null));
    return request;
  }

  private static OrderApplication.OrderApplicationBuilder pendingGuestApplication() {
    return OrderApplication.builder()
        .status(OrderApplicationStatus.PENDING)
        .businessDate(CURRENT_BUSINESS_DATE)
        .contactName("ゲスト花子")
        .contactPhoneNumber("09012345678");
  }

  @Test
  void confirmLinksTheExistingCustomerNamedByTheStaff() {
    OrderApplication application = pendingGuestApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    Customer selected = Customer.builder().build();
    selected.setId("cust-既存");
    when(customerRepository.findByIdAndStoreIdForUpdate("cust-既存", STORE_ID))
        .thenReturn(Optional.of(selected));
    stubConfirmActor();
    stubOrderCreation();

    OrderApplicationConfirmationRequest request = guestConfirmation();
    request.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "cust-既存", null));
    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(request), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId()).isEqualTo("cust-既存");
  }

  @Test
  void confirmKeepsTheGuestContactOnTheOrderWhenNoCustomerIsChosen() {
    // 顧客を選ばない確定も正規（無帰属受注）。写さないと折返し先がどこにも残らない
    OrderApplication application = pendingGuestApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    stubConfirmActor();
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(guestConfirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    Order created = orderCaptor.getValue();
    assertThat(created.getCustomerId()).isNull();
    assertThat(created.getContactName()).isEqualTo("ゲスト花子");
    assertThat(created.getContactPhoneNumber()).isEqualTo("+819012345678");
    verify(customerRepository, never()).save(any(Customer.class));
  }

  @Test
  void confirmRejectsAStaffChosenCustomerOnAMemberApplication() {
    // 会員の顧客は「今の関連」だけが決める一本道。店員が別の行を選べると完了時のポイントが別会員へ積まれる
    OrderApplication application = pendingApplication().requesterMemberId(100L).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));

    OrderApplicationConfirmationRequest request = confirmation();
    request.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "cust-別人", null));

    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(request), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("会員の申請では顧客を選べません");
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void confirmAssignsActorAsReceptionistWhenSlotIsEmpty() {
    OrderApplication application = pendingApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    stubConfirmActor();
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getReceptionistId()).isEqualTo(ACTOR_ID);
  }

  @Test
  void confirmLeavesReceptionistEmptyWhenActorIsNotEligible() {
    OrderApplication application = pendingApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    User otherStoreActor = receptionist(UserType.STAFF, Set.of(2L));
    otherStoreActor.setId(ACTOR_ID);
    when(userRepository.findById(ACTOR_ID)).thenReturn(Optional.of(otherStoreActor));
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getReceptionistId()).as("適格でない実行者は受付担当に据えないこと").isNull();
    assertThat(application.getProcessedBy()).as("受付担当に据えなくても実行者としては残ること").isEqualTo(ACTOR_ID);
  }

  @Test
  void confirmRejectsAnExplicitReceptionistAuthorizedForADifferentStore() {
    // 確定内容の受付担当も作成・更新と同一の適格条件で検証する。素通しすると確定操作が
    // 受付担当の適格条件を迂回する入口になる
    OrderApplication application = pendingApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    User otherStoreReceptionist = receptionist(UserType.STAFF, Set.of(2L));
    when(userRepository.findById(9L)).thenReturn(Optional.of(otherStoreReceptionist));

    OrderApplicationConfirmationRequest request = confirmation();
    request.setReceptionistId(9L);

    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(request), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class);
    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void confirmLinksCustomerThroughTheCurrentLink() {
    // 会員の顧客参照は確定の時点の「今の関連」で決める。申請は顧客を持たないので、ここが唯一の着地点
    OrderApplication application = pendingApplication().requesterMemberId(100L).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    CustomerMemberLink link =
        CustomerMemberLink.builder()
            .customerId("cust-1")
            .memberId(100L)
            .memberCode("123456789012")
            .reason(LinkReason.MEMBER_CODE)
            .linkedBy(3L)
            .linkedAt(OffsetDateTime.now())
            .build();
    when(customerMemberLinkRepository.findByStoreIdAndMemberIdAndStatus(
            STORE_ID, 100L, LinkStatus.ACTIVE))
        .thenReturn(Optional.of(link));
    // 関連の照会は行を押さえないため、着ける前に共有の解決口を通る
    when(customerReferenceResolver.resolveForWrite(STORE_ID, "cust-1")).thenReturn("cust-1");
    stubConfirmActor();
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId()).isEqualTo("cust-1");
    verify(customerRepository, never()).save(any(Customer.class));
    verify(customerMemberLinkRepository, never()).saveAndFlush(any(CustomerMemberLink.class));
  }

  @Test
  void confirmProvisionsALedgerRowAndLinkWhenTheStoreHasNone() {
    // 会員コードを読ませずに申請だけで来店する経路。ここで整備しないと、完了時の会員解決
    // （顧客 → 有効な関連 → 会員）が空振りしてポイントが記帳されない。
    OrderApplication application =
        pendingApplication().requesterMemberId(100L).requesterDeclaredName("名乗り太郎").build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    when(customerMemberLinkRepository.findByStoreIdAndMemberIdAndStatus(
            STORE_ID, 100L, LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    stubConfirmActor();
    Customer provisioned = Customer.builder().name("名乗り太郎").build();
    provisioned.setId("cust-new");
    when(customerRepository.save(any(Customer.class))).thenReturn(provisioned);
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(customerRepository).save(customerCaptor.capture());
    Customer created = customerCaptor.getValue();
    assertThat(created.getName()).as("台帳行の氏名は本人が名乗った名前であること").isEqualTo("名乗り太郎");

    verify(customerMemberLinkRepository).saveAndFlush(linkCaptor.capture());
    CustomerMemberLink link = linkCaptor.getValue();
    assertThat(link.getCustomerId()).isEqualTo("cust-new");
    assertThat(link.getMemberId()).isEqualTo(100L);
    assertThat(link.getMemberCode()).as("関連の会員コードは申請時のスナップショットを写すこと").isEqualTo("123456789012");
    assertThat(link.getReason()).isEqualTo(LinkReason.MEMBER_REQUEST);
    assertThat(link.getLinkedBy()).as("確定した実行者が関連の実行者になること").isEqualTo(ACTOR_ID);

    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId()).as("受注が整備された顧客に着くこと").isEqualTo("cust-new");
    // 起こしたばかりの行は他の経路の書き換えに晒されていないので、解決を経ずに着ける
    verifyNoInteractions(customerReferenceResolver);
  }

  @Test
  void confirmStillProvisionsWhenTheApplicationCarriesNoDeclaredName() {
    // 名乗る名前を持たない申請でも整備は止めない。氏名の空欄は店舗が台帳で直せるが、
    // 整備を諦めた受注は完了してもポイントが記帳されず、会員に取り戻す経路が無い。
    OrderApplication application = pendingApplication().requesterMemberId(100L).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    when(customerMemberLinkRepository.findByStoreIdAndMemberIdAndStatus(
            STORE_ID, 100L, LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    stubConfirmActor();
    Customer provisioned = Customer.builder().build();
    provisioned.setId("cust-new");
    when(customerRepository.save(any(Customer.class))).thenReturn(provisioned);
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    verify(customerRepository).save(customerCaptor.capture());
    assertThat(customerCaptor.getValue().getName()).as("名乗りが無ければ氏名は空のままであること").isNull();
    verify(customerMemberLinkRepository).saveAndFlush(linkCaptor.capture());
    assertThat(linkCaptor.getValue().getReason()).isEqualTo(LinkReason.MEMBER_REQUEST);
    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId())
        .as("記帳先が決まるよう受注は顧客に着くこと")
        .isEqualTo("cust-new");
  }

  @Test
  void confirmProvisionsNothingForAnApplicationWithoutARequester() {
    // 会員行が消えて申請者の会員 ID が欠落した申請は、関連の会員参照を作れない。整備を諦めて
    // 顧客未設定のまま確定させる（無帰属受注は正規の状態）。
    OrderApplication application = pendingApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    stubConfirmActor();
    stubOrderCreation();

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(confirmation()), ACTOR_ID, true);

    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.CONFIRMED);
    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCustomerId()).isNull();
    verify(customerRepository, never()).save(any(Customer.class));
    verify(customerMemberLinkRepository, never()).saveAndFlush(any(CustomerMemberLink.class));
  }

  @Test
  void confirmRejectsWhenNominatedCastIsNoLongerActive() {
    // 申請から確定までの間に在籍停止になった指名は、そのまま確定させない
    OrderApplication application = pendingApplication().castId("cast-1").build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    when(nominatableCast.findForUpdate(STORE_ID, "cast-1")).thenReturn(Optional.empty());

    OrderApplicationConfirmationRequest request = confirmation();
    request.setCastId("cast-1");

    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(request), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("在籍中でない");
    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void confirmRejectsWhenNominatedCastLostTheConfirmedShift() {
    // 確定シフトが取り消し・未確定化された指名も、そのまま確定させない
    OrderApplication application = pendingApplication().castId("cast-1").build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    when(nominatableCast.findForUpdate(STORE_ID, "cast-1"))
        .thenReturn(Optional.of(nominatable("cast-1")));
    when(confirmedShiftLookupService.hasConfirmedShift(STORE_ID, "cast-1", CURRENT_BUSINESS_DATE))
        .thenReturn(false);

    OrderApplicationConfirmationRequest request = confirmation();
    request.setCastId("cast-1");

    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(request), ACTOR_ID, true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("確定シフトが無い");
    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void confirmAssignsTheCastWhenNominationStillHolds() {
    OrderApplication application = pendingApplication().castId("cast-1").build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));
    when(nominatableCast.findForUpdate(STORE_ID, "cast-1"))
        .thenReturn(Optional.of(nominatable("cast-1")));
    when(confirmedShiftLookupService.hasConfirmedShift(STORE_ID, "cast-1", CURRENT_BUSINESS_DATE))
        .thenReturn(true);
    stubConfirmActor();
    stubOrderCreation();

    OrderApplicationConfirmationRequest request = confirmation();
    request.setCastId("cast-1");

    service.confirmApplication(
        STORE_ID, "a1", CURRENT_VERSION, mapper.toCommand(request), ACTOR_ID, true);

    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.CONFIRMED);
    verify(orderRepository).save(orderCaptor.capture());
    assertThat(orderCaptor.getValue().getCastId()).isEqualTo("cast-1");
  }

  @Test
  void confirmRejectsAnExpiredApplication() {
    // 希望日を過ぎた申請は失効。バッチで終端へ送らない代わりに、操作の入口で撥ねる
    OrderApplication application =
        pendingApplication().businessDate(CURRENT_BUSINESS_DATE.minusDays(1)).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));

    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID,
                    "a1",
                    CURRENT_VERSION,
                    mapper.toCommand(confirmation()),
                    ACTOR_ID,
                    true))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("失効");
    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void confirmRejectsAnAlreadyProcessedApplication() {
    OrderApplication application =
        pendingApplication().status(OrderApplicationStatus.WITHDRAWN).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(application));

    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID,
                    "a1",
                    CURRENT_VERSION,
                    mapper.toCommand(confirmation()),
                    ACTOR_ID,
                    true))
        .isInstanceOf(ServiceException.class);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void confirmThrowsWhenApplicationMissing() {
    when(orderApplicationRepository.findByIdAndStoreId("nope", STORE_ID))
        .thenReturn(Optional.empty());
    assertThatThrownBy(
            () ->
                service.confirmApplication(
                    STORE_ID,
                    "nope",
                    CURRENT_VERSION,
                    mapper.toCommand(confirmation()),
                    ACTOR_ID,
                    true))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  void declineRecordsTheReasonActorAndTime() {
    OrderApplication application = pendingApplication().build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(loaded(application)));
    stubConfirmActor();
    when(orderApplicationRepository.save(any(OrderApplication.class)))
        .thenAnswer(i -> i.getArgument(0));

    service.declineApplication(STORE_ID, "a1", CURRENT_VERSION, "満席のためお受けできません", ACTOR_ID);

    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.DECLINED);
    assertThat(application.getDeclinedReason()).isEqualTo("満席のためお受けできません");
    assertThat(application.getProcessedBy()).isEqualTo(ACTOR_ID);
    assertThat(application.getProcessedAt()).isNotNull();
    captureAudit("ORDER_APPLICATION_DECLINED");
    assertThat(beforeAudit.getValue()).containsEntry("status", "PENDING");
    assertThat(afterAudit.getValue())
        .containsEntry("status", "DECLINED")
        .containsEntry("processed_by", String.valueOf(ACTOR_ID));
    assertThat(afterAudit.getValue().toString()).doesNotContain(application.getDeclinedReason());
  }

  @Test
  void declineProvisionsNothing() {
    // 整備は確定の効果であって申請の効果ではない。謝絶で台帳に行が生えると、来なかった客が
    // 店舗の台帳に会員として積み上がる。
    OrderApplication application =
        pendingApplication().requesterMemberId(100L).requesterDeclaredName("名乗り太郎").build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(loaded(application)));
    stubConfirmActor();
    when(orderApplicationRepository.save(any(OrderApplication.class)))
        .thenAnswer(i -> i.getArgument(0));

    service.declineApplication(STORE_ID, "a1", CURRENT_VERSION, "満席", ACTOR_ID);

    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.DECLINED);
    verify(customerRepository, never()).save(any(Customer.class));
    verify(customerMemberLinkRepository, never()).saveAndFlush(any(CustomerMemberLink.class));
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void applicationWritesWithAStaleVersionAreAPreconditionFailureBeforeTheStatusIsJudged() {
    // 処理済み・失効のどちらでも、版のずれを状態の判定より先に返す
    var stale = CURRENT_VERSION - 1;
    for (OrderApplication application :
        List.of(
            pendingApplication().status(OrderApplicationStatus.CONFIRMED).build(),
            pendingApplication().businessDate(CURRENT_BUSINESS_DATE.minusDays(1)).build())) {
      application.setStoreId(STORE_ID);
      lenient().when(businessDateService.currentBusinessDate()).thenReturn(CURRENT_BUSINESS_DATE);
      when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
          .thenReturn(Optional.of(loaded(application)));
      var command = mapper.toCommand(confirmation());

      assertThatThrownBy(
              () -> service.confirmApplication(STORE_ID, "a1", stale, command, ACTOR_ID, true))
          .isInstanceOf(PreconditionFailedException.class);
      assertThatThrownBy(
              () -> service.previewConfirmation(STORE_ID, "a1", stale, command, ACTOR_ID, true))
          .isInstanceOf(PreconditionFailedException.class);
      assertThatThrownBy(() -> service.declineApplication(STORE_ID, "a1", stale, "理由", ACTOR_ID))
          .isInstanceOf(PreconditionFailedException.class);
    }
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void declineRejectsAnAlreadyProcessedApplication() {
    OrderApplication application =
        pendingApplication().status(OrderApplicationStatus.CONFIRMED).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(loaded(application)));
    stubConfirmActor();

    assertThatThrownBy(
            () -> service.declineApplication(STORE_ID, "a1", CURRENT_VERSION, "理由", ACTOR_ID))
        .isInstanceOf(ServiceException.class);
    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.CONFIRMED);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  @Test
  void declineRejectsAnExpiredApplication() {
    OrderApplication application =
        pendingApplication().businessDate(CURRENT_BUSINESS_DATE.minusDays(1)).build();
    application.setStoreId(STORE_ID);
    stubBusinessDate();
    when(orderApplicationRepository.findByIdAndStoreId("a1", STORE_ID))
        .thenReturn(Optional.of(loaded(application)));
    stubConfirmActor();

    assertThatThrownBy(
            () -> service.declineApplication(STORE_ID, "a1", CURRENT_VERSION, "理由", ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("失効");
    assertThat(application.getStatus()).isEqualTo(OrderApplicationStatus.PENDING);
    verify(orderApplicationRepository, never()).save(any(OrderApplication.class));
  }

  private static final long MEMBER_ID = 100L;

  /** 完了の対象になる受注が現に持つ版。要求はこれと同じ値を載せて初めて通る。 */
  private static final long CURRENT_VERSION = 4L;

  /** 完了の対象になる確定済みの受注（顧客つき）。 */
  private static Order confirmedOrderWithCustomer() {
    Order order =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .customerId("cust-1")
            .castId("cast-1")
            .build();
    order.setStoreId(STORE_ID);
    return atCurrentVersion(order);
  }

  /**
   * 受注に現物らしい版を持たせる。版は JPA が管理し設定子を持たないので反射で写す。
   *
   * <p>null のままにすると完了の門の照合が null 同士の一致で素通りし、門が居ないことに気付けない。
   */
  private static Order atCurrentVersion(Order order) {
    ReflectionTestUtils.setField(order, "version", CURRENT_VERSION);
    return order;
  }

  /** 顧客に張られた有効な会員紐づけ。 */
  private static CustomerMemberLink activeLink(Long memberId) {
    return CustomerMemberLink.builder()
        .customerId("cust-1")
        .memberId(memberId)
        .memberCode("123456789012")
        .reason(LinkReason.MEMBER_CODE)
        .linkedBy(3L)
        .linkedAt(OffsetDateTime.now())
        .build();
  }

  private void stubLink(CustomerMemberLink link) {
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.of(link));
  }

  private void stubActiveLink(Long memberId) {
    stubLink(activeLink(memberId));
  }

  private void stubActor() {
    User actor = authorizedReceptionist();
    actor.setId(ACTOR_ID);
    when(userRepository.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
  }

  /** 会計の内訳。合計が {@code totalFee} になる加算 1 行だけを持つ（内訳の形そのものは集約の試験が受け持つ）。 */
  private static OrderCompletionCommand completion(Integer totalFee, Integer usePoints) {
    return new OrderCompletionCommand(
        List.of(manualLine(OrderFeeLineKind.CREDIT_SURCHARGE, "会計", totalFee)), usePoints, null);
  }

  private static OrderFeeLineInput manualLine(OrderFeeLineKind kind, String name, Integer amount) {
    return new OrderFeeLineInput(null, kind, name, amount, null, null, null, null);
  }

  /** 会計で利用したポイント。列は退場し、ポイント利用の明細行の総和を正値へ翻したものが正本になった。 */
  private static int usedPointsOf(Order order) {
    return order.getFeeLines().stream()
        .filter(line -> line.getKind() == OrderFeeLineKind.POINT_REDEMPTION)
        .mapToInt(line -> -line.getAmount())
        .sum();
  }

  @Test
  void completePassesTheAccountingAndUsesTheMaterializedGrant() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    when(materializer.materialize(
            eq(MEMBER_ID),
            eq("123456789012"),
            eq("o1"),
            eq(STORE_ID),
            any(),
            any(),
            eq(ACTOR_ID),
            any()))
        .thenReturn(new AttributionMaterializer.Result(120, 500, null, false));
    stubQuote(new PointQuote(100000L, 100, 120, null));
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID);

    verifyCompletionMaterialized(12000, 300);
    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    // 付与の基準は利用の行が入る前の総和で、合計は利用のぶん下がる（客が現金で払う額）
    assertThat(order.getTotalFee()).isEqualTo(11700);
    assertThat(usedPointsOf(order)).isEqualTo(300);
    // 実際に付与された数を受注へ書く。要求された金額から再計算すると、設定変更で台帳とずれる
    assertThat(order.getAutoGrantPoints()).isEqualTo(120);
    captureAudit("ORDER_COMPLETED");
    assertThat(beforeAudit.getValue()).containsEntry("status", "CONFIRMED");
    assertThat(afterAudit.getValue())
        .containsEntry("status", "COMPLETED")
        .containsEntry("total_fee", "11700")
        .containsEntry("auto_grant_points", "120");
    assertThat(afterAudit.getValue().get("fee_lines"))
        .contains("kind=POINT_REDEMPTION,amount=-300");
  }

  @Test
  void completeWithoutPointUsagePassesZeroUsage() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    when(materializer.materialize(
            eq(MEMBER_ID),
            eq("123456789012"),
            eq("o1"),
            eq(STORE_ID),
            any(),
            any(),
            eq(ACTOR_ID),
            any()))
        .thenReturn(new AttributionMaterializer.Result(120, 500, null, false));
    stubQuote(new PointQuote(100000L, 100, 120, null));
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    verifyCompletionMaterialized(12000, 0);
    assertThat(usedPointsOf(order)).isZero();
  }

  @Test
  void completeForAWithdrawnMemberWithAnActiveLinkCompletesWithZeroGrant() {
    // 退会済みでも ACTIVE 関連が残る会員。試算の付与予定 0 と物化の結果 0 が一致するので 409 にならない
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    when(materializer.materialize(
            eq(MEMBER_ID),
            eq("123456789012"),
            eq("o1"),
            eq(STORE_ID),
            any(),
            any(),
            eq(ACTOR_ID),
            any()))
        .thenReturn(new AttributionMaterializer.Result(0, 0, null, false));
    stubQuote(new PointQuote(0L, 100, 0, null));
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    assertThat(order.getAutoGrantPoints()).isZero();
  }

  @Test
  void completeRejectsPointUsageOnANonMemberOrder() {
    // 非会員には台帳そのものが存在しない。利用の指定は黙って 0 に丸めず撥ねる
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("非会員の受注ではポイントを利用できません");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    verifyNoInteractions(pointLedgerService, materializer);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completeRejectedByTheUsageLimitLeavesTheAggregateUntouched() {
    // 利用の上限は採用後の明細（試算の写し）で判じ、撥ねた要求は受注の明細を書き換えない
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);

    assertThatThrownBy(
            () ->
                service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(5000, 6000), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("利用ポイントは会計金額を超えられません");
    assertThat(order.getFeeLines()).isEmpty();
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
  }

  @Test
  void completeRejectsPointUsageBeyondTheTotalFee() {
    // 請求を超える割引に相当する利用を台帳へ残さない。完了は取り消せないので、積んでから気づいても戻せない
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);

    assertThatThrownBy(
            () -> service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(0, 100), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("利用ポイントは会計金額を超えられません");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    verifyNoInteractions(pointLedgerService, materializer);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completeAcceptsPointUsageEqualToTheTotalFee() {
    // 全額のポイント払いは通す。境界を閉じると、残高で払い切れる会計だけが完了できなくなる
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(300, 300), ACTOR_ID);

    verifyCompletionMaterialized(300, 300);
    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    assertThat(usedPointsOf(order)).isEqualTo(300);
  }

  @Test
  void completeRejectsAnExpectedVersionThatNoLongerMatches() {
    // 完了は終端化で、書いた後の救済は訂正の門しか無い。開いたまま別の操作者が直していると、
    // 会計の場が見ていない姿のまま凍る
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));

    assertThatThrownBy(
            () ->
                service.complete(
                    STORE_ID, "o1", CURRENT_VERSION - 1, completion(12000, null), ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessage("この受注は別の操作者が更新しました。最新の内容を読み直してからやり直してください");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    assertThat(order.getFeeLines()).as("撥ねた要求は内訳を当てないこと").isEmpty();
    verifyNoInteractions(pointLedgerService, materializer);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completeAcceptsTheExpectedVersionTheOrderCurrentlyCarries() {
    // 上の拒否が「版の食い違い」由来であることの正向対照（版だけを現物へ揃えた同じ要求）
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    assertThat(order.getTotalFee()).isEqualTo(12000);
  }

  @Test
  void completeRejectsANegativeBreakdownBeforeThePointCap() {
    // 負の総和はこれまで利用ポイントの上限判定が偶然拒んでいた（利用は常に 0 以上なので負との比較が
    // 常に真になる）。不変量が先に、正しい文言で撥ねる
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));

    // 入力の金額は正値で送る（引くことは種別が表す）。総和は 12000 - 13000 で負になる
    var request =
        new OrderCompletionCommand(
            List.of(
                manualLine(OrderFeeLineKind.CREDIT_SURCHARGE, "会計", 12000),
                manualLine(OrderFeeLineKind.DISCOUNT, "割引", 13000)),
            100,
            null);

    assertThatThrownBy(() -> service.complete(STORE_ID, "o1", CURRENT_VERSION, request, ACTOR_ID))
        .isInstanceOf(InvalidOrderFeeLineException.class)
        .hasMessage("内訳の総和が負になっています。割引・調整の金額を見直してください")
        .hasMessageNotContaining("利用ポイントは会計金額を超えられません");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    // 会員の解決より手前で落ちる（上限判定も非会員判定もこの要求には届かない）
    verifyNoInteractions(pointLedgerService, customerMemberLinkRepository);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completeOfANonMemberOrderGrantsNothing() {
    Order order =
        atCurrentVersion(
            Order.builder()
                .status(OrderStatus.CONFIRMED)
                .course(OrderCourses.course("基本", 60, 0))
                .status(OrderStatus.CONFIRMED)
                .castId("cast-1")
                .build());
    order.setStoreId(STORE_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    assertThat(order.getAutoGrantPoints()).isZero();
    // 台帳へは何も積まない（付与予定額の算定で規則は読むが、書き込みは起きない）
    verifyNoInteractions(materializer);
    // 顧客が未設定なら押さえる行も引く紐づけも無い
    verify(customerRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
    verify(customerMemberLinkRepository, never())
        .findByStoreIdAndCustomerIdAndStatus(any(), any(), any());
  }

  @Test
  void completeRecordsTheAttributionOfAMemberOrder() {
    // 来店履歴は帰属記録だけから読む。完了時に記録が生まれないと、その来店は会員から永久に見えない
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    verifyCompletionMaterialized(12000, 0);
  }

  @Test
  void completeEvaluatesVisitBenefitsWithTheOrdersBusinessDate() {
    // 特典の適用期間の窓は根拠受注の営業日で判じる。ここで完了した日を渡すと、規則の窓が閉じた後に
    // 完了した窓内の受注が黙って無報酬になる（事後申領との判定基準も食い違う）。
    Order order =
        atCurrentVersion(
            Order.builder()
                .status(OrderStatus.CONFIRMED)
                .course(OrderCourses.course("基本", 60, 0))
                .status(OrderStatus.CONFIRMED)
                .customerId("cust-1")
                .castId("cast-1")
                .businessDate(CURRENT_BUSINESS_DATE)
                .build());
    order.setStoreId(STORE_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    verify(materializer)
        .materialize(
            eq(MEMBER_ID),
            eq("123456789012"),
            eq("o1"),
            eq(STORE_ID),
            eq(CURRENT_BUSINESS_DATE),
            any(OffsetDateTime.class),
            eq(ACTOR_ID),
            eq(new AttributionMaterializer.Completion(12000, 0)));
  }

  @Test
  void completeOfANonMemberOrderEvaluatesNoVisitBenefit() {
    // 来店特典の条件は「会員へ帰属した受注の完了」。帰属しない完了で評価すると、台帳の宛先が無い。
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    verifyNoInteractions(materializer);
  }

  @Test
  void completeRecordsTheAttributionEvenWhenNothingIsGranted() {
    // 帰属は来店可視性の事実でポイントとは独立している。0 円完了は台帳へ行を書かないが記録は生まれる
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(0, null), ACTOR_ID);

    assertThat(order.getAutoGrantPoints()).isZero();
    verifyCompletionMaterialized(0, 0);
  }

  @Test
  void completeOfANonMemberOrderRecordsNoAttribution() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    verifyNoInteractions(materializer);
  }

  @Test
  void completeOfAnOrderKnownOnlyByItsRequesterRecordsNoAttribution() {
    // 申請者の記録は申請の出所であって帰属ではない。顧客 → 有効な関連 → 会員の一本道が会員に達しない限り
    // 帰属は生まれない（申請者へ fallback すると、台帳行の無い来店ポイントが生まれる）
    Order order =
        Order.builder()
            .status(OrderStatus.CONFIRMED)
            .course(OrderCourses.course("基本", 60, 0))
            .status(OrderStatus.CONFIRMED)
            .castId("cast-1")
            .requesterMemberId(MEMBER_ID)
            .requesterMemberCode("123456789012")
            .build();
    atCurrentVersion(order);
    order.setStoreId(STORE_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    assertThat(order.getStatus()).isEqualTo(OrderStatus.COMPLETED);
    verifyNoInteractions(materializer);
  }

  private void verifyCompletionMaterialized(int amount, int usePoints) {
    verify(materializer)
        .materialize(
            eq(MEMBER_ID),
            eq("123456789012"),
            eq("o1"),
            eq(STORE_ID),
            any(),
            any(OffsetDateTime.class),
            eq(ACTOR_ID),
            eq(new AttributionMaterializer.Completion(amount, usePoints)));
  }

  private static final String RAW_TOKEN = "raw-receipt-token";
  private static final String TOKEN_DIGEST = "digest-of-the-raw-receipt-token";

  /** 発行される生値とダイジェスト。乱数と鍵派生そのものは {@code ReceiptTokenGeneratorTest} が固定する。 */
  private void stubReceiptTokenIssuance() {
    lenient()
        .when(receiptTokenGenerator.generate())
        .thenReturn(new ReceiptTokenGenerator.GeneratedToken(RAW_TOKEN, TOKEN_DIGEST));
  }

  private OrderReceiptToken savedReceiptToken() {
    ArgumentCaptor<OrderReceiptToken> captor = ArgumentCaptor.forClass(OrderReceiptToken.class);
    verify(orderReceiptTokenRepository).save(captor.capture());
    return captor.getValue();
  }

  @Test
  void completeOfAnOrderThatReachedNoMemberIssuesAReceiptToken() {
    // 事後帰属の証明は所持だけ（受注 ID は列挙できるので証明にならない）。ここで発行しないと、
    // 会員と分からないまま完了した来店を本人が取り戻す経路が無い
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    when(pointLedgerService.previewGrant(12000)).thenReturn(120);
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    OrderCompletionResult response =
        service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    OrderReceiptToken token = savedReceiptToken();
    assertThat(token.getOrderId()).isEqualTo("o1");
    // 保存するのはダイジェストだけ。生値はこの応答にしか現れない
    assertThat(token.getTokenDigest()).isEqualTo(TOKEN_DIGEST);
    assertThat(token.getStatus()).isEqualTo(OrderReceiptTokenStatus.ISSUED);
    assertThat(token.getExpiresAt()).isEqualTo(token.getIssuedAt().plusDays(90));
    assertThat(response.receiptToken()).isEqualTo(RAW_TOKEN);
  }

  @Test
  void completeFreezesThePlannedPointsAtTheCompletionTimeRule() {
    // 申領時点の設定を読むと、同じ会計が申領の早い遅いで別のポイントになる
    Order order =
        atCurrentVersion(
            Order.builder()
                .status(OrderStatus.CONFIRMED)
                .course(OrderCourses.course("基本", 60, 0))
                .status(OrderStatus.CONFIRMED)
                .castId("cast-1")
                .build());
    order.setStoreId(STORE_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(pointLedgerService.previewGrant(12000)).thenReturn(120);
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    assertThat(savedReceiptToken().getPlannedPoints()).isEqualTo(120);
  }

  @Test
  void completeOfAZeroFeeOrderStillIssuesAReceiptToken() {
    // 付与が 0 でも来店の事実は取り戻せなければならない（申領の効果は来店の可視化に閉じる）
    Order order =
        atCurrentVersion(
            Order.builder()
                .status(OrderStatus.CONFIRMED)
                .course(OrderCourses.course("基本", 60, 0))
                .status(OrderStatus.CONFIRMED)
                .castId("cast-1")
                .build());
    order.setStoreId(STORE_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(pointLedgerService.previewGrant(0)).thenReturn(0);
    stubReceiptTokenIssuance();
    stubWriteBackResponse();

    OrderCompletionResult response =
        service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(0, null), ACTOR_ID);

    assertThat(savedReceiptToken().getPlannedPoints()).isZero();
    assertThat(response.receiptToken()).isEqualTo(RAW_TOKEN);
  }

  @Test
  void completeOfAMemberOrderIssuesNoReceiptToken() {
    // 会員へ帰属した完了に事後帰属の余地は無い。発行すると、その受注を別の会員が申領しに来る口を開ける
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    OrderCompletionResult response =
        service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, null), ACTOR_ID);

    verifyNoInteractions(orderReceiptTokenRepository, receiptTokenGenerator);
    assertThat(response.receiptToken()).isNull();
  }

  @Test
  void completeTreatsALinkWhoseMemberIsGoneAsNonMember() {
    // 会員行が消えると FK の SET NULL で紐づけの会員 ID が欠落する。残高の所在が辿れない以上、
    // 紐づけが無いのと同じに扱う（利用の指定は撥ね、付与も起こさない）
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    // 集約の構築時検証は会員 ID を必須にしており、この状態は FK の SET NULL による読み込みでしか生じない
    CustomerMemberLink detached = mock(CustomerMemberLink.class);
    when(detached.getMemberId()).thenReturn(null);
    stubLink(detached);

    assertThatThrownBy(
            () ->
                service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .hasMessageContaining("非会員の受注ではポイントを利用できません");
    verifyNoInteractions(pointLedgerService, materializer);
  }

  @Test
  void completeRejectsAnOrderThatIsNotConfirmed() {
    // 検証は台帳を触るより先。撥ねる要求が仕訳を積んだ後だと、拒否の健全さが巻き戻しだけに掛かる。
    // 版は現物と揃える — ずれていれば競合として先に落ちるので、状態の検査そのものを見られない
    Order cancelled =
        atCurrentVersion(
            Order.builder()
                .status(OrderStatus.CONFIRMED)
                .course(OrderCourses.course("基本", 60, 0))
                .status(OrderStatus.CANCELLED)
                .customerId("cust-1")
                .build());
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(cancelled));

    assertThatThrownBy(
            () ->
                service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID))
        .isInstanceOf(IllegalOrderStateTransitionException.class);
    assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    verifyNoInteractions(pointLedgerService, materializer);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completeAnswersAStaleVersionWithConflictEvenWhenTheOrderIsAlreadyTerminal() {
    // 別の操作者が終端化させた受注へ陳腐化した版で届く要求は競合であって状態の誤りではない。
    // 400 で返すと画面が取り直しの契機を得られず、再送が永久に同じ 400 を踏む（行き止まり）
    Order completed =
        atCurrentVersion(
            Order.builder()
                .status(OrderStatus.CONFIRMED)
                .course(OrderCourses.course("基本", 60, 0))
                .status(OrderStatus.COMPLETED)
                .customerId("cust-1")
                .build());
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(completed));

    assertThatThrownBy(
            () ->
                service.complete(
                    STORE_ID, "o1", CURRENT_VERSION - 1, completion(12000, null), ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class)
        .hasMessage("この受注は別の操作者が更新しました。最新の内容を読み直してからやり直してください");
    verifyNoInteractions(pointLedgerService, materializer);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completeThrowsWhenOrderMissing() {
    when(orderRepository.findByIdAndStoreId("nope", STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.complete(
                    STORE_ID, "nope", CURRENT_VERSION, completion(12000, null), ACTOR_ID))
        .isInstanceOf(NotFoundException.class);
    verifyNoInteractions(pointLedgerService, materializer);
  }

  @Test
  void completeLocksTheCustomerRowBeforeTheOrderRowAndThenResolvesTheMember() {
    // 顧客 → 受注の順に押さえる（ADR 0016）。紐づけはその後の新しい問い合わせで引くので、
    // 並行する紐づけの解除・変更が commit した後ならその結果が必ず見える
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubActor();
    stubWriteBackResponse();

    service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID);

    InOrder inOrder = inOrder(customerRepository, orderRepository, customerMemberLinkRepository);
    inOrder.verify(customerRepository).findByIdAndStoreIdForUpdate("cust-1", STORE_ID);
    inOrder.verify(orderRepository).findByIdAndStoreIdForUpdate("o1", STORE_ID);
    inOrder
        .verify(customerMemberLinkRepository, Mockito.atLeastOnce())
        .findByStoreIdAndCustomerIdAndStatus(STORE_ID, "cust-1", LinkStatus.ACTIVE);
  }

  @Test
  void completionPreviewLocksTheCustomerRowBeforeTheOrderRow() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);

    service.completionPreview(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 0), ACTOR_ID);

    InOrder inOrder = inOrder(customerRepository, orderRepository);
    inOrder.verify(customerRepository).findByIdAndStoreIdForUpdate("cust-1", STORE_ID);
    inOrder.verify(orderRepository).findByIdAndStoreIdForUpdate("o1", STORE_ID);
  }

  @Test
  void completeAnswersACustomerRepointedWhileWaitingAsAVersionMismatch() {
    // 顧客行を待つ間に統合が確定すると、押さえた受注は読んだ時と違う顧客を指す。押さえた顧客行は
    // もうこの受注のものではないので、そのまま進めず版の食い違いとして返す
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    var stale = mock(OrderRepository.LockTargets.class);
    when(stale.getVersion()).thenReturn(CURRENT_VERSION);
    when(stale.getCustomerId()).thenReturn("cust-merged");
    Mockito.doReturn(Optional.of(stale)).when(orderRepository).findLockTargets("o1", STORE_ID);

    assertThatThrownBy(
            () -> service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 0), ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    verifyNoInteractions(materializer);
  }

  @Test
  void completeDoesNotWaitOnTheOrderRowWhileHoldingATombstone() {
    // 墓標を握ったまま受注行を待つと、その墓標の統合先を書き換える次の統合と待ちが環になる
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerRepository.isMerged(STORE_ID, "cust-1")).thenReturn(true);

    assertThatThrownBy(
            () -> service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 0), ACTOR_ID))
        .isInstanceOf(PreconditionFailedException.class);
    verify(orderRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @Test
  void updateLocksTheNomineeThenBothCustomersInIdOrderThenTheOrder() {
    // 在籍 → 顧客 → 受注（ADR 0016）。顧客 2 行は統合と同じ ID の昇順で押さえる
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(nominatableCast.findForUpdate(STORE_ID, "g2")).thenReturn(Optional.of(nominatable("g2")));
    when(customerRepository.findByIdAndStoreIdForUpdate(anyString(), eq(STORE_ID)))
        .thenReturn(Optional.of(Customer.builder().build()));
    stubWriteBackResponse();

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g2");
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "cust-0", null));

    service.update(STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true);

    InOrder inOrder = inOrder(nominatableCast, customerRepository, orderRepository);
    inOrder.verify(nominatableCast).findForUpdate(STORE_ID, "g2");
    inOrder.verify(customerRepository).findByIdAndStoreIdForUpdate("cust-0", STORE_ID);
    inOrder.verify(customerRepository).findByIdAndStoreIdForUpdate("cust-1", STORE_ID);
    inOrder.verify(orderRepository).findByIdAndStoreIdForUpdate("o1", STORE_ID);
    assertThat(order.getCustomerId()).isEqualTo("cust-0");
    verify(customerRepository, never()).findByIdAndStoreIdForUpdateNoWait(any(), any());
  }

  @Test
  void updateAnswersAStaleVersionBeforeTakingAnyLock() {
    // 古い画面からの要求は、統合を待たせず、統合済みの顧客を名指していても版の食い違いとして返す
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("g2");
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "cust-0", null));

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION - 1, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(PreconditionFailedException.class);
    verifyNoInteractions(nominatableCast, customerRepository);
    verify(orderRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void updateRejectsAReselectedCustomerThatIsMissingOrATombstone(boolean tombstone) {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    if (tombstone) {
      when(customerRepository.findByIdAndStoreIdForUpdate("cust-0", STORE_ID))
          .thenReturn(Optional.of(Customer.builder().build()));
      when(customerRepository.isMerged(STORE_ID, "cust-0")).thenReturn(true);
    }

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("cast-1");
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "cust-0", null));

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("顧客が見つかりません");
    assertThat(order.getCustomerId()).isEqualTo("cust-1");
    verify(orderRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @Test
  void updateRejectsAReselectionOfTheCurrentCustomerWhenItIsNotInThisStore() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerRepository.findByIdAndStoreIdForUpdate("cust-1", STORE_ID))
        .thenReturn(Optional.empty());

    OrderUpdateRequest req = new OrderUpdateRequest();
    req.setCastId("cast-1");
    req.setCustomerSelection(
        new CustomerSelectionRequest(CustomerSelectionRequest.Mode.EXISTING, "cust-1", null));

    assertThatThrownBy(
            () ->
                service.update(
                    STORE_ID, "o1", CURRENT_VERSION, mapper.toCommand(req), ACTOR_ID, true))
        .isInstanceOf(NotFoundException.class)
        .hasMessageContaining("顧客が見つかりません");
    verify(orderRepository, never()).findByIdAndStoreIdForUpdate(any(), any());
  }

  @Test
  void completeRejectsAPointUsageTheLedgerCannotCoverBeforeTouchingIt() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubQuote(new PointQuote(100L, 100, 120, "ポイント残高が不足しています（残高: 100）"));

    assertThatThrownBy(
            () ->
                service.complete(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID))
        .isInstanceOf(ServiceException.class)
        .isNotInstanceOf(ConflictException.class)
        .hasMessage("ポイント残高が不足しています（残高: 100）");
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    verifyNoInteractions(materializer);
  }

  @Test
  void completeSendsAPreviewedUsageTheLedgerNoLongerCoversBackToPreview() {
    // 試算の後に残高が減った。内容の誤りではないので use_points の 409 で再試算へ戻す
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubQuote(new PointQuote(100L, 100, 120, "ポイント残高が不足しています（残高: 100）"));
    var request = new OrderCompletionCommand(completion(12000, 300).feeLines(), 300, "confirmed");
    when(confirmation.wasPreviewed(
            new OrderConfirmationTarget(
                STORE_ID, "COMPLETE", "o1", CURRENT_VERSION, ACTOR_ID, request),
            "confirmed"))
        .thenReturn(true);

    assertThatThrownBy(() -> service.complete(STORE_ID, "o1", CURRENT_VERSION, request, ACTOR_ID))
        .isInstanceOfSatisfying(
            ConflictException.class, ex -> assertThat(ex.details()).containsOnlyKeys("use_points"))
        .hasMessage("ポイント残高が不足しています（残高: 100）");
    verifyNoInteractions(materializer);
  }

  @Test
  void completionPreviewOfALinkedOrderCarriesTheBalance() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    stubQuote(new PointQuote(800L, 100, 120, null));

    var preview =
        service
            .completionPreview(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 0), ACTOR_ID)
            .points();

    assertThat(preview.memberLinked()).isTrue();
    assertThat(preview.pointBalance()).isEqualTo(800);
    assertThat(preview.usageUnit()).isEqualTo(100);
    // 見込みは確定と同じサービスから引く。独自に計算すると設定変更のたびに結果が食い違う
    assertThat(preview.grantPoints()).isEqualTo(120);
  }

  @Test
  void completionPreviewOfAnUnlinkedOrderOmitsTheBalance() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());
    when(pointLedgerService.usageUnit()).thenReturn(100);

    var preview =
        service
            .completionPreview(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 0), ACTOR_ID)
            .points();

    assertThat(preview.memberLinked()).isFalse();
    assertThat(preview.pointBalance()).as("非会員に残高は存在しない").isNull();
    // 確定は非会員へ付与しない。見込みが付与を返すと、画面の予定と確定の結果が食い違う
    assertThat(preview.grantPoints()).isZero();
    verify(pointLedgerService, never()).quote(anyLong(), anyInt(), anyInt());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void completionDoesNotMislabelGrantFailuresAsRedemptionConflicts(boolean duringMaterialization) {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActiveLink(MEMBER_ID);
    var request = new OrderCompletionCommand(completion(12000, null).feeLines(), null, "confirmed");
    when(confirmation.wasPreviewed(
            new OrderConfirmationTarget(
                STORE_ID, "COMPLETE", "o1", CURRENT_VERSION, ACTOR_ID, request),
            "confirmed"))
        .thenReturn(true);
    var failure = new ServiceException("付与ポイントが扱える上限を超えています。付与設定か会計金額を確認してください");
    if (duringMaterialization) {
      stubActor();
      when(materializer.materialize(
              anyLong(), anyString(), anyString(), any(), any(), any(), any(), any()))
          .thenThrow(failure);
    } else {
      when(pointLedgerService.quote(MEMBER_ID, 12000, 0)).thenThrow(failure);
    }

    assertThatThrownBy(() -> service.complete(STORE_ID, "o1", CURRENT_VERSION, request, ACTOR_ID))
        .isSameAs(failure);
    assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    verify(orderRepository, never()).save(any(Order.class));
  }

  @Test
  void completionPreviewOmitsHistoricalMemberCodeWhenMemberWasDeleted() {
    Order order = confirmedOrderWithCustomer();
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    CustomerMemberLink detached = mock(CustomerMemberLink.class);
    when(detached.getMemberId()).thenReturn(null);
    when(detached.getMemberCode()).thenReturn("123456789012");
    stubLink(detached);

    var preview =
        service
            .completionPreview(STORE_ID, "o1", CURRENT_VERSION, completion(12000, 0), ACTOR_ID)
            .points();

    assertThat(preview.memberLinked()).isFalse();
    assertThat(preview.memberCode()).isNull();
    assertThat(preview.pointBalance()).isNull();
    assertThat(preview.grantPoints()).isZero();
  }

  @Test
  void completionPreviewRejectsPointUsageOnANonMemberOrder() {
    // 試算で通すと、完了は「試算済みなのに非会員」を紐づけの変化と読んで 409 を返し、再試算が同じ所へ戻る
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID))
        .thenReturn(Optional.of(confirmedOrderWithCustomer()));
    when(customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
            STORE_ID, "cust-1", LinkStatus.ACTIVE))
        .thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.completionPreview(
                    STORE_ID, "o1", CURRENT_VERSION, completion(12000, 300), ACTOR_ID))
        .isInstanceOf(InvalidOrderFeeLineException.class)
        .hasMessage("非会員の受注ではポイントを利用できません");
    verifyNoInteractions(pointLedgerService, materializer);
  }

  @Test
  void completionPreviewRejectsPointUsageBeyondTheTotalFee() {
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID))
        .thenReturn(Optional.of(confirmedOrderWithCustomer()));
    stubActiveLink(MEMBER_ID);

    assertThatThrownBy(
            () ->
                service.completionPreview(
                    STORE_ID, "o1", CURRENT_VERSION, completion(200, 300), ACTOR_ID))
        .isInstanceOf(InvalidOrderFeeLineException.class)
        .hasMessage("利用ポイントは会計金額を超えられません");
    verifyNoInteractions(materializer);
  }

  @Test
  void completionPreviewRejectsANegativeFee() {
    // 会計金額は要求パラメータのため契約の下限を持てない。素通りすると負の付与が見込みとして返る
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID))
        .thenReturn(Optional.of(confirmedOrderWithCustomer()));
    assertThatThrownBy(
            () ->
                service.completionPreview(
                    STORE_ID, "o1", CURRENT_VERSION, completion(-1, 0), ACTOR_ID))
        .isInstanceOf(com.kizuna.order.domain.InvalidOrderFeeLineException.class);
    verifyNoInteractions(pointLedgerService, materializer);
  }

  /** 会員の台帳が返す見込み。付与予定・残高・可否は台帳の試験が受け持つので、ここでは値として与える。 */
  private void stubQuote(PointQuote quote) {
    when(pointLedgerService.quote(eq(MEMBER_ID), anyInt(), anyInt())).thenReturn(quote);
  }

  /** 編集後の応答組み立て（読み口 → DTO）だけを満たす stub。編集そのものの検証は集約の状態で行う。 */
  private void stubWriteBackResponse() {
    when(orderRepository.save(any(Order.class))).thenAnswer(i -> i.getArgument(0));
    lenient()
        .when(orderRepository.findViewById(eq(STORE_ID), nullable(String.class)))
        .thenReturn(Optional.of(mock(OrderView.class)));
  }

  @Test
  void startRecordsTheBeforeStateAndCurrentVersion() {
    var order = atCurrentVersion(Order.builder().status(OrderStatus.CONFIRMED).build());
    order.setId("o1");
    order.setStoreId(STORE_ID);
    when(orderRepository.findByIdAndStoreId("o1", STORE_ID)).thenReturn(Optional.of(order));
    stubActor();
    when(orderRepository.findViewById(STORE_ID, "o1"))
        .thenReturn(Optional.of(mock(OrderView.class)));

    service.start(STORE_ID, "o1", CURRENT_VERSION, "開始判断の原文", ACTOR_ID);

    captureAudit("ORDER_STARTED");
    assertThat(beforeAudit.getValue()).containsEntry("status", "CONFIRMED");
    assertThat(afterAudit.getValue())
        .containsEntry("status", "IN_SERVICE")
        .containsEntry("redacted_fields_changed", "start_reason");
    assertThat(afterAudit.getValue().toString()).doesNotContain("開始判断の原文");
  }

  private void captureAudit(String action) {
    verify(businessAudit)
        .record(
            eq(ACTOR_ID),
            nullable(Long.class),
            eq(action),
            anyString(),
            nullable(String.class),
            nullable(String.class),
            nullable(String.class),
            beforeAudit.capture(),
            afterAudit.capture());
  }
}
