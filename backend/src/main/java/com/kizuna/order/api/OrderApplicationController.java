package com.kizuna.order.api;

import com.kizuna.customer.application.MemberCustomerConflictException;
import com.kizuna.order.api.dto.GuestContactConsentTextResponse;
import com.kizuna.order.api.dto.GuestOrderApplicationCreateRequest;
import com.kizuna.order.api.dto.GuestOrderApplicationResponse;
import com.kizuna.order.api.dto.OrderApplicationConfirmationRequest;
import com.kizuna.order.api.dto.OrderApplicationDeclineRequest;
import com.kizuna.order.api.dto.OrderApplicationDetailResponse;
import com.kizuna.order.api.dto.OrderApplicationResponse;
import com.kizuna.order.api.dto.OrderMapper;
import com.kizuna.order.api.dto.OrderPreviewResponse;
import com.kizuna.order.api.dto.OrderResponse;
import com.kizuna.order.application.GuestContactConsentText;
import com.kizuna.order.application.GuestOrderApplicationService;
import com.kizuna.order.application.OrderQueryService;
import com.kizuna.order.application.OrderService;
import com.kizuna.order.domain.OrderApplicationStatus;
import com.kizuna.order.infrastructure.GuestApplicationRateLimiter;
import com.kizuna.shared.exception.TooManyRequestsException;
import com.kizuna.shared.storescope.CurrentStore;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 店舗の予約受付箱。申請（OrderApplication）の一覧・確定・謝絶を受け持つ（ADR 0017）。 */
@RestController
@RequestMapping("/order-applications")
@RequiredArgsConstructor
public class OrderApplicationController {

  private final OrderService orderService;
  private final OrderQueryService orderQueryService;
  private final GuestOrderApplicationService guestOrderApplicationService;
  private final GuestApplicationRateLimiter guestApplicationRateLimiter;
  private final OrderMapper orderMapper;

  @GetMapping("/public/contact-consent")
  @PermitAll
  public GuestContactConsentTextResponse contactConsent() {
    return orderMapper.toResponse(GuestContactConsentText.current());
  }

  /**
   * 公開サイトからのゲスト予約申請を受け付ける。匿名で、店舗は公開サイトのサーバがドメインから解決して {@code X-Store-ID} で運ぶ。
   *
   * <p>流量制限はサービスのトランザクション境界の外で判定する。撥ねる要求のためにトランザクションを開けない。
   *
   * <p>応答は受付番号だけで、申請の内容は返さない — 送った本人だけが読めることを保証する手立てがこの経路には無い。
   */
  @PostMapping("/public")
  @PermitAll
  public ResponseEntity<GuestOrderApplicationResponse> requestAsGuest(
      @CurrentStore Long storeId,
      @Valid @RequestBody GuestOrderApplicationCreateRequest request,
      HttpServletRequest httpRequest) {
    if (!guestApplicationRateLimiter.tryConsume(storeId, originOf(httpRequest))) {
      throw new TooManyRequestsException("送信が続いたため受け付けられませんでした。しばらく時間をおいてからお試しください");
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            orderMapper.toResponse(
                guestOrderApplicationService.request(storeId, orderMapper.toCommand(request))));
  }

  /**
   * 流量を数える発信元。読むのは {@code X-Forwarded-For} の<b>末尾</b>で、手前の要素は client
   * が自由に書けるため、先頭を採ると計数の鍵を申請者側から選ばれる。
   *
   * <p>前提は「末尾を書くのは逆プロキシ自身」であること。この構成では traefik が {@code trustedIPs} 未設定のため不受信の対端に対しては
   * ヘッダを上書きし、設定した場合も直前の相手を末尾へ足す。バックエンドを逆プロキシの外へ晒すとこの前提が崩れる。
   */
  private static String originOf(HttpServletRequest request) {
    String forwarded = request.getHeader("X-Forwarded-For");
    if (forwarded == null || forwarded.isBlank()) {
      return request.getRemoteAddr();
    }
    String[] hops = forwarded.split(",");
    return hops[hops.length - 1].trim();
  }

  @GetMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE')")
  public OrderApplicationDetailResponse detail(
      @CurrentStore Long storeId, @PathVariable String id) {
    return orderMapper.toResponse(orderQueryService.applicationDetail(storeId, id));
  }

  /** 予約申請の一覧。状態の群を指定してページで辿る（受付箱は PENDING）。希望日の早い順（近い来店から処理する）。 */
  @GetMapping
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE')")
  public ResponseEntity<Page<OrderApplicationResponse>> list(
      @CurrentStore Long storeId,
      @RequestParam(name = "statuses") Set<OrderApplicationStatus> statuses,
      @PageableDefault(
              size = 20,
              sort = {"businessDate", "id"})
          Pageable pageable) {
    return ResponseEntity.ok(
        orderQueryService
            .listApplications(storeId, statuses, pageable)
            .map(orderMapper::toResponse));
  }

  /**
   * 予約申請を確定する — 確定内容で受注を CONFIRMED で生成し、申請行へ order_id を回写する。応答は生成された受注（201）。
   *
   * <p>同一会員の申請 2 件の並行確定は、遅い側が関連の部分一意索引に敗れる。取り直しは 1 度だけで、それでも敗れれば 409 に落ちる。
   *
   * <p>取り直しをトランザクション境界の外に置くのは（ADR 0007 と同じ紀律）、制約違反の時点で敗者のトランザクションが作廃されており、 内側で catch
   * しても勝者の関連を読み直せないため。
   */
  @PostMapping("/{id}/confirmation")
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE')")
  public ResponseEntity<OrderResponse> confirm(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody OrderApplicationConfirmationRequest request,
      Authentication authentication) {
    var command = orderMapper.toCommand(request);
    boolean canManageCustomers = CustomerManagementAuthority.held(authentication);
    try {
      return ResponseEntity.status(HttpStatus.CREATED)
          .body(
              orderMapper.toResponse(
                  orderService.confirmApplication(
                      storeId,
                      id,
                      version,
                      command,
                      JwtClaims.userIdOf(authentication),
                      canManageCustomers)));
    } catch (MemberCustomerConflictException ex) {
      return ResponseEntity.status(HttpStatus.CREATED)
          .body(
              orderMapper.toResponse(
                  orderService.confirmApplication(
                      storeId,
                      id,
                      version,
                      command,
                      JwtClaims.userIdOf(authentication),
                      canManageCustomers)));
    }
  }

  /** 予約申請を謝絶する。理由は必須で、実行者と時刻が記録に残る。確定後の取消は受注側の専用操作が受け持つ。 */
  @PostMapping("/{id}/refusal")
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE')")
  public ResponseEntity<Void> decline(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody OrderApplicationDeclineRequest request,
      Principal principal) {
    orderService.declineApplication(
        storeId, id, version, request.getReason(), JwtClaims.userIdOf(principal));
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{id}/confirmation-preview")
  @PreAuthorize("hasAuthority('PERM_ORDER_MANAGE')")
  public OrderPreviewResponse preview(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody OrderApplicationConfirmationRequest request,
      Authentication authentication) {
    return orderMapper.toPreviewResponse(
        orderService.previewConfirmation(
            storeId,
            id,
            version,
            orderMapper.toCommand(request),
            JwtClaims.userIdOf(authentication),
            CustomerManagementAuthority.held(authentication)));
  }
}
