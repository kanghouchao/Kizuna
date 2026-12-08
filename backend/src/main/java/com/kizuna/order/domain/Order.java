package com.kizuna.order.domain;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "t_orders")
@Getter
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Order extends StoreScopedEntity {

  /** 完了処理が書くポイント利用の明細の名称。行の名称は写しなので、機構が起こす行では固定の一語を持つ。 */
  private static final String POINT_REDEMPTION_LINE_NAME = "ポイント利用";

  /** 店舗が起こす受注。すべての受注は確定で出生する（ADR 0017）。 */
  public static Order placedByStore(Long storeId, NewStoreOrder terms) {
    Order order =
        Order.builder()
            .replacementForOrderId(terms.replacementForOrderId())
            .businessDate(terms.businessDate())
            .arrivalScheduledStartTime(terms.arrivalScheduledStartTime())
            .arrivalScheduledEndTime(terms.arrivalScheduledEndTime())
            .locationAddress(terms.locationAddress())
            .locationBuilding(terms.locationBuilding())
            .pax(terms.pax())
            .receptionRoute(terms.receptionRoute())
            .carrier(terms.carrier())
            .acquisitionSource(terms.acquisition().source())
            .mediumId(terms.acquisition().mediumId())
            .remarks(terms.remarks())
            .castDriverMessage(terms.castDriverMessage())
            .status(OrderStatus.CONFIRMED)
            .build();
    order.setStoreId(storeId);
    return order;
  }

  /**
   * 予約申請の確定で生まれる受注。受付経路は申請の入口を写す。判定を会員コードのスナップショットで行うのは、会員行の削除で requesterMemberId
   * が欠落した会員申請をゲスト由来として記録しないため。
   */
  public static Order confirmedFrom(
      Long storeId, OrderApplication application, ConfirmedOrderDetails details) {
    Order order =
        Order.builder()
            .businessDate(details.businessDate())
            .arrivalScheduledStartTime(details.arrivalScheduledStartTime())
            .arrivalScheduledEndTime(details.arrivalScheduledEndTime())
            .pax(details.pax())
            .remarks(details.remarks())
            .acquisitionSource(details.acquisition().source())
            .mediumId(details.acquisition().mediumId())
            .status(OrderStatus.CONFIRMED)
            .receptionRoute(
                application.isGuest() ? ReceptionRoute.GUEST_WEB : ReceptionRoute.MEMBER_WEB)
            .requesterMemberId(application.getRequesterMemberId())
            .requesterMemberCode(application.getRequesterMemberCode())
            .requesterDeclaredName(application.getRequesterDeclaredName())
            .build();
    order.setStoreId(storeId);
    return order;
  }

  @Column(name = "receptionist_id")
  private Long receptionistId;

  @Column(name = "business_date", nullable = false)
  private LocalDate businessDate;

  @Column(name = "arrival_scheduled_start_time")
  private LocalTime arrivalScheduledStartTime;

  @Column(name = "arrival_scheduled_end_time")
  private LocalTime arrivalScheduledEndTime;

  @Column(name = "customer_id")
  private String customerId;

  /** 顧客台帳とは独立した受付時の写し。 */
  @Column(name = "contact_name")
  private String contactName;

  @Column(name = "contact_phone_number", length = 50)
  private String contactPhoneNumber;

  @Column(name = "contact_email", length = 254)
  private String contactEmail;

  @Column(name = "contact_line_id", length = 255)
  private String contactLineId;

  public ContactSnapshot getContactSnapshot() {
    return new ContactSnapshot(contactName, contactPhoneNumber, contactEmail, contactLineId);
  }

  @Column(name = "cast_id")
  private String castId;

  @Column(name = "pax")
  private Integer pax;

  @Embedded private OrderCourse course;

  @Column(name = "extension_minutes")
  private Integer extensionMinutes;

  @Column(name = "carrier")
  private String carrier;

  @Enumerated(EnumType.STRING)
  @Column(name = "acquisition_source")
  private AcquisitionSource acquisitionSource;

  @Column(name = "medium_id")
  private String mediumId;

  public OrderAcquisition getAcquisition() {
    return new OrderAcquisition(acquisitionSource, mediumId);
  }

  /**
   * 会計金額は有効な明細の帯符号総和。無効化後は原明細を保持し、システム専有行だけを有効額に含める。
   *
   * <p>列として持つのは一覧・集計が行を畳まずに読めるようにするためで、正本は行の側にある。
   */
  @Column(name = "total_fee", nullable = false)
  @Builder.Default
  private Integer totalFee = 0;

  /**
   * 受注金額の内訳。1 行＝種別＋名称の写し＋帯符号金額で、{@link #totalFee} はこの総和として導出される。
   *
   * <p>{@code nullable = false} は子側 INSERT に order_id を含めさせるための指定で、これが無いと NULL で挿入してから UPDATE
   * する経路になり NOT NULL 制約に触れる。
   *
   * <p>並びは永続化された行の id 順（＝行が起きた順）で、差し替え途中のメモリ上の並びは契約ではない。
   */
  @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
  @JoinColumn(name = "order_id", nullable = false)
  @OrderBy("id")
  @Getter(AccessLevel.NONE)
  @Builder.Default
  private List<OrderFeeLine> feeLines = new ArrayList<>();

  @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
  @JoinColumn(name = "order_id", nullable = false)
  @OrderBy("id")
  @Getter(AccessLevel.NONE)
  @Builder.Default
  private List<OrderSpecialService> specialServiceLines = new ArrayList<>();

  private OffsetDateTime startedAt;

  private OffsetDateTime completedAt;

  @Column(nullable = false)
  private boolean completionInvalidated;

  @Column(length = 64, updatable = false)
  private String replacementForOrderId;

  @Column(nullable = false)
  private int accruedRemuneration;

  private Long startedBy;
  private String startReason;

  public List<SpecialServiceSnapshot> getSpecialServices() {
    return specialServiceLines.stream().map(OrderSpecialService::getSnapshot).toList();
  }

  /** 採用候補の試算。利用と相殺を含む最終的な請求額を、集約の計算を通して値で返す。 */
  public OrderQuote calculateWith(
      OrderCourse nextCourse,
      List<SpecialServiceSnapshot> services,
      List<OrderFeeLineDraft> drafts) {
    Order scratch = scratch(getId());
    if (status == OrderStatus.COMPLETED) {
      feeLines.stream()
          .filter(line -> line.getKind().isSystemOwned())
          .map(line -> OrderFeeLine.of(line.getKind(), line.getName(), line.getAmount()))
          .forEach(scratch.feeLines::add);
    }
    scratch.adoptServices(nextCourse, services, drafts);
    if (status == OrderStatus.COMPLETED) {
      scratch.completeWith(0, autoGrantPoints == null ? 0 : autoGrantPoints, completedAt);
    }
    return scratch.toQuote();
  }

  /** まだ受注が無い段階の試算。 */
  public static OrderQuote calculateNewWith(
      OrderCourse nextCourse,
      List<SpecialServiceSnapshot> services,
      List<OrderFeeLineDraft> drafts) {
    Order scratch = scratch(null);
    scratch.adoptServices(nextCourse, services, drafts);
    return scratch.toQuote();
  }

  /** 採用済みの試算に、ポイント利用と自動付与を載せた完了の結果。 */
  public OrderQuote quoteCompletion(
      OrderQuote adopted, int usedPoints, int autoGrantPoints, OffsetDateTime at) {
    Order scratch = scratch(getId());
    scratch.adoptServices(adopted.course(), adopted.specialServices(), adopted.editableFeeLines());
    scratch.completeWith(usedPoints, autoGrantPoints, at);
    return scratch.toQuote();
  }

  // 計算のためだけの使い捨て。集約の外へは返さず、試算は値（OrderQuote）にして渡す。
  private static Order scratch(String id) {
    Order scratch = Order.builder().status(OrderStatus.CONFIRMED).build();
    scratch.setId(id);
    return scratch;
  }

  private OrderQuote toQuote() {
    return new OrderQuote(
        getId(),
        status,
        course,
        feeLines.stream().map(OrderFeeLineDraft::of).toList(),
        getSpecialServices(),
        totalFee,
        grantBasisAmount(),
        getTotalDurationMinutes(),
        getTotalRemuneration());
  }

  public void adoptServices(
      OrderCourse course, List<SpecialServiceSnapshot> services, List<OrderFeeLineDraft> drafts) {
    if (status.isTerminal()) throw new InvalidOrderFeeLineException("終端の内容は専用訂正で変更してください");
    replaceSpecialServices(services);
    adoptCourse(course, drafts);
  }

  private void replaceSpecialServices(List<SpecialServiceSnapshot> services) {
    if (services.stream().map(SpecialServiceSnapshot::serviceId).distinct().count()
        != services.size()) throw new InvalidOrderFeeLineException("同じ特殊サービスは一度だけ選択できます");
    var ids = services.stream().map(SpecialServiceSnapshot::serviceId).toList();
    specialServiceLines.removeIf(line -> !ids.contains(line.getSnapshot().serviceId()));
    for (var snapshot : services) {
      var existing =
          specialServiceLines.stream()
              .filter(line -> line.getSnapshot().serviceId().equals(snapshot.serviceId()))
              .findFirst();
      if (existing.isPresent()) existing.get().adopt(snapshot);
      else specialServiceLines.add(OrderSpecialService.of(getStoreId(), snapshot));
    }
  }

  public void correctServices(
      List<SpecialServiceSnapshot> services, OrderCorrectionCommand command) {
    if (status != OrderStatus.COMPLETED || completionInvalidated)
      throw new InvalidOrderCorrectionException("完了した受注だけが訂正できます");
    replaceSpecialServices(services);
    correct(command);
  }

  public void start(String reason, Long actorId, OffsetDateTime at) {
    if (status != OrderStatus.CONFIRMED)
      throw new IllegalOrderStateTransitionException(status, OrderStatus.IN_SERVICE);
    if (reason == null
        || reason.isBlank()
        || reason.length() > 500
        || actorId == null
        || at == null) throw new InvalidOrderFeeLineException("開始の理由・実行者・日時は必須です");
    startedAt = at;
    startedBy = actorId;
    startReason = reason;
    transitionTo(OrderStatus.IN_SERVICE);
  }

  /** 会計に伴い自動付与したポイント。完了処理でのみ確定する（台帳の加算仕訳と対になる記録）。 */
  @Column(name = "auto_grant_points")
  private Integer autoGrantPoints;

  @Column(name = "survey_status")
  private String surveyStatus;

  @Column(name = "location_address")
  private String locationAddress;

  @Column(name = "location_building")
  private String locationBuilding;

  @Column(name = "actual_arrival_time")
  private LocalTime actualArrivalTime;

  @Column(name = "actual_end_time")
  private LocalTime actualEndTime;

  @Column(name = "remarks")
  private String remarks;

  @Column(name = "cast_driver_message")
  private String castDriverMessage;

  @Enumerated(EnumType.STRING)
  @Column(name = "status")
  private OrderStatus status;

  @Enumerated(EnumType.STRING)
  @Column(name = "reception_route", length = 20)
  private ReceptionRoute receptionRoute;

  /** 取消の理由。取消の根拠そのものなので取消では必須で、取消していない受注では null。分類軸ではない（enum 化しない）。 */
  @Column(name = "cancelled_reason", length = 500)
  private String cancelledReason;

  /**
   * 取消を実行した操作者。書き込み時は必須だが、読み出しでは欠落しうる — 操作者の削除で FK が SET NULL になるためで、帰属記録の {@code invalidatedBy}
   * と同じ紀律である。
   */
  @Column(name = "cancelled_by")
  private Long cancelledBy;

  @Column(name = "cancelled_at")
  private OffsetDateTime cancelledAt;

  /** 申請した会員。予約申請（OrderApplication）の確定で生まれた受注だけが持ち、店舗が直接起こした受注では null。 */
  @Column(name = "requester_member_id")
  private Long requesterMemberId;

  /** 申請時点の会員コードのスナップショット。会員行が消えて requesterMemberId が欠落した後も申請者を読めるようにする。 */
  @Column(name = "requester_member_code", length = 20)
  private String requesterMemberCode;

  /**
   * 申請時に本人が店舗へ名乗った名前の写し（正本は申請行と、確定時の自動整備が起こした台帳行）。
   *
   * <p>店舗はグループ共通プロフィール（表示名・メール）へ到達しないため、店舗が知る名前は本人がその店舗へ名乗ると決めたこの名前だけになる。
   */
  @Column(name = "requester_declared_name")
  private String requesterDeclaredName;

  /** キャストを割り当てる（存在確認は application 層の責務）。 */
  public void assignCast(String castId) {
    this.castId = castId;
  }

  /** 受付担当者を割り当てる（存在確認は application 層の責務）。 */
  public void assignReceptionist(Long receptionistId) {
    this.receptionistId = receptionistId;
  }

  /** 顧客を紐付ける（存在確認・検索/作成は application 層の責務）。 */
  public void linkCustomer(String customerId) {
    this.customerId = customerId;
  }

  public void replaceContact(ContactSnapshot snapshot) {
    contactName = snapshot.name();
    contactPhoneNumber = snapshot.phoneNumber();
    contactEmail = snapshot.email();
    contactLineId = snapshot.lineId();
  }

  /** 部分更新コマンドを適用する。null のフィールドは変更しない。 */
  public void apply(OrderPatch patch) {
    if (patch.businessDate() != null) {
      this.businessDate = patch.businessDate();
    }
    if (patch.arrivalScheduledStartTime() != null) {
      this.arrivalScheduledStartTime = patch.arrivalScheduledStartTime();
    }
    if (patch.arrivalScheduledEndTime() != null) {
      this.arrivalScheduledEndTime = patch.arrivalScheduledEndTime();
    }
    if (patch.pax() != null) {
      this.pax = patch.pax();
    }
    if (patch.feeLines() != null) {
      replaceStoreFeeLines(patch.feeLines());
    }
    if (patch.locationAddress() != null) {
      this.locationAddress = patch.locationAddress();
    }
    if (patch.locationBuilding() != null) {
      this.locationBuilding = patch.locationBuilding();
    }
    if (patch.carrier() != null) {
      this.carrier = patch.carrier();
    }
    if (patch.acquisition() != null) {
      this.acquisitionSource = patch.acquisition().source();
      this.mediumId = patch.acquisition().mediumId();
    }
    if (patch.remarks() != null) {
      this.remarks = patch.remarks();
    }
    if (patch.castDriverMessage() != null) {
      this.castDriverMessage = patch.castDriverMessage();
    }
  }

  /**
   * この受注の明細行。差し替えは {@link #replaceStoreFeeLines} と {@link #completeWith} だけが行うため、読み手には変更できない写しを返す。
   */
  public List<OrderFeeLine> getFeeLines() {
    return List.copyOf(feeLines);
  }

  /**
   * 編集可能明細を置き換える。維持指定の行は同一性と採用条件を保持する。
   *
   * <p>システム専有の行（ポイント利用）は要求に含められず、既にある行はこの経路で消えない。台帳の減算仕訳と対で書かれた記録が 通常の編集で外れると、内訳と台帳が黙って食い違う。
   *
   * <p>基本コース料金の行名称は受注のコース名の写しから採る。行の側にも名前を名乗らせると、同じ受注が二つのコース名を主張する。
   */
  public void replaceStoreFeeLines(List<OrderFeeLineDraft> drafts) {
    // 列へ畳む前の long で判定する（畳みを long にする理由は recalculateTotalFee）
    if (swapStoreFeeLines(drafts) < 0) {
      throw new InvalidOrderFeeLineException("内訳の総和が負になっています。割引・調整の金額を見直してください");
    }
  }

  /** コースだけの変更では、他の編集可能明細とポイント利用行を保持する。 */
  public void adoptCourse(OrderCourse next, List<OrderFeeLineDraft> drafts) {
    if (status == null || status.isTerminal()) {
      throw new InvalidOrderFeeLineException("終端のコースは専用訂正で変更してください");
    }
    this.course = next;
    replaceStoreFeeLines(drafts == null ? editableFeeLines() : drafts);
  }

  public List<OrderFeeLineDraft> editableFeeLines() {
    return feeLines.stream()
        .filter(line -> line.getKind().isStoreEditable())
        .map(OrderFeeLineDraft::of)
        .toList();
  }

  private long swapStoreFeeLines(List<OrderFeeLineDraft> drafts) {
    if (course == null) throw new InvalidOrderFeeLineException("コースを選択してください");
    List<OrderFeeLine> replaced = new ArrayList<>();
    var ids = new HashSet<String>();
    var services = new HashSet<String>();
    for (OrderFeeLineDraft draft : drafts) {
      if (draft.kind() != null && !draft.kind().isStoreEditable()) {
        throw new InvalidOrderFeeLineException("コースとポイントの明細は直接変更できません");
      }
      OrderFeeLine line;
      if (draft.lineId() == null) {
        line = OrderFeeLine.from(draft);
        if (draft.kind() == OrderFeeLineKind.SURCHARGE) {
          var existing =
              feeLines.stream()
                  .filter(
                      item ->
                          item.getKind() == OrderFeeLineKind.SURCHARGE
                              && item.getAdoption()
                                  .serviceId()
                                  .equals(draft.adoption().serviceId()))
                  .findFirst()
                  .orElse(null);
          if (existing != null) {
            existing.reselectSurcharge(draft);
            line = existing;
          }
        }
      } else {
        if (!ids.add(draft.lineId())) throw new InvalidOrderFeeLineException("明細が重複しています");
        line =
            feeLines.stream()
                .filter(item -> draft.lineId().equals(item.getId()))
                .findFirst()
                .orElse(null);
        if (line == null) {
          line = OrderFeeLine.from(draft);
          line.setId(draft.lineId());
        }
      }
      if (line.getKind() == OrderFeeLineKind.SURCHARGE
          && !services.add(line.getAdoption().serviceId()))
        throw new InvalidOrderFeeLineException("同じ加算は一度だけ選択できます");
      line.attachStore(getStoreId());
      replaced.add(line);
    }
    var base =
        feeLines.stream()
            .filter(line -> line.getKind() == OrderFeeLineKind.BASE_COURSE)
            .findFirst()
            .orElse(null);
    if (base == null) {
      base = OrderFeeLine.course(course);
      base.attachStore(getStoreId());
      feeLines.add(base);
    } else {
      base.applyCourse(course);
    }
    feeLines.removeIf(line -> line.getKind().isStoreEditable() && !replaced.contains(line));
    var selected = getSpecialServices();
    feeLines.removeIf(
        line ->
            line.getKind() == OrderFeeLineKind.SPECIAL_SERVICE
                && selected.stream()
                    .noneMatch(item -> item.serviceId().equals(line.getServiceId())));
    for (var item : selected) {
      var existing =
          feeLines.stream()
              .filter(line -> item.serviceId().equals(line.getServiceId()))
              .findFirst();
      if (existing.isPresent()) existing.get().applySpecialService(item);
      else {
        var line = OrderFeeLine.specialService(item);
        line.attachStore(getStoreId());
        feeLines.add(line);
      }
    }
    for (var line : replaced) if (!feeLines.contains(line)) feeLines.add(line);
    return recalculateTotalFee();
  }

  @PrePersist
  void attachLineStores() {
    feeLines.forEach(line -> line.attachStore(getStoreId()));
  }

  public int getTotalRemuneration() {
    if (completionInvalidated) return 0;
    return checkedTotal(feeLines.stream().mapToLong(OrderFeeLine::getRemuneration).sum());
  }

  public int getTotalDurationMinutes() {
    return checkedTotal(
        (course == null ? 0L : course.durationMinutes())
            + (extensionMinutes == null ? 0L : extensionMinutes));
  }

  private static int checkedTotal(long value) {
    if (value < 0 || value > Integer.MAX_VALUE)
      throw new InvalidOrderFeeLineException("合計が扱える上限を超えています");
    return (int) value;
  }

  /**
   * 自動付与の基準になる金額 — ポイント利用を除いた明細の総和。
   *
   * <p>{@link #totalFee} はポイント利用の減算も含む「控除後の請求額」なので、そのまま基準にすると同じ会計が ポイントを使うほど付与も減る。付与の基準はこちらである（ADR
   * 0018）。
   */
  public int grantBasisAmount() {
    if (completionInvalidated) return 0;
    return feeLines.stream()
        .filter(line -> !line.getKind().isSystemOwned())
        .mapToInt(OrderFeeLine::getAmount)
        .sum();
  }

  /**
   * 合計を明細から取り直す。行を動かす経路はすべてここを通り、和と合計が食い違う状態を集約の外から作れないようにする。
   *
   * <p>積むのは long。int で畳むと 32 ビットの巻き戻りが起き、上限を超えた総和も列に収まらない負の総和も
   * 別の値に化けて呼出側の不変量を素通りする。列へ写すのは範囲に収まると決まった後だけで、 収まらない負は long
   * のまま返して呼出側の文言で撥ねさせる（拒否の巻き戻しはトランザクションが担う）。
   *
   * @return 取り直した総和（列へ畳む前の値）
   */
  private long recalculateTotalFee() {
    if (completionInvalidated) {
      accruedRemuneration = 0;
      totalFee = checkedTotal(systemLineTotal());
      return totalFee;
    }
    this.extensionMinutes =
        checkedTotal(
            feeLines.stream()
                .filter(line -> line.getKind() == OrderFeeLineKind.EXTENSION)
                .mapToLong(OrderFeeLine::getDurationMinutes)
                .sum());
    getTotalDurationMinutes();
    if (status == OrderStatus.COMPLETED) accruedRemuneration = getTotalRemuneration();
    else getTotalRemuneration();
    checkedTotal(
        feeLines.stream()
            .filter(
                line ->
                    !line.getKind().isDeduction()
                        && line.getKind() != OrderFeeLineKind.POINT_REDEMPTION_OFFSET)
            .mapToLong(OrderFeeLine::getAmount)
            .sum());
    long sum = feeLines.stream().mapToLong(OrderFeeLine::getAmount).sum();
    if (sum > Integer.MAX_VALUE) {
      throw new InvalidOrderFeeLineException("内訳の総和が扱える上限を超えています。金額を見直してください");
    }
    if (sum >= Integer.MIN_VALUE) {
      this.totalFee = (int) sum;
    }
    return sum;
  }

  /** 台帳が返した利用だけを相殺し、元利用と固定報酬を保持する。 */
  public void offsetPointRedemption(long restoredPoints) {
    if (status != OrderStatus.COMPLETED
        || feeLines.stream()
            .anyMatch(line -> line.getKind() == OrderFeeLineKind.POINT_REDEMPTION_OFFSET)) {
      throw new InvalidOrderFeeLineException("完了した受注の利用だけを一度相殺できます");
    }
    long used =
        -feeLines.stream()
            .filter(line -> line.getKind() == OrderFeeLineKind.POINT_REDEMPTION)
            .mapToLong(OrderFeeLine::getAmount)
            .sum();
    if (restoredPoints != used || restoredPoints < 0) {
      throw new InvalidOrderFeeLineException("台帳の返還量と受注の利用額が一致しません");
    }
    if (restoredPoints == 0) return;
    checkedTotal((long) totalFee + restoredPoints);
    var offset =
        OrderFeeLine.of(
            OrderFeeLineKind.POINT_REDEMPTION_OFFSET, "ポイント利用取消", checkedTotal(restoredPoints));
    offset.attachStore(getStoreId());
    feeLines.add(offset);
    recalculateTotalFee();
  }

  /** {@code If-Match} の版と現物を突き合わせる。ずれは 412 で、画面は受注を読み直してから送り直す。 */
  public void requireVersion(long expected) {
    if (getVersion() == null || getVersion() != expected) throw changedByAnotherOperation();
  }

  /** 画面が読んだ受注が、もう現況でない（版が進んだ・押さえる先が替わった）ことを表す。 */
  public static PreconditionFailedException changedByAnotherOperation() {
    return new PreconditionFailedException("この受注は別の操作者が更新しました。最新の内容を読み直してからやり直してください");
  }

  /** 完了後訂正の前提（完了済みかつ無効化されていない）。試算と訂正が副作用の前に同じ規則で撥ねるための検査だけを行う。 */
  public void requireCorrectable() {
    if (completionInvalidated) throw new InvalidOrderCorrectionException("無効化した受注は訂正できません");
    if (status != OrderStatus.COMPLETED)
      throw new InvalidOrderCorrectionException("完了した受注だけが訂正できます");
  }

  /** 完了前の編集の前提（終端でない）。入力の検証より先に撥ねるための検査だけを行う。 */
  public void requireEditable() {
    if (status == OrderStatus.CANCELLED) throw new InvalidOrderFeeLineException("取消済みの受注は編集できません");
    if (status == null || status.isTerminal())
      throw new InvalidOrderFeeLineException("終端の内容は専用訂正で変更してください");
  }

  /** ポイント巻き戻しの前提（完了済み）。台帳へ触る前に撥ねるための検査だけを行い、相殺済みの判定は台帳に委ねる。 */
  public void requirePointRollbackable() {
    if (status != OrderStatus.COMPLETED)
      throw new InvalidOrderFeeLineException("完了した受注の利用だけを一度相殺できます");
  }

  /** 伝票再発行の前提（完了済みかつ無効化されていない）。帰属の有無は別集約のため呼び手が見る。 */
  public void requireReceiptReissuable() {
    if (status != OrderStatus.COMPLETED)
      throw new InvalidOrderCorrectionException("完了していない受注に伝票は発行できません");
    if (completionInvalidated) throw new InvalidOrderCorrectionException("無効化した受注に伝票は発行できません");
  }

  /**
   * 完了の前提を台帳へ触る前に検査する。版の照合が状態の検査より先 — 別の操作者が終端化させた受注へ陳腐化した版で届く要求は 412 であり、400 で返すと画面が取り直しの契機を得られない。
   */
  public void requireCompletable(long version) {
    requireVersion(version);
    requireUnfinished();
  }

  /** ポイント利用の可否。会員へ紐づかない受注は使えず、上限は {@link #grantBasisAmount}。 */
  public void requireRedeemable(int usedPoints, boolean memberLinked) {
    requireRedeemable(grantBasisAmount(), usedPoints, memberLinked);
  }

  static void requireRedeemable(int grantBasis, int usedPoints, boolean memberLinked) {
    if (usedPoints > 0 && !memberLinked)
      throw new InvalidOrderFeeLineException("非会員の受注ではポイントを利用できません");
    requireWithin(grantBasis, usedPoints);
  }

  private void requireUnfinished() {
    if (status == null || status.isTerminal())
      throw new IllegalOrderStateTransitionException(status, OrderStatus.COMPLETED);
  }

  // 会計金額を超える利用は請求より大きい割引の仕訳になる。意図して減らすなら理由の付く手動調整の経路がある。
  private void requireWithinGrantBasis(int usedPoints) {
    requireWithin(grantBasisAmount(), usedPoints);
  }

  private static void requireWithin(int grantBasis, int usedPoints) {
    if (usedPoints < 0) throw new InvalidOrderFeeLineException("利用ポイントは 0 以上です");
    if (usedPoints > grantBasis) throw new InvalidOrderFeeLineException("利用ポイントは会計金額を超えられません");
  }

  /**
   * 会計を確定して未完了（CONFIRMED / IN_SERVICE）の受注を完了する。ポイント利用の明細と自動付与ポイントはこの経路でのみ確定する。
   *
   * <p>会計金額は引数で受けない — 合計は明細の総和として既に決まっている。利用ポイントは減算の明細行として内訳へ入り、
   * 合計はそのぶん下がる（ポイント控除後の請求額が合計になる）。利用の上限は {@link #grantBasisAmount} で、上限内なら合計は負にならない。
   *
   * <p>同一状態への静默冪等（{@link #transitionTo}）に委ねず、完了済みを明示的に撥ねる。完了は台帳記帳と不可分のため、
   * 二度目の呼出を黙って通すと同じ受注で付与・利用が二重に記帳される。
   */
  public void completeWith(int usedPoints, int autoGrantPoints, OffsetDateTime at) {
    requireUnfinished();
    requireWithinGrantBasis(usedPoints);
    if (usedPoints > 0) {
      var redemption =
          OrderFeeLine.of(
              OrderFeeLineKind.POINT_REDEMPTION, POINT_REDEMPTION_LINE_NAME, -usedPoints);
      redemption.attachStore(getStoreId());
      feeLines.add(redemption);
      recalculateTotalFee();
    }
    this.autoGrantPoints = autoGrantPoints;
    transitionTo(OrderStatus.COMPLETED);
    completedAt = at;
    accruedRemuneration = getTotalRemuneration();
  }

  /** 特殊サービスの拒否を受けた事実で行を更新済みにする（保存時の時刻は @PreUpdate が付ける）。 */
  public void noteSpecialServiceRejection() {
    touch();
  }

  /** 業務連絡の許可が記録された事実で行を更新済みにし、版を進める（許可だけの編集も古い画面からの上書きを拒む）。 */
  public void noteBusinessContactPermission() {
    touch();
  }

  public void invalidateCompletion() {
    if (status != OrderStatus.COMPLETED || completionInvalidated)
      throw new InvalidOrderCorrectionException("未無効化の完了した受注だけが無効化できます");
    if (systemLineTotal() < 0)
      throw new InvalidOrderCorrectionException(
          "ポイント救済担当者が利用取消を完了してから、無効化を再実行してください", Map.of("point_redemption", "ポイント利用取消後に再実行してください"));
    completionInvalidated = true;
    recalculateTotalFee();
  }

  private long systemLineTotal() {
    return feeLines.stream()
        .filter(line -> line.getKind().isSystemOwned())
        .mapToLong(OrderFeeLine::getAmount)
        .sum();
  }

  /** 完了済みの内容だけを訂正し、状態・完了時の付与・ポイント利用を保持する。 コースを先に適用し、基本料金の名称・金額を同じ快照から導出する。 */
  public void correct(OrderCorrectionCommand command) {
    if (status != OrderStatus.COMPLETED || completionInvalidated) {
      throw new InvalidOrderCorrectionException("完了した受注だけが訂正できます");
    }
    this.actualArrivalTime = command.actualArrivalTime();
    this.actualEndTime = command.actualEndTime();
    if (command.course() != null) this.course = command.course();
    // 総和が 0 以上という不変量は他の経路と同じだが、門は利用の行を動かせないため、下回った差を
    // 吸収する先が無いことまで伝える固有の文言を持つ（一般の差し替えは割引・調整を直せばよい）。
    // 撥ねた訂正の巻き戻しはトランザクションが担う（この時点で明細は既に差し替わっている）。
    if (swapStoreFeeLines(command.feeLines()) < 0) {
      throw new InvalidOrderFeeLineException("訂正後の請求額が利用ポイントを下回ります。ポイント利用の訂正はポイント機構で行ってください");
    }
  }

  /**
   * 未完了（CONFIRMED / IN_SERVICE）の受注を理由付きで取消す。未処理の予約申請は申請側の謝絶が受け持ち、 完了した受注は状態を戻さず内容だけを訂正する（{@link
   * #correct}。ADR 0019）。
   *
   * <p>二度目の取消は同一状態への静默冪等（{@link #transitionTo}）に委ねず明示的に撥ねる。通せば初回の理由と実行者が黙って上書きされ、理由を必須にした意味が消える。
   */
  public void cancelWith(String reason, Long actorId, OffsetDateTime at) {
    if (status == null || status.isTerminal()) {
      throw new IllegalOrderStateTransitionException(status, OrderStatus.CANCELLED);
    }
    if (reason == null || reason.isBlank()) {
      throw new InvalidOrderCancellationException("取消の理由は必須です");
    }
    if (actorId == null) {
      throw new InvalidOrderCancellationException("取消の実行者は必須です");
    }
    if (at == null) {
      throw new InvalidOrderCancellationException("取消の日時は必須です");
    }
    this.cancelledReason = reason;
    this.cancelledBy = actorId;
    this.cancelledAt = at;
    transitionTo(OrderStatus.CANCELLED);
  }

  /** 指定ステータスへ遷移する。同一ステータスへは冪等（何もしない）、不正な遷移はドメイン例外を投げる。 */
  private void transitionTo(OrderStatus target) {
    if (status == target) {
      return;
    }
    if (status == null || !status.canTransitionTo(target)) {
      throw new IllegalOrderStateTransitionException(status, target);
    }
    this.status = target;
  }

  @Override
  public String toString() {
    return "Order(id=" + getId() + ", businessDate=" + businessDate + ", status=" + status + ")";
  }
}
