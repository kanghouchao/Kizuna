package com.kizuna.order.application;

import com.kizuna.customer.application.CustomerProvisioningService;
import com.kizuna.customer.application.MemberRequestCustomerInput;
import com.kizuna.customer.application.NewCustomerInput;
import com.kizuna.customer.domain.CustomerMemberLink;
import com.kizuna.customer.domain.CustomerMemberLinkRepository;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.customer.domain.LinkStatus;
import com.kizuna.medium.lookup.MediumLookup;
import com.kizuna.order.domain.AcquisitionSource;
import com.kizuna.order.domain.ConfirmedOrderDetails;
import com.kizuna.order.domain.ContactSnapshot;
import com.kizuna.order.domain.NewStoreOrder;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderAcquisition;
import com.kizuna.order.domain.OrderApplication;
import com.kizuna.order.domain.OrderApplicationRepository;
import com.kizuna.order.domain.OrderPatch;
import com.kizuna.order.domain.OrderQuote;
import com.kizuna.order.domain.OrderReceiptToken;
import com.kizuna.order.domain.OrderReceiptTokenRepository;
import com.kizuna.order.domain.OrderRepository;
import com.kizuna.order.infrastructure.ReceiptTokenGenerator;
import com.kizuna.point.application.PointLedgerService;
import com.kizuna.settings.application.BusinessDateService;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.Timestamps;
import com.kizuna.shift.application.ConfirmedShiftLookupService;
import com.kizuna.user.application.BusinessAudit;
import com.kizuna.user.application.ReceptionistEligibilityService;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderService {

  /** 指名が成立しないことを店舗スタッフへ返すときの文言。列挙を防ぐ 404 ではなく理由と対処の分かる 400 で返す。 */
  private static final String NOT_NOMINATABLE_MESSAGE = "指名できるキャストではありません。在籍中のキャストを選んでください";

  private final OrderRepository orderRepository;
  private final BusinessAudit businessAudit;
  private final OrderApplicationRepository orderApplicationRepository;
  private final OrderReceiptTokenRepository orderReceiptTokenRepository;
  private final ReceiptTokenGenerator receiptTokenGenerator;
  private final CustomerRepository customerRepository;
  private final CustomerMemberLinkRepository customerMemberLinkRepository;
  private final CustomerProvisioningService customerProvisioningService;
  private final NominatableCastLookup nominatableCast;

  private RuntimeException eligibilityFailure(boolean confirmedInput, String message) {
    return !confirmedInput ? new ServiceException(message) : new OrderConfirmationConflict();
  }

  private final ConfirmedShiftLookupService confirmedShiftLookupService;
  private final PointLedgerService pointLedgerService;
  private final AttributionMaterializer materializer;
  private final BusinessContactPermissions businessContactPermissions;
  private final GuestApplicationConsent guestConsent;
  private final ReceptionistEligibilityService receptionistEligibilityService;
  private final BusinessDateService businessDateService;
  private final OrderCalculation calculation;
  private final OrderSpecialServices specialServices;
  private final OrderQueryService queryService;
  private final MediumLookup mediumLookup;

  /**
   * 店舗が起こす受注を作成する。この経路の受注は<b>確定で出生する</b>（出生状態は下の Order 生成で CONFIRMED に固定される）— 電話口で受けると決めた時点で
   * 可否は判断済みであり、画面上でもう一度確定し直す段は無い。
   */
  @Transactional
  public OrderDetail create(
      Long storeId, OrderCreateCommand command, long actorId, boolean canManageCustomers) {
    specialServices.lock(storeId);
    // Web 申請の経路（MEMBER_WEB / GUEST_WEB）は申請の確定だけが書く値。台帳を触るより先に撥ねる —
    // 広告費と効果集計の根拠になる記録が代理入力で偽装されると、後から申請と手入力を切り分ける手立てが無い。
    if (command.receptionRoute() != null && !command.receptionRoute().isStoreSelectable()) {
      throw new ServiceException("受付経路に Web 申請は指定できません。予約申請の確定だけが MEMBER_WEB / GUEST_WEB を名乗ります");
    }

    var acquisition = acquisition(storeId, command.acquisitionSource(), command.mediumId(), null);

    // 明細の店舗は採用時に受注から写すため、採用より先に置く（出生時に店舗が付く）
    Order order =
        Order.placedByStore(
            storeId,
            new NewStoreOrder(
                command.replacementForOrderId(),
                command.businessDate(),
                command.arrivalScheduledStartTime(),
                command.arrivalScheduledEndTime(),
                command.address(),
                command.buildingName(),
                command.pax(),
                command.receptionRoute(),
                command.carrier(),
                acquisition,
                command.remarks(),
                command.castDriverMessage()));

    // 指名は候補一覧と同じ条件で書き込み側でも見る — 候補に出さないだけでは、キャスト ID を直接送る要求を防げない。
    // 店舗が起こす受注は常に新しい指名を立てるため、据え置きの余地は無く無条件に要求する。
    nominatableCast
        .findForUpdate(storeId, command.castId())
        .orElseThrow(
            () ->
                eligibilityFailure(
                    calculation.wasPreviewed(
                        storeId, "CREATE", "", null, actorId, command, command.confirmationToken()),
                    NOT_NOMINATABLE_MESSAGE));
    lockSelectedCustomer(storeId, command.customerSelection(), canManageCustomers);
    validateReplacement(storeId, command.replacementForOrderId());
    var course = calculation.current(storeId, command.courseId(), true);
    var calculated =
        calculation.calculate(
            storeId,
            null,
            course,
            command.feeLines(),
            specialServices.select(
                storeId,
                null,
                command.castId(),
                command.specialServiceIds(),
                calculation.wasPreviewed(
                    storeId, "CREATE", "", null, actorId, command, command.confirmationToken())),
            true);
    order.adoptServices(course, calculated.specialServices(), calculated.editableFeeLines());

    order.linkCustomer(resolveCustomer(storeId, command.customerSelection(), true));
    order.replaceContact(snapshot(command.contactSnapshot()));
    calculation.verify(
        command.confirmationToken(),
        storeId,
        "CREATE",
        "",
        null,
        actorId,
        command,
        calculated,
        completionPoints(storeId, order.getCustomerId(), calculated, 0));

    order.assignCast(command.castId());
    order.assignReceptionist(resolveReceptionist(storeId, command.receptionistId(), actorId));

    Order saved = orderRepository.save(order);
    MediumLookup.flush(orderRepository::flush, DbConstraint.FK_T_ORDERS_MEDIUM);
    businessContactPermissions.record(
        saved,
        ContactSnapshot.empty(),
        command.businessContactPermissions(),
        actorId,
        Timestamps.now());
    auditOrder(saved, "ORDER_CREATED", actorId, null, null, null);
    return queryService.toDetail(storeId, saved);
  }

  private OrderAcquisition acquisition(
      Long storeId, AcquisitionSource source, String mediumId, String current) {
    var acquisition = new OrderAcquisition(source, mediumId);
    if (mediumId != null) mediumLookup.requireSelectable(storeId, mediumId, current);
    return acquisition;
  }

  private void validateReplacement(Long storeId, String id) {
    if (id == null) return;
    var original =
        orderRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("再提供の元受注が見つかりません"));
    if (!original.isCompletionInvalidated()) throw new ServiceException("無効化した受注だけを再提供の元受注に指定できます");
  }

  /** 作成時は適格な受付担当を必須とし、省略時も実行者本人の適格性を検証する。 会員申請の確定と異なり既に成立した申請を引き継がないため、未設定のまま受注を起こさない。 */
  private Long resolveReceptionist(Long storeId, Long requested, long actorId) {
    if (requested != null) {
      validateReceptionist(storeId, requested);
      return requested;
    }
    return eligibleReceptionistId(storeId, actorId)
        .orElseThrow(() -> new ServiceException("受付担当を指定してください"));
  }

  /** 未完了の受注だけを部分更新する。状態遷移と完了後の訂正は、それぞれの専用操作で検証する。 */
  @Transactional
  public OrderDetail update(
      Long storeId,
      String id,
      long version,
      OrderUpdateCommand command,
      long actorId,
      boolean canManageCustomers) {
    specialServices.lock(storeId);
    // 空文字は「送っていない」と同じに扱う。編集画面の未選択がそのまま乗ってくる形なので、存在しない
    // キャストとして扱って 404 を返すより、指名なしの要求として同じ判定に載せる方が呼び手に意味が通る。
    String castId =
        (command.castId() == null || command.castId().isBlank()) ? null : command.castId();
    var locked =
        lockOrder(storeId, id, version, castId, command.customerSelection(), "注文が見つかりません: " + id);
    Order order = locked.order();

    order.requireVersion(version);

    // 完了後の内容訂正は権限付き・記録付きの別経路が担う。
    order.requireEditable();

    var before = OrderAuditSnapshot.of(order);

    Long receptionistId = command.receptionistId();

    validateUpdateAssignments(
        storeId,
        order,
        castId,
        locked.nominatable(),
        receptionistId,
        calculation.wasPreviewed(
            storeId, "UPDATE", id, version, actorId, command, command.confirmationToken()));

    // 経路を省略した更新は経路も媒体も変えない。媒体だけを送る要求は組の規則で撥ねる。
    var acquisition =
        command.acquisitionSource() == null && command.mediumId() == null
            ? null
            : acquisition(
                storeId, command.acquisitionSource(), command.mediumId(), order.getMediumId());

    validateEditableCustomer(order, command.customerSelection());
    if (command.customerSelection() != null)
      order.linkCustomer(
          resolveCustomer(
              storeId, requireSelectable(command.customerSelection(), canManageCustomers), true));
    var previousContact = order.getContactSnapshot();
    if (command.contactSnapshot() != null)
      order.replaceContact(snapshot(command.contactSnapshot()));

    var course =
        command.courseId() == null
            ? order.getCourse()
            : calculation.current(storeId, command.courseId(), true);
    var calculated =
        calculation.calculate(
            storeId,
            order,
            course,
            command.feeLines(),
            specialServices.select(
                storeId,
                order,
                castId,
                command.specialServiceIds(),
                calculation.wasPreviewed(
                    storeId, "UPDATE", id, version, actorId, command, command.confirmationToken())),
            true);
    calculation.verify(
        command.confirmationToken(),
        storeId,
        "UPDATE",
        id,
        version,
        actorId,
        command,
        calculated,
        completionPoints(storeId, order.getCustomerId(), calculated, 0));
    var previousSpecials = order.getSpecialServices();
    int previousTotal = order.getTotalFee();
    String previousCast = order.getCastId();
    order.adoptServices(course, calculated.specialServices(), calculated.editableFeeLines());
    order.apply(
        new OrderPatch(
            command.businessDate(),
            command.arrivalScheduledStartTime(),
            command.arrivalScheduledEndTime(),
            command.pax(),
            null,
            command.locationAddress(),
            command.locationBuilding(),
            command.carrier(),
            acquisition,
            command.remarks(),
            command.castDriverMessage()));

    if (castId != null) {
      order.assignCast(castId);
    }
    if (receptionistId != null) {
      order.assignReceptionist(receptionistId);
    }

    var now = Timestamps.now();
    specialServices.resolve(
        storeId, order, previousSpecials, previousTotal, previousCast, actorId, now);
    businessContactPermissions.record(
        order, previousContact, command.businessContactPermissions(), actorId, now);

    Order saved = orderRepository.save(order);
    MediumLookup.flush(orderRepository::flush, DbConstraint.FK_T_ORDERS_MEDIUM);
    auditOrder(saved, "ORDER_UPDATED", actorId, before, null, null);
    return queryService.toDetail(storeId, saved);
  }

  /**
   * 予約申請を確定する — 申請内容を予填した<b>受注の作成操作</b>。店舗が補完・調整した確定内容で Order を CONFIRMED で生成し、 申請行へ {@code
   * order_id} を回写する。申請原文は不変のまま残り、確定内容と対照できる（ADR 0017）。
   *
   * <p>指名は申請時と同じ在籍述語に加えて当日の確定シフトを要求する。申請から確定までの間にキャストの在籍停止や
   * 確定シフトの取り消しが起こりうるため、そのまま確定すると来店時に指名キャストがいない受注が成立してしまう。 対象は店舗スタッフなので、列挙を防ぐ 404 ではなく理由の分かる 400
   * で返す。
   *
   * <p>受付担当が未指定で、確定した本人が受付候補の条件を満たす場合はその本人を補う。条件を満たさない実行者 （店舗を授権する HQ
   * 管理者など）では未設定のまま残し、受付担当の適格条件を確定操作で迂回させない。
   *
   * <p>顧客は確定の時点で決め直す。完了時の会員解決は顧客の現在の関連だけを見る （ADR 0008 の一本道）ため、古い参照を持ち回ると申請者の来店とポイントが別会員へ積まれる。
   */
  @Transactional
  public OrderDetail confirmApplication(
      Long storeId,
      String id,
      long version,
      OrderApplicationConfirmationCommand command,
      long actorId,
      boolean canManageCustomers) {
    specialServices.lock(storeId);
    OrderApplication application =
        orderApplicationRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("予約申請が見つかりません: " + id));
    application.requireVersion(version);

    // 検証は書き換えより先にすべて済ませる。撥ねる要求が集約や台帳を触った後だと、拒否の健全さが
    // トランザクションの巻き戻しだけに掛かる。
    var before = OrderAuditSnapshot.application(application);
    LocalDate today = businessDateService.currentBusinessDate();
    application.ensureDecidable(today);
    if (command.castId() != null) {
      nominatableCast
          .findForUpdate(storeId, command.castId())
          .orElseThrow(
              () ->
                  eligibilityFailure(
                      calculation.wasPreviewed(
                          storeId,
                          "CONFIRM",
                          id,
                          version,
                          actorId,
                          command,
                          command.confirmationToken()),
                      "指名キャストが在籍中でないため確定できません。内容を修正するか謝絶してください"));
      if (!confirmedShiftLookupService.hasConfirmedShift(
          storeId, command.castId(), command.businessDate())) {
        throw eligibilityFailure(
            calculation.wasPreviewed(
                storeId, "CONFIRM", id, version, actorId, command, command.confirmationToken()),
            "指名キャストにこの日の確定シフトが無いため確定できません。内容を修正するか謝絶してください");
      }
    }
    if (command.receptionistId() != null) {
      validateReceptionist(storeId, command.receptionistId());
    }
    validateCustomerChoice(storeId, application, command, canManageCustomers);
    var acquisition = acquisition(storeId, command.acquisitionSource(), command.mediumId(), null);
    var contactImports = guestConsent.previewImports(application, command);

    var course = calculation.current(storeId, command.courseId(), true);
    var calculated =
        calculation.calculate(
            storeId,
            null,
            course,
            command.feeLines(),
            specialServices.select(
                storeId,
                null,
                command.castId(),
                command.specialServiceIds(),
                calculation.wasPreviewed(
                    storeId,
                    "CONFIRM",
                    id,
                    version,
                    actorId,
                    command,
                    command.confirmationToken())),
            true);
    Order order =
        Order.confirmedFrom(
            storeId,
            application,
            new ConfirmedOrderDetails(
                command.businessDate(),
                command.arrivalScheduledStartTime(),
                command.arrivalScheduledEndTime(),
                command.pax(),
                command.remarks(),
                acquisition));
    order.adoptServices(course, calculated.specialServices(), calculated.editableFeeLines());
    if (command.castId() != null) {
      order.assignCast(command.castId());
    }
    if (command.receptionistId() != null) {
      order.assignReceptionist(command.receptionistId());
    } else {
      eligibleReceptionistId(storeId, actorId).ifPresent(order::assignReceptionist);
    }
    if (application.isGuest()) {
      order.linkCustomer(resolveCustomer(storeId, command.customerSelection(), true));
    } else if (application.getRequesterMemberId() != null) {
      // 申請者の会員 ID が欠落した申請（会員行の削除後）は整える先が無いため、顧客未設定のまま成立させる
      // （無帰属受注は正規の状態）。
      order.linkCustomer(
          customerProvisioningService.ensureMemberRequestCustomer(
              storeId,
              new MemberRequestCustomerInput(
                  application.getRequesterMemberId(),
                  application.getRequesterMemberCode(),
                  application.getRequesterDeclaredName(),
                  actorId)));
    }
    order.replaceContact(
        command.contactSnapshot() != null
            ? snapshot(command.contactSnapshot())
            : application.isGuest()
                ? ContactSnapshot.normalize(
                    application.getContactName(),
                    application.getContactPhoneNumber(),
                    application.getContactEmail(),
                    application.getContactLineId())
                : ContactSnapshot.normalize(
                    application.getRequesterDeclaredName(), null, null, null));
    calculation.verify(
        command.confirmationToken(),
        storeId,
        "CONFIRM",
        id,
        version,
        actorId,
        command,
        calculated,
        completionPoints(storeId, order.getCustomerId(), calculated, 0),
        contactImports);
    Order saved = orderRepository.save(order);
    MediumLookup.flush(orderRepository::flush, DbConstraint.FK_T_ORDERS_MEDIUM);
    var now = Timestamps.now();
    businessContactPermissions.record(
        saved,
        ContactSnapshot.empty(),
        guestConsent.forOrder(application, saved.getContactSnapshot()),
        actorId,
        now);
    guestConsent.importContacts(application, saved.getCustomerId(), contactImports, actorId);
    application.confirmWith(saved.getId(), actorId, now, today);
    orderApplicationRepository.save(application);
    auditOrder(saved, "ORDER_CREATED", actorId, null, "ORDER_APPLICATION", application.getId());
    auditApplication(application, "ORDER_APPLICATION_CONFIRMED", actorId, before);
    return queryService.toDetail(storeId, saved);
  }

  private void validateCustomerChoice(
      Long storeId,
      OrderApplication application,
      OrderApplicationConfirmationCommand command,
      boolean canManageCustomers) {
    if (!application.isGuest() && command.customerSelection() != null)
      throw new ServiceException("会員の申請では顧客を選べません。顧客は会員の紐づけから決まります");
    if (application.isGuest())
      lockSelectedCustomer(storeId, command.customerSelection(), canManageCustomers);
    if (command.contactSnapshot() != null) snapshot(command.contactSnapshot());
  }

  /** 会計と会員への帰属を同一トランザクションで確定する。汎用更新からは完了へ遷移させない。 会員に達しない受注では、事後帰属の所持証明となる伝票トークンを発行して生値を返す。 */
  @Transactional
  public OrderCompletionResult complete(
      Long storeId, String id, long version, OrderCompletionCommand command, long actorId) {
    specialServices.lock(storeId);
    Order order = lockOrder(storeId, id, version, null, null, "注文が見つかりません: " + id).order();

    // 検証は台帳を触るより先に済ませる。撥ねる要求が仕訳を積んだ後だと、拒否の健全さがトランザクションの
    // 巻き戻しだけに掛かる（同一トランザクション内の後続の読みには積んだ仕訳が見えてしまう）。
    order.requireCompletable(version);

    var before = OrderAuditSnapshot.of(order);
    specialServices.requireProgress(storeId, order);
    var calculated =
        calculation.calculate(storeId, order, order.getCourse(), command.feeLines(), true);
    // 付与の基準と利用の上限は、ポイント利用の行を除いた総和で決める。利用の行を入れた後の合計は
    // ポイント控除後の請求額であり、それを基準にすると同じ会計がポイントを使うほど付与も減る。
    // 受注はまだ書き換えていないので、採用後の明細は試算の写しから読む。
    int chargeAmount = calculated.grantBasisAmount();

    int usePoints = command.usedPoints();
    CustomerMemberLink link = activeLink(storeId, order.getCustomerId()).orElse(null);
    Long memberId = link == null ? null : link.getMemberId();
    boolean previewed =
        calculation.wasPreviewed(
            storeId, "COMPLETE", id, version, actorId, command, command.confirmationToken());
    // 試算した時には会員だった受注の紐づけが外れた。内容の誤りではないので 409 で再試算へ差し戻す。
    if (memberId == null && usePoints > 0 && previewed) throw new OrderConfirmationConflict();
    calculated.requireRedeemable(usePoints, memberId != null);

    var now = Timestamps.now();
    var pointsPreview =
        orderPoints(
            memberId,
            link == null ? null : link.getMemberCode(),
            chargeAmount,
            usePoints,
            previewed);
    var completed = order.quoteCompletion(calculated, usePoints, pointsPreview.grantPoints(), now);
    calculation.verify(
        command.confirmationToken(),
        storeId,
        "COMPLETE",
        id,
        version,
        actorId,
        command,
        completed,
        pointsPreview);
    order.replaceStoreFeeLines(calculated.editableFeeLines());
    int granted = 0;
    String receiptToken = null;
    if (memberId != null) {
      granted =
          materializer
              .materialize(
                  memberId,
                  link.getMemberCode(),
                  id,
                  order.getStoreId(),
                  order.getBusinessDate(),
                  now,
                  actorId,
                  new AttributionMaterializer.Completion(chargeAmount, usePoints))
              .grantedPoints();
    } else {
      receiptToken = issueReceiptToken(id, chargeAmount);
    }

    if (granted != pointsPreview.grantPoints()
        || pointLedgerService.usageUnit() != pointsPreview.usageUnit()) {
      throw new OrderConfirmationConflict();
    }
    // ポイント利用は減算の明細行として内訳へ入る（台帳の減算仕訳と対になる記録）。合計はそのぶん下がる。
    order.completeWith(usePoints, granted, now);
    orderRepository.save(order);
    auditOrder(order, "ORDER_COMPLETED", actorId, before, null, null);
    // 生値がこの応答の外へ出る経路は無い（保存されるのはダイジェストだけ）。会員へ帰属した完了では null。
    return new OrderCompletionResult(receiptToken);
  }

  /**
   * 会員へ帰属しなかった完了に伝票トークンを発行し、生値を返す。顧客の有無は問わない — 顧客に着いていても関連の無い受注は 会員から見えず、事後帰属の対象になる。
   *
   * <p>付与予定額はこの時点の付与規則で確定して持つ。申領時点の設定を読むと、同じ会計が申領の早い遅いで別のポイントになる。 0
   * 円完了にも予定額0で発行する（申領の効果は来店の可視化に閉じる）。
   *
   * <p>保存するのはダイジェストだけで、生値はここから返る応答にしか現れない。
   */
  private String issueReceiptToken(String orderId, int totalFee) {
    ReceiptTokenGenerator.GeneratedToken generated = receiptTokenGenerator.generate();
    orderReceiptTokenRepository.save(
        OrderReceiptToken.issueFor(
            orderId,
            generated.digest(),
            pointLedgerService.previewGrant(totalFee),
            Timestamps.now()));
    return generated.raw();
  }

  @Transactional
  public OrderPreview previewCreate(
      Long storeId, OrderCreateCommand command, long actorId, boolean canManageCustomers) {
    specialServices.lock(storeId);
    calculation.requirePreviewInput(command.confirmationToken());
    if (command.receptionRoute() != null && !command.receptionRoute().isStoreSelectable())
      throw new ServiceException("受付経路に Web 申請は指定できません");
    nominatableCast
        .findForUpdate(storeId, command.castId())
        .orElseThrow(() -> new ServiceException(NOT_NOMINATABLE_MESSAGE));
    lockSelectedCustomer(storeId, command.customerSelection(), canManageCustomers);
    validateReplacement(storeId, command.replacementForOrderId());
    resolveReceptionist(storeId, command.receptionistId(), actorId);
    businessContactPermissions.validate(
        snapshot(command.contactSnapshot()), command.businessContactPermissions());
    var course = calculation.current(storeId, command.courseId(), false);
    var calculated =
        calculation.calculate(
            storeId,
            null,
            course,
            command.feeLines(),
            specialServices.select(
                storeId, null, command.castId(), command.specialServiceIds(), false),
            false);
    String customerId = resolveCustomer(storeId, command.customerSelection(), false);
    return calculation.preview(
        storeId,
        "CREATE",
        "",
        null,
        actorId,
        command,
        calculated,
        completionPoints(storeId, customerId, calculated, 0));
  }

  @Transactional
  public OrderPreview previewConfirmation(
      Long storeId,
      String id,
      long version,
      OrderApplicationConfirmationCommand command,
      long actorId,
      boolean canManageCustomers) {
    specialServices.lock(storeId);
    calculation.requirePreviewInput(command.confirmationToken());
    var application =
        orderApplicationRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("予約申請が見つかりません"));
    application.requireVersion(version);
    application.ensureDecidable(businessDateService.currentBusinessDate());
    if (command.castId() != null) {
      nominatableCast
          .findForUpdate(storeId, command.castId())
          .orElseThrow(() -> new ServiceException(NOT_NOMINATABLE_MESSAGE));
      if (!confirmedShiftLookupService.hasConfirmedShift(
          storeId, command.castId(), command.businessDate()))
        throw new ServiceException("確定シフトがありません");
    }
    validateCustomerChoice(storeId, application, command, canManageCustomers);
    if (command.receptionistId() != null) validateReceptionist(storeId, command.receptionistId());
    snapshot(command.contactSnapshot());
    var course = calculation.current(storeId, command.courseId(), false);
    var calculated =
        calculation.calculate(
            storeId,
            null,
            course,
            command.feeLines(),
            specialServices.select(
                storeId, null, command.castId(), command.specialServiceIds(), false),
            false);
    OrderPoints points;
    if (!application.isGuest() && application.getRequesterMemberId() != null) {
      points =
          orderPoints(
              application.getRequesterMemberId(),
              application.getRequesterMemberCode(),
              calculated.grantBasisAmount(),
              0,
              false);
    } else {
      String customerId =
          application.isGuest()
              ? resolveCustomer(storeId, command.customerSelection(), false)
              : null;
      points = completionPoints(storeId, customerId, calculated, 0);
    }
    return calculation.preview(
        storeId,
        "CONFIRM",
        id,
        version,
        actorId,
        command,
        calculated,
        points,
        guestConsent.previewImports(application, command));
  }

  private void validateUpdateAssignments(
      Long storeId,
      Order order,
      String castId,
      boolean nominatable,
      Long receptionistId,
      boolean confirmedInput) {
    // 指名・受付担当の検証は書き換えより先に済ませる。撥ねる要求が集約を触った後だと、拒否の健全さが
    // トランザクションの巻き戻しだけに掛かる（同一トランザクション内の後続の読みには変わった値が見えてしまう）。
    //
    // 必須性は契約ではなく受注の状態が決める。未設定のまま確定した受注（指名を外した
    // 会員申請、受付候補でない実行者が確定したもの）は未設定のまま他項目を直せなければならない一方、
    // 既に付いているものを省略で外せると、この汎用更新が指名解除・受付担当解除の裏口になる。
    if (receptionistId != null) {
      // 指名と同じく、縛るのは差し替えだけで据え置き（同じ受付担当の再送）は素通しする。この経路は
      // 受付担当の付いた受注に receptionist_id の再送を必須にしているため、無条件に適格を要求すると、
      // 受付担当が退職・権限剥奪・他店異動で適格でなくなった受注が備考・人数の修正もできなくなる。
      if (!receptionistId.equals(order.getReceptionistId())) {
        validateReceptionist(storeId, receptionistId);
      }
    } else if (order.getReceptionistId() != null) {
      throw new ServiceException("受付担当を外すことはできません。受付担当を指定してください");
    }
    if (castId != null) {
      if (!nominatable) throw eligibilityFailure(confirmedInput, NOT_NOMINATABLE_MESSAGE);
    } else if (order.getCastId() != null) {
      throw new ServiceException("指名を外すことはできません。キャストを指定してください");
    }
  }

  @Transactional
  public OrderPreview previewUpdate(
      Long storeId,
      String id,
      long version,
      OrderUpdateCommand command,
      long actorId,
      boolean canManageCustomers) {
    specialServices.lock(storeId);
    calculation.requirePreviewInput(command.confirmationToken());
    String castId =
        command.castId() == null || command.castId().isBlank() ? null : command.castId();
    var locked = lockOrder(storeId, id, version, castId, command.customerSelection(), "受注が見つかりません");
    var order = locked.order();
    order.requireVersion(version);
    order.requireEditable();
    validateUpdateAssignments(
        storeId, order, castId, locked.nominatable(), command.receptionistId(), false);
    validateEditableCustomer(order, command.customerSelection());
    businessContactPermissions.validate(
        command.contactSnapshot() == null
            ? order.getContactSnapshot()
            : snapshot(command.contactSnapshot()),
        command.businessContactPermissions());
    var course =
        command.courseId() == null
            ? order.getCourse()
            : calculation.current(storeId, command.courseId(), false);
    var calculated =
        calculation.calculate(
            storeId,
            order,
            course,
            command.feeLines(),
            specialServices.select(storeId, order, castId, command.specialServiceIds(), false),
            false);
    String customerId =
        command.customerSelection() != null
            ? resolveCustomer(
                storeId, requireSelectable(command.customerSelection(), canManageCustomers), false)
            : order.getCustomerId();
    return calculation.preview(
        storeId,
        "UPDATE",
        id,
        version,
        actorId,
        command,
        calculated,
        completionPoints(storeId, customerId, calculated, 0));
  }

  @Transactional
  public OrderPreview completionPreview(
      Long storeId, String id, long version, OrderCompletionCommand command, long actorId) {
    specialServices.lock(storeId);
    calculation.requirePreviewInput(command.confirmationToken());
    var order = lockOrder(storeId, id, version, null, null, "受注が見つかりません").order();
    order.requireCompletable(version);
    specialServices.requireProgress(storeId, order);
    var calculated =
        calculation.calculate(storeId, order, order.getCourse(), command.feeLines(), false);
    int usePoints = command.usedPoints();
    var link = activeLink(storeId, order.getCustomerId()).orElse(null);
    Long memberId = link == null ? null : link.getMemberId();
    calculated.requireRedeemable(usePoints, memberId != null);
    var points =
        orderPoints(
            memberId,
            link == null ? null : link.getMemberCode(),
            calculated.grantBasisAmount(),
            usePoints,
            false);
    var completed =
        order.quoteCompletion(calculated, usePoints, points.grantPoints(), Timestamps.now());
    return calculation.preview(
        storeId, "COMPLETE", id, version, actorId, command, completed, points);
  }

  private static ContactSnapshot snapshot(ContactSnapshotInput input) {
    return input == null ? ContactSnapshot.empty() : input.normalized();
  }

  private void validateEditableCustomer(Order order, CustomerSelection selection) {
    if (selection == null) return;
    selection.validate();
    if (order.getRequesterMemberCode() != null
        && (selection.mode() == CustomerSelection.Mode.NEW
            || !Objects.equals(order.getCustomerId(), selection.customerId())))
      throw new ServiceException("会員申請の顧客は変更できません");
  }

  private CustomerSelection requireSelectable(
      CustomerSelection selection, boolean canManageCustomers) {
    if (selection == null) throw new ServiceException("顧客の選択方法を指定してください");
    selection.validate();
    if (selection.mode() == CustomerSelection.Mode.NEW && !canManageCustomers)
      throw new AccessDeniedException("顧客の新規登録には顧客管理権限が必要です");
    return selection;
  }

  /**
   * 作成・確定で選んだ既存の顧客を、指名の在籍の後・再提供の元受注の前に待って押さえる（ADR 0016）。
   *
   * <p>統合済みの顧客はここで撥ね、握ったまま次の行を待たせない。判定は {@code isMerged} の別問い合わせで行う。
   */
  private void lockSelectedCustomer(
      Long storeId, CustomerSelection selection, boolean canManageCustomers) {
    if (requireSelectable(selection, canManageCustomers).mode() != CustomerSelection.Mode.EXISTING)
      return;
    customerRepository
        .findByIdAndStoreIdForUpdate(selection.customerId(), storeId)
        .orElseThrow(() -> new NotFoundException("顧客が見つかりません"));
    if (customerRepository.isMerged(storeId, selection.customerId()))
      throw new NotFoundException("顧客が見つかりません");
  }

  /** 受注に着ける顧客の ID。既存の顧客は先に押さえて確かめてある（{@link #lockSelectedCustomer}・{@link #lockOrder}）。 */
  private String resolveCustomer(Long storeId, CustomerSelection selection, boolean create) {
    return switch (selection.mode()) {
      case NONE -> null;
      case NEW ->
          create
              ? customerProvisioningService.createCustomer(
                  storeId, new NewCustomerInput(selection.newCustomer().name()))
              : null;
      case EXISTING -> selection.customerId();
    };
  }

  private record LockedOrder(Order order, boolean nominatable) {}

  /**
   * 既存の受注を、差し替える指名の在籍 → 顧客 → 受注の順に押さえる（順序とその理由は ADR 0016）。
   *
   * <p>押さえる先は受注をロックせずに読んで決める。読んだ版が要求と違えば何も押さえずに 412 で返し、押さえ終えた受注が 読んだ時と違う行を指していれば同じく 412
   * で返す。統合済みの顧客を握ったまま次の行は待たない。統合は受注の顧客を 版を進めて付け替えるので、いずれも読み直した版で送り直せば通る。
   */
  private LockedOrder lockOrder(
      Long storeId,
      String id,
      long version,
      String castId,
      CustomerSelection selection,
      String notFound) {
    var targets =
        orderRepository
            .findLockTargets(id, storeId)
            .orElseThrow(() -> new NotFoundException(notFound));
    if (!Objects.equals(targets.getVersion(), version)) throw Order.changedByAnotherOperation();
    if (selection != null) selection.validate();
    // 縛るのは新しく立てる指名と差し替えだけで、据え置き（同じ指名の再送）は在籍を問わない。指名者が
    // 在籍停止になった未完了の受注も、備考・人数の修正と完了への遷移はできなければならない。
    boolean nominatable =
        castId == null
            || castId.equals(targets.getCastId())
            || nominatableCast.findForUpdate(storeId, castId).isPresent();
    String current = targets.getCustomerId();
    String selected =
        selection != null && selection.mode() == CustomerSelection.Mode.EXISTING
            ? selection.customerId()
            : null;
    for (String customerId :
        Stream.of(current, selected).filter(Objects::nonNull).distinct().sorted().toList()) {
      boolean found =
          customerRepository.findByIdAndStoreIdForUpdate(customerId, storeId).isPresent();
      boolean merged = customerRepository.isMerged(storeId, customerId);
      // 選んだ顧客は、受注が今指している行と同じでも、この店舗の行でなければ通さない。
      if (customerId.equals(selected) && !found) {
        throw new NotFoundException("顧客が見つかりません");
      }
      if (merged) {
        if (customerId.equals(current)) throw Order.changedByAnotherOperation();
        throw new NotFoundException("顧客が見つかりません");
      }
    }
    Order order =
        orderRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException(notFound));
    if (!Objects.equals(order.getCustomerId(), current)
        || !Objects.equals(order.getCastId(), targets.getCastId())) {
      throw Order.changedByAnotherOperation();
    }
    return new LockedOrder(order, nominatable);
  }

  private OrderPoints completionPoints(
      Long storeId, String customerId, OrderQuote quote, int usePoints) {
    var link = activeLink(storeId, customerId).orElse(null);
    return orderPoints(
        link == null ? null : link.getMemberId(),
        link == null ? null : link.getMemberCode(),
        quote.grantBasisAmount(),
        usePoints,
        false);
  }

  /** 利用の可否は台帳が判じる。試算済みの要求で否なら、残高や単位が試算の後に変わったので 409 で再試算へ戻す。 */
  private OrderPoints orderPoints(
      Long memberId, String memberCode, int basis, int usePoints, boolean confirmed) {
    if (memberId == null) return OrderPoints.nonMember(pointLedgerService.usageUnit(), usePoints);
    var quote = pointLedgerService.quote(memberId, basis, usePoints);
    if (quote.rejection() != null) {
      if (confirmed) throw OrderConfirmationConflict.usePoints(quote.rejection());
      throw new ServiceException(quote.rejection());
    }
    return OrderPoints.member(memberCode, usePoints, quote);
  }

  /**
   * 会員は顧客の ACTIVE 関連だけから解決し、申請者の記録へは代替しない。削除済み会員の ID 欠落は未紐づけとして扱う。
   * この問い合わせ自体はロックを取らない。店舗が選んだ既存の顧客は、呼び手が先に押さえている（{@link #lockSelectedCustomer}・{@link #lockOrder}）。
   */
  private Optional<CustomerMemberLink> activeLink(Long storeId, String customerId) {
    if (customerId == null) {
      return Optional.empty();
    }
    return customerMemberLinkRepository.findByStoreIdAndCustomerIdAndStatus(
        storeId, customerId, LinkStatus.ACTIVE);
  }

  /**
   * 未完了（CONFIRMED / IN_SERVICE）の受注を理由付きで取消し、実行者・時刻を記録する。
   * 店舗・受注のロックで並行操作を直列化し、版を状態より先に照合する。読み直した上での二度目の取消は状態違反として拒否する（400）。
   */
  @Transactional
  public void cancel(Long storeId, String id, long version, String reason, long actorId) {
    specialServices.lock(storeId);
    Order order =
        orderRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("注文が見つかりません: " + id));
    order.requireVersion(version);
    var before = OrderAuditSnapshot.of(order);
    order.cancelWith(reason, actorId, Timestamps.now());
    orderRepository.save(order);
    auditOrder(order, "ORDER_CANCELLED", actorId, before, null, null);
  }

  /** 予約申請を謝絶する。理由は必須で、実行者と時刻を記録に残す（取消 ADR 0013 の先例）。確定後の取り消しは理由必須の取消操作（{@link #cancel}）に委ねる。 */
  @Transactional
  public void declineApplication(
      Long storeId, String id, long version, String reason, long actorId) {
    OrderApplication application =
        orderApplicationRepository
            .findByIdAndStoreId(id, storeId)
            .orElseThrow(() -> new NotFoundException("予約申請が見つかりません: " + id));
    application.requireVersion(version);
    var before = OrderAuditSnapshot.application(application);
    application.decline(
        reason, actorId, Timestamps.now(), businessDateService.currentBusinessDate());
    orderApplicationRepository.save(application);
    auditApplication(application, "ORDER_APPLICATION_DECLINED", actorId, before);
  }

  @Transactional
  public OrderDetail start(Long storeId, String id, long version, String reason, long actorId) {
    specialServices.lock(storeId);
    var order =
        orderRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("受注が見つかりません"));
    order.requireVersion(version);
    var before = OrderAuditSnapshot.of(order);
    order.start(reason, actorId, Timestamps.now());
    specialServices.requireProgress(storeId, order);
    orderRepository.saveAndFlush(order);
    auditOrder(order, "ORDER_STARTED", actorId, before, null, null);
    return queryService.toDetail(storeId, order);
  }

  private void auditOrder(
      Order order,
      String action,
      long actorId,
      OrderAuditSnapshot before,
      String sourceType,
      String sourceId) {
    orderRepository.flush();
    var after = OrderAuditSnapshot.of(order);
    businessAudit.record(
        actorId,
        order.getStoreId(),
        action,
        "ORDER",
        order.getId(),
        sourceType,
        sourceId,
        before == null ? Map.of() : before.values(),
        after.after(before));
  }

  private void auditApplication(
      OrderApplication application, String action, long actorId, Map<String, String> before) {
    orderApplicationRepository.flush();
    businessAudit.record(
        actorId,
        application.getStoreId(),
        action,
        "ORDER_APPLICATION",
        application.getId(),
        null,
        null,
        before,
        OrderAuditSnapshot.application(application));
  }

  private Optional<Long> eligibleReceptionistId(Long storeId, long actorId) {
    return receptionistEligibilityService.isEligible(actorId, storeId)
        ? Optional.of(actorId)
        : Optional.empty();
  }

  private void validateReceptionist(Long storeId, Long receptionistId) {
    if (!receptionistEligibilityService.isEligible(receptionistId, storeId)) {
      throw new NotFoundException("受付担当者が見つかりません: " + receptionistId);
    }
  }
}
