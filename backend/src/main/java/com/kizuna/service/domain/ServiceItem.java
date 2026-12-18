package com.kizuna.service.domain;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "t_services")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ServiceItem extends StoreScopedEntity {
  @Embedded private ServiceTerms terms;

  @Column(nullable = false)
  private long revisionNumber = 1;

  @Column(nullable = false)
  private long termsVersion = 1;

  @Column(nullable = false)
  private boolean deleted;

  @Builder
  private ServiceItem(ServiceTerms terms) {
    this.terms = Objects.requireNonNull(terms);
  }

  public static ServiceItem create(Long storeId, ServiceTerms terms) {
    var item = ServiceItem.builder().terms(terms).build();
    item.setStoreId(storeId);
    return item;
  }

  public boolean replace(ServiceTerms next, long version) {
    requireEditable(version);
    if (terms.getKind() != next.getKind()) throw new ServiceException("サービス種別は変更できません");
    if (terms.equals(next)) return false;
    if (!Objects.equals(terms.getDurationMinutes(), next.getDurationMinutes())
        || terms.getChargeType() != next.getChargeType()
        || !terms.getPrice().equals(next.getPrice())
        || !terms.getRemuneration().equals(next.getRemuneration())) termsVersion++;
    terms = next;
    revisionNumber++;
    return true;
  }

  public void delete(long version) {
    requireEditable(version);
    deleted = true;
    revisionNumber++;
  }

  // 応答の version は改訂番号なので、JPA の @Version ではなくこれと比べる。
  // 保存済みの種別に依る条件の検証より先に呼べるよう公開する
  public void requireEditable(long version) {
    if (version != revisionNumber)
      throw new PreconditionFailedException("設定が変更されています。最新の内容を再取得して確認してください");
    if (deleted) throw new ConflictException("削除済みのサービスは変更できません");
  }
}
