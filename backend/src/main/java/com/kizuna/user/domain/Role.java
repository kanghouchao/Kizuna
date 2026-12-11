package com.kizuna.user.domain;

import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;

/**
 * ロール集約（RBAC）。権限（{@link Permission}）の束であり、担当店舗集合は持たない — 見える範囲はユーザー側の StoreScope が決める。ユーザーへの授与は
 * {@link User} 側がロール ID の集合で保持する（跨集約 ID 参照）。
 *
 * <p>既定ロール（{@code systemRole=true}）は播種で投入され、改名と削除を拒否する。権限は管理者が編集できる — 既定授与は初期値であって
 * 運用の正本ではない。利用者は自作ロールを API から自由に追加・改廃できる。
 *
 * <p>本ロールは Spring Security の {@code ROLE_*} authority（CAST / MEMBER の本人種別標識）とは別物である。ロール保持者の
 * authority は所持権限を {@code PERM_} 接頭辞で発行したものであり、ロール名は authority に現れない。
 */
@Entity
@Table(name = "t_roles")
@Getter
@NoArgsConstructor
public class Role extends BaseEntity {

  @Column(nullable = false, unique = true, length = 100)
  private String name;

  /** 既定ロール。true は改名と削除を拒否する（権限の編集は許す）。 */
  @Column(name = "is_system", nullable = false)
  private Boolean systemRole = false;

  // EAGER ElementCollection は既定ではロール 1 行ごとに個別 SELECT を発行する。一覧・ログイン等の
  // 複数ロール取得経路で行数分の副問い合わせが積み上がらないよう、@BatchSize で IN 句によるまとめ取得に切り替える。
  @ElementCollection(fetch = FetchType.EAGER)
  @CollectionTable(name = "t_role_permissions", joinColumns = @JoinColumn(name = "role_id"))
  @Column(name = "permission_id", nullable = false)
  @BatchSize(size = 25)
  private Set<Long> permissionIds = new HashSet<>();

  @Builder
  public Role(String name, Boolean systemRole, Set<Long> permissionIds) {
    validateName(name);
    validatePermissions(permissionIds);
    this.name = name;
    this.systemRole = systemRole != null && systemRole;
    this.permissionIds = new HashSet<>(permissionIds);
  }

  /** 変更できない view を返す。権限集合の変更は保持者の版を進める {@link #replacePermissions} だけに限る。 */
  public Set<Long> getPermissionIds() {
    return Collections.unmodifiableSet(permissionIds);
  }

  public void requireVersion(long expected) {
    if (!getVersion().equals(expected))
      throw new PreconditionFailedException("ロールが他の操作で更新されています。最新の状態を取得してやり直してください");
  }

  /** 名称を変更する。既定ロールは名称が播種の自然キーなので改名を拒否する（同じ名称の指定は変更ではない）。 */
  public void rename(String name) {
    validateName(name);
    if (name.equals(this.name)) {
      return;
    }
    if (Boolean.TRUE.equals(this.systemRole)) {
      throw new SystemRoleImmutableException("平台既定ロールは改名できません");
    }
    this.name = name;
  }

  /** 権限集合を置き換える。既定ロールも編集できる。保持者の版を進める操作と対にするため {@code CredentialOperations} だけが呼ぶ。 */
  public void replacePermissions(Set<Long> permissionIds) {
    validatePermissions(permissionIds);
    this.permissionIds = new HashSet<>(permissionIds);
  }

  private static void validateName(String name) {
    if (name == null || name.isBlank()) {
      throw new InvalidRoleException("ロールの名称は必須です");
    }
  }

  private static void validatePermissions(Set<Long> permissionIds) {
    if (permissionIds == null || permissionIds.isEmpty()) {
      throw new InvalidRoleException("ロールには少なくとも 1 つの権限が必要です");
    }
  }
}
