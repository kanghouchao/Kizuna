package com.kizuna.order.application;

import com.kizuna.customer.contact.GuestContactImport;
import com.kizuna.order.domain.Order;
import com.kizuna.order.domain.OrderCourse;
import com.kizuna.order.domain.OrderQuote;
import com.kizuna.order.domain.OrderStatus;
import com.kizuna.order.domain.SpecialServiceSnapshot;
import com.kizuna.service.application.OrderServiceCatalog;
import com.kizuna.service.application.OrderServiceTerms;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.Timestamps;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OrderCalculation {
  private final OrderServiceCatalog catalog;
  private final OrderConfirmation confirmation;
  private final OrderFeeLineSelection selection;
  private final OrderSpecialServices specialServices;

  public OrderCourse current(Long storeId, String courseId, boolean saving) {
    try {
      return snapshot(
          catalog.current(storeId, courseId, OrderServiceCatalog.SelectionKind.COURSE),
          "CURRENT_SETTING");
    } catch (NotFoundException ex) {
      if (saving) throw new OrderConfirmationConflict();
      throw ex;
    }
  }

  public OrderCourse historical(Long storeId, String revisionId) {
    return snapshot(
        catalog.historical(storeId, revisionId, OrderServiceCatalog.SelectionKind.COURSE),
        "HISTORICAL_CORRECTION");
  }

  private OrderCourse snapshot(OrderServiceTerms terms, String basis) {
    return new OrderCourse(
        terms.serviceId(),
        terms.revisionId(),
        terms.revisionNumber(),
        terms.name(),
        terms.durationMinutes(),
        terms.price(),
        terms.remuneration(),
        basis,
        Timestamps.now());
  }

  public OrderQuote calculate(
      Long storeId,
      Order original,
      OrderCourse course,
      List<OrderFeeLineInput> lines,
      boolean saving) {
    return calculate(
        storeId,
        original,
        course,
        lines,
        original == null ? List.of() : original.getSpecialServices(),
        saving);
  }

  public OrderQuote calculate(
      Long storeId,
      Order original,
      OrderCourse course,
      List<OrderFeeLineInput> lines,
      List<SpecialServiceSnapshot> specials,
      boolean saving) {
    var drafts =
        selection.resolve(
            storeId,
            original,
            lines,
            original != null && original.getStatus() == OrderStatus.COMPLETED,
            saving);
    return original == null
        ? Order.calculateNewWith(course, specials, drafts)
        : original.calculateWith(course, specials, drafts);
  }

  public OrderPreview preview(
      Long storeId,
      String operation,
      String id,
      Long version,
      long actorId,
      Object input,
      OrderQuote calculated,
      OrderPoints points) {
    return preview(storeId, operation, id, version, actorId, input, calculated, points, List.of());
  }

  public OrderPreview preview(
      Long storeId,
      String operation,
      String id,
      Long version,
      long actorId,
      Object input,
      OrderQuote calculated,
      OrderPoints points,
      List<GuestContactImport> contactImports) {
    var specials = specialServices.describe(storeId, calculated);
    var consent = OrderConsent.of(calculated, points, specials, contactImports);
    return new OrderPreview(
        confirmation.sign(storeId, operation, id, version, actorId, input, consent),
        calculated,
        points,
        specials,
        contactImports);
  }

  public void requirePreviewInput(String token) {
    if (token != null) throw new ServiceException("試算要求に確認値は指定できません");
  }

  public boolean wasPreviewed(
      Long storeId,
      String operation,
      String id,
      Long version,
      long actorId,
      Object input,
      String token) {
    return confirmation.wasPreviewed(storeId, operation, id, version, actorId, input, token);
  }

  public void verify(
      String token,
      Long storeId,
      String operation,
      String id,
      Long version,
      long actorId,
      Object input,
      OrderQuote calculated,
      OrderPoints points) {
    verify(token, storeId, operation, id, version, actorId, input, calculated, points, List.of());
  }

  /** 確定の照合。表示だけの値は組み立てず、同意した内容を計算し直して試算の確認値と突き合わせる。 */
  public void verify(
      String token,
      Long storeId,
      String operation,
      String id,
      Long version,
      long actorId,
      Object input,
      OrderQuote calculated,
      OrderPoints points,
      List<GuestContactImport> contactImports) {
    var consent =
        OrderConsent.of(
            calculated, points, specialServices.attention(storeId, calculated), contactImports);
    confirmation.verify(
        token, confirmation.sign(storeId, operation, id, version, actorId, input, consent));
  }
}
