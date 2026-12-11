package com.kizuna.storeprofile.domain;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.StoreScopedEntity;
import io.hypersistence.utils.hibernate.type.json.JsonBinaryType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.Type;

@Entity
@Table(name = "t_store_profiles")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
public class StoreProfile extends StoreScopedEntity {

  @Column(name = "template_key", length = 50)
  @Builder.Default
  private String templateKey = "default";

  @Column(name = "logo_url", length = 500)
  private String logoUrl;

  @Column(name = "banner_url", length = 500)
  private String bannerUrl;

  @Column(name = "mv_url", length = 500)
  private String mvUrl;

  @Column(name = "mv_type", length = 20)
  @Builder.Default
  private String mvType = "image";

  @Column(name = "description", columnDefinition = "TEXT")
  private String description;

  @Column(name = "catch_copy", columnDefinition = "TEXT")
  private String catchCopy;

  @Column(name = "address", length = 500)
  private String address;

  @Column(name = "phone", length = 50)
  private String phone;

  @Column(name = "business_hours", length = 500)
  private String businessHours;

  @Column(name = "access_note", length = 500)
  private String accessNote;

  @Column(name = "pricing_description", columnDefinition = "TEXT")
  private String pricingDescription;

  @Type(JsonBinaryType.class)
  @Column(name = "sns_links", columnDefinition = "jsonb")
  @Builder.Default
  private List<SnsLink> snsLinks = new ArrayList<>();

  @Type(JsonBinaryType.class)
  @Column(name = "partner_links", columnDefinition = "jsonb")
  @Builder.Default
  private List<PartnerLink> partnerLinks = new ArrayList<>();

  /**
   * 店舗用のデフォルト設定を生成する。
   *
   * <p>店舗登録から呼ばれ、store_id は登録した店舗の id を明示設定する。
   */
  public static StoreProfile createDefault(Long storeId) {
    StoreProfile profile =
        StoreProfile.builder()
            .templateKey("default")
            .mvType("image")
            .snsLinks(new ArrayList<>())
            .partnerLinks(new ArrayList<>())
            .build();
    profile.setStoreId(storeId);
    return profile;
  }

  public void requireVersion(long expected) {
    if (!getVersion().equals(expected))
      throw new PreconditionFailedException("店舗設定が他の操作で更新されています。最新の状態を取得してやり直してください");
  }

  /** 集合は中身を書き換えず写しで置き換える。更新前に読んだ集合は参照のまま比べられる。 */
  public void apply(StoreProfilePatch patch) {
    if (patch.templateKey() != null) templateKey = patch.templateKey();
    if (patch.logoUrl() != null) logoUrl = patch.logoUrl();
    if (patch.bannerUrl() != null) bannerUrl = patch.bannerUrl();
    if (patch.mvUrl() != null) mvUrl = patch.mvUrl();
    if (patch.mvType() != null) mvType = patch.mvType();
    if (patch.description() != null) description = patch.description();
    if (patch.catchCopy() != null) catchCopy = patch.catchCopy();
    if (patch.address() != null) address = patch.address();
    if (patch.phone() != null) phone = patch.phone();
    if (patch.businessHours() != null) businessHours = patch.businessHours();
    if (patch.accessNote() != null) accessNote = patch.accessNote();
    if (patch.pricingDescription() != null) pricingDescription = patch.pricingDescription();
    if (patch.snsLinks() != null) snsLinks = new ArrayList<>(patch.snsLinks());
    if (patch.partnerLinks() != null) partnerLinks = new ArrayList<>(patch.partnerLinks());
  }
}
