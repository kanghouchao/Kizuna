package com.kizuna.cast.domain;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * キャストのカスタムフィールド定義（店舗別動的属性のスキーマ）。
 *
 * <p>key はプログラム識別子で店舗内一意・不変（コンストラクタ/ビルダーでのみ設定、setter も apply も持たない）。 label/displayOrder のみ {@link
 * CastFieldDefinitionPatch} で部分更新できる。
 */
@Entity
@Table(name = "t_cast_field_definitions")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CastFieldDefinition extends StoreScopedEntity {

  @Column(name = "key", nullable = false, updatable = false, length = 50)
  private String key;

  @Column(name = "label", nullable = false, length = 100)
  private String label;

  @Column(name = "display_order", nullable = false)
  private Integer displayOrder;

  @Column(name = "is_public", nullable = false, updatable = false)
  private Boolean isPublic;

  public void requireVersion(long expected) {
    if (!getVersion().equals(expected))
      throw new PreconditionFailedException("カスタムフィールド定義が他の操作で更新されています。最新の状態を取得してやり直してください");
  }

  /** 部分更新コマンドを適用する。null のフィールドは変更しない。key は不変（Patch に含まれない）。 */
  public void apply(CastFieldDefinitionPatch patch) {
    if (patch.isPublic() != null) {
      if (!this.isPublic.equals(patch.isPublic())) throw new ServiceException("公開区分は作成後に変更できません");
    }
    if (patch.label() != null) {
      this.label = patch.label();
    }
    if (patch.displayOrder() != null) {
      this.displayOrder = patch.displayOrder();
    }
  }
}
