package com.kizuna.user.application;

import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.user.domain.Permission;
import com.kizuna.user.domain.PermissionCode;
import com.kizuna.user.domain.PermissionRepository;
import com.kizuna.user.domain.Role;
import com.kizuna.user.domain.RoleInUseException;
import com.kizuna.user.domain.RoleRepository;
import com.kizuna.user.domain.StaleRoleUpdateException;
import com.kizuna.user.domain.SystemRoleImmutableException;
import com.kizuna.user.domain.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ロール管理ユースケース（RBAC）。権限は目録（{@link Permission}）に実在するコードのみを受け付け、応答も id ではなくコードで返す — 権限目録は播種で固定される正本であり
 * API 面に id を露出しない。
 *
 * <p>既定ロールは改名・削除を拒否し（400）、授与中のロールの削除は 409 で拒否する。
 */
@Service
@RequiredArgsConstructor
public class RoleService {

  /** ROLE_MANAGE 保持者をゼロにしない守衛の母集団を定める権限コード。目録行そのものが守衛の直列化点でもある。 */
  private static final String ROLE_MANAGE = PermissionCode.ROLE_MANAGE.name();

  private final BusinessAudit businessAudit;
  private final RoleRepository roleRepository;
  private final PermissionRepository permissionRepository;
  private final UserRepository userRepository;
  private final RoleManageHolderGuard roleManageHolderGuard;
  private final CredentialOperations credentialOperations;

  /** 一覧は権限の個数だけを返す要約。権限コードの列挙が要るのは編集時のみで、それは {@link #get(Long)} が担う。 */
  @Transactional(readOnly = true)
  public List<RoleViews.Summary> list() {
    return roleRepository.findAllSummaries().stream()
        .map(
            summary ->
                new RoleViews.Summary(
                    summary.getId(),
                    summary.getName(),
                    Boolean.TRUE.equals(summary.getSystemRole()),
                    summary.getPermissionCount()))
        .toList();
  }

  @Transactional(readOnly = true)
  public RoleViews.Detail get(Long id) {
    Role role = roleRepository.findById(id).orElseThrow(() -> notFound(id));
    return toDetail(role, codesById(role.getPermissionIds()));
  }

  @Transactional
  public RoleViews.Detail create(long actorId, RoleCommand.Create command) {
    Map<Long, String> codesById = requirePermissions(command.permissions());
    Role role =
        Role.builder()
            .name(command.name())
            .systemRole(false)
            .permissionIds(codesById.keySet())
            .build();
    save(role);
    businessAudit.record(
        actorId,
        null,
        "ROLE_CREATED",
        "ROLE",
        role.getId().toString(),
        null,
        null,
        Map.of(),
        snapshot(role));
    return toDetail(role, codesById);
  }

  @Transactional
  public RoleViews.Detail update(long actorId, Long id, RoleCommand.Update command) {
    Map<Long, String> codesById = requirePermissions(command.permissions());
    // ロックはロール行から取る（順序は RoleRepository#findByIdForUpdate）。
    Role role = roleRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    // 陳腐化した編集フォームの提出は JPA の @Version では捕まらない（再読込後の正当な更新に見える）
    // ため、応答で往復させた version を明示比対して 409 で拒否する。
    if (!role.getVersion().equals(command.version())) {
      throw new StaleRoleUpdateException("他の管理者が更新しました。最新の内容を確認してください");
    }
    // 既定ロールも権限を編集できるので ROLE_MANAGE 保持者をゼロにしない検査から外さない。
    if (!command.permissions().contains(ROLE_MANAGE)
        && roleRepository.findIdsByPermissionCode(ROLE_MANAGE).contains(role.getId())) {
      roleManageHolderGuard.requireAfterRolePermissionRemoval(role.getId());
    }
    var before = snapshot(role);
    // 先の行ロックは PG では FOR NO KEY UPDATE。改名の保存は一意列の更新でそれを FOR UPDATE に上げ、
    // 外部キー検査の KEY SHARE を締め出すが、付与はその前の FOR SHARE で既に待っている。
    credentialOperations.replaceRolePermissions(role, codesById.keySet());
    role.rename(command.name());
    save(role);
    if (!before.equals(snapshot(role)))
      businessAudit.record(
          actorId,
          null,
          "ROLE_CHANGED",
          "ROLE",
          role.getId().toString(),
          null,
          null,
          before,
          snapshot(role));
    return toDetail(role, codesById);
  }

  @Transactional
  public void delete(long actorId, Long id) {
    Role role = roleRepository.findById(id).orElseThrow(() -> notFound(id));
    if (Boolean.TRUE.equals(role.getSystemRole())) {
      throw new SystemRoleImmutableException("平台既定ロールは削除できません");
    }
    if (userRepository.existsByRoleId(id)) {
      throw new RoleInUseException("授与中のロールは削除できません");
    }
    try {
      // 事前検証と削除の間に授与が割り込む競合は t_user_roles の RESTRICT が拾う。commit 時まで
      // 遅らせると 500 になるため、ここで flush して事前検証と同じ 409 へ揃える。
      roleRepository.delete(role);
      roleRepository.flush();
      businessAudit.record(
          actorId,
          null,
          "ROLE_DELETED",
          "ROLE",
          role.getId().toString(),
          null,
          null,
          snapshot(role),
          Map.of());
    } catch (DataIntegrityViolationException ex) {
      // 授与 FK 違反は全域ハンドラでは 409 にならない（一意違反のみが兜底の対象）ため、ここで写像する。
      // 授与 FK 以外の整合性違反は実装欠陥であり、握りつぶさず全域ハンドラの分類に委ねる。
      throw IntegrityViolations.translate(
          ex,
          Map.of(
              DbConstraint.FK_T_USER_ROLES_ROLE, () -> new RoleInUseException("授与中のロールは削除できません")));
    }
  }

  private static Map<String, String> snapshot(Role role) {
    return Map.of(
        "name", role.getName(), "permission_ids", BusinessAudit.ids(role.getPermissionIds()));
  }

  private static NotFoundException notFound(Long id) {
    return new NotFoundException("ロールが見つかりません: " + id);
  }

  /** 指定コードが全て権限目録に実在することを検証し、id→コードの対応を返す（応答組立にも使う）。 */
  private Map<Long, String> requirePermissions(Set<String> codes) {
    List<Permission> found = permissionRepository.findByCodeIn(codes);
    if (found.size() != codes.size()) {
      throw new ServiceException("指定された権限が存在しません");
    }
    return found.stream().collect(Collectors.toMap(Permission::getId, Permission::getCode));
  }

  /**
   * 名称の重複は逐次の作成・改名でも並行する競合でも一意制約が判定し、name 欄の重複へ写す。それ以外の整合性違反は実装欠陥であり（権限は事前検証済み）、
   * 握りつぶさず全域ハンドラの分類に委ねる。
   */
  private Role save(Role role) {
    return IntegrityViolations.translateOnFailure(
        () -> roleRepository.saveAndFlush(role),
        Map.of(
            DbConstraint.UQ_T_ROLES_NAME,
            () -> new DuplicateValueException("name", "このロール名は既に使われています")));
  }

  private Map<Long, String> codesById(Set<Long> permissionIds) {
    return permissionRepository.findAllById(permissionIds).stream()
        .collect(Collectors.toMap(Permission::getId, Permission::getCode));
  }

  private static RoleViews.Detail toDetail(Role role, Map<Long, String> codesById) {
    return new RoleViews.Detail(
        role.getId(),
        role.getName(),
        Boolean.TRUE.equals(role.getSystemRole()),
        role.getPermissionIds().stream().map(codesById::get).sorted().toList(),
        role.getVersion());
  }
}
