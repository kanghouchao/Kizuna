package com.kizuna.user.application;

import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.validation.NameValues;
import com.kizuna.user.domain.InvalidRoleGrantException;
import com.kizuna.user.domain.InvalidStoreScopeException;
import com.kizuna.user.domain.Role;
import com.kizuna.user.domain.RoleRepository;
import com.kizuna.user.domain.StaleServiceIdentityUpdateException;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.query.EscapeCharacter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * サービスID（本人種別 SERVICE）の管理ユースケース。作成・一覧・授権変更・停止・再開を一つの面で扱う —
 * 作成が授権（ロール×店舗集合）を伴うため、授権を一切動かさないアカウント管理とは面ごと分ける（ADR 0025）。
 *
 * <p>付与できるのは自作ロールに限る。User はロール id しか持たず is_system を参照できない（跨集約）ため、 実体不変条件でなくこの授与口で拒む。
 */
@Service
@RequiredArgsConstructor
public class ServiceIdentityService {

  /** LIKE パターンのエスケープ規則。派生クエリが内部で使うものと同一で、手書きの cb.like にも同じ規則を適用する。 */
  private static final EscapeCharacter LIKE_ESCAPE = EscapeCharacter.DEFAULT;

  private final BusinessAudit businessAudit;
  private final CredentialOperations credentialOperations;
  private final UserRepository repository;
  private final RoleRepository roleRepository;

  @Transactional(readOnly = true)
  public Page<ServiceIdentityViews.Summary> list(String search, Pageable pageable) {
    Page<User> identities = repository.findAll(identitySpec(search), pageable);
    Map<Long, String> roleNames =
        roleNamesOf(
            identities.getContent().stream()
                .flatMap(user -> user.getRoleIds().stream())
                .collect(Collectors.toSet()));
    return identities.map(
        user ->
            new ServiceIdentityViews.Summary(
                user.getId(),
                user.getDisplayName(),
                user.getEnabled(),
                rolesOf(user, roleNames),
                new HashSet<>(user.getStoreIds())));
  }

  /**
   * 対象は本人種別 SERVICE の全行。検索語は表示名（用途名）への部分一致 — サービスIDは email を持たないため検索軸は表示名だけ。
   *
   * <p>null の条件は述語を生成しない（JPQL の ":param is null or ..." パターンは PostgreSQL の null パラメータ型推論で 500 になるため
   * Specification で組み立てる）。
   */
  private static Specification<User> identitySpec(String search) {
    return (root, query, cb) -> {
      List<Predicate> predicates = new ArrayList<>();
      predicates.add(cb.equal(root.get("userType"), UserType.SERVICE));
      if (search != null) {
        char escape = LIKE_ESCAPE.getEscapeCharacter();
        String pattern = "%" + LIKE_ESCAPE.escape(search.toLowerCase(Locale.ROOT)) + "%";
        predicates.add(cb.like(cb.lower(root.get("displayName")), pattern, escape));
      }
      return cb.and(predicates.toArray(new Predicate[0]));
    };
  }

  /** 1 件取得。編集中に競合（409）が起きたとき、一覧の現在ページに対象が居なくても最新の版を取り直せるようにするための経路。 */
  @Transactional(readOnly = true)
  public ServiceIdentityViews.Detail get(Long id) {
    User user = requireServiceIdentity(id);
    return toDetail(user, roleNamesOf(user.getRoleIds()));
  }

  @Transactional
  public ServiceIdentityViews.Detail create(long actorId, ServiceIdentityCommand.Create command) {
    // 前後の空白だけが違う用途名は見分けられないので、一意索引に同じ値として判定させる
    String displayName = NameValues.trimmed(command.displayName());
    if (displayName.isEmpty()) {
      throw new ServiceException("用途名を入力してください", Map.of("display_name", "用途名を入力してください"));
    }
    Map<Long, String> roleNames = requireCustomRoles(command.roleIds());
    User user =
        User.builder()
            .displayName(displayName)
            .enabled(true)
            .userType(UserType.SERVICE)
            .roleIds(command.roleIds())
            .storeIds(command.storeIds())
            .build();
    user = save(user);
    businessAudit.record(
        actorId,
        null,
        "SERVICE_ID_CREATED",
        "SERVICE_ID",
        user.getId().toString(),
        null,
        null,
        Map.of(),
        BusinessAudit.grants(user));
    return toDetail(user, roleNames);
  }

  /** 授権（ロール×店舗集合）だけを更新する。停止・再開は専用端点の領分で、この面は enabled を受け取らない。 */
  @Transactional
  public ServiceIdentityViews.Detail update(
      long actorId, Long id, ServiceIdentityCommand.UpdateGrants command) {
    Map<Long, String> roleNames = requireCustomRoles(command.roleIds());
    User user = requireServiceIdentity(id);
    // 陳腐化した編集フォームの提出は JPA の @Version では捕まらない（再読込後の正当な更新に見える）
    // ため、応答で往復させた version を明示比対して 409 で拒否する。
    if (!user.getVersion().equals(command.version())) {
      throw new StaleServiceIdentityUpdateException("他の管理者が更新しました。最新の内容を確認してください");
    }
    var before = BusinessAudit.grants(user);
    credentialOperations.reassignGrants(user, command.roleIds(), command.storeIds());
    user = save(user);
    if (!before.equals(BusinessAudit.grants(user)))
      businessAudit.record(
          actorId,
          null,
          "SERVICE_ID_GRANTS_CHANGED",
          "SERVICE_ID",
          user.getId().toString(),
          null,
          null,
          before,
          BusinessAudit.grants(user));
    return toDetail(user, roleNames);
  }

  /**
   * 停止する。既に停止済みでも 204 で受理する（冪等）。スタッフ停止と異なり権限目録の直列化点・失効イベント・自己停止検査を持たない —
   * サービスIDは対話ログインできず、失効させるセッションが無く、最後の管理権限保持者の母集団（ログインできる STAFF）にも入らない。
   */
  @Transactional
  public void suspend(long actorId, Long id) {
    User user = requireServiceIdentityForUpdate(id);
    var before = BusinessAudit.grants(user);
    boolean wasEnabled = user.getEnabled();
    credentialOperations.stop(user);
    if (wasEnabled) {
      repository.saveAndFlush(user);
      businessAudit.record(
          actorId,
          null,
          "SERVICE_ID_SUSPENDED",
          "SERVICE_ID",
          user.getId().toString(),
          null,
          null,
          before,
          BusinessAudit.grants(user));
    }
  }

  /** 再開する。既に有効でも 204 で受理する（冪等）。 */
  @Transactional
  public void resume(long actorId, Long id) {
    User user = requireServiceIdentityForUpdate(id);
    var before = BusinessAudit.grants(user);
    if (!user.getEnabled()) {
      user.resume();
      repository.saveAndFlush(user);
      businessAudit.record(
          actorId,
          null,
          "SERVICE_ID_RESUMED",
          "SERVICE_ID",
          user.getId().toString(),
          null,
          null,
          before,
          BusinessAudit.grants(user));
    }
  }

  /** 行使者が付与できるロール（自作ロール）の目録。付与可否の述語をサーバ側の単源に置き、前端に判定を複製させないための読み口である。 */
  @Transactional(readOnly = true)
  public List<RoleViews.Summary> grantableRoles() {
    return roleRepository.findAllSummaries().stream()
        .filter(summary -> !Boolean.TRUE.equals(summary.getSystemRole()))
        .map(
            summary ->
                new RoleViews.Summary(
                    summary.getId(), summary.getName(), false, summary.getPermissionCount()))
        .toList();
  }

  /** サービスID管理の対象行を取り出す。本人種別が SERVICE 以外の行は、存在しても対象外として「見つからない」に倒す — 人のアカウントの在否をこの面から列挙させない。 */
  private User requireServiceIdentity(Long id) {
    return requireService(repository.findById(id), id);
  }

  /**
   * 停止・再開用に行を押さえて取り出す。冪等 204 の約束を並行再送でも守るための行ロック — 素の読みだと両方が enabled を読んだ後に遅い側が版競合で 409
   * に化ける。事前検査で実体を読まずに最初から押さえる（読み後の昇格は版照合を伴う）。
   */
  private User requireServiceIdentityForUpdate(Long id) {
    return requireService(repository.findByIdForUpdate(id), id);
  }

  private static User requireService(Optional<User> row, Long id) {
    return row.filter(user -> user.getUserType() == UserType.SERVICE)
        .orElseThrow(() -> new NotFoundException("サービスIDが見つかりません: " + id));
  }

  /**
   * 付与するロールを押さえ（{@link RoleRepository#lockIdsForGrant}）、全て実在する自作ロールであることを検証して
   * id→名称の対応を返す（応答組立にも使う）。
   */
  private Map<Long, String> requireCustomRoles(Set<Long> roleIds) {
    roleRepository.lockIdsForGrant(roleIds);
    List<Role> roles = roleRepository.findAllById(roleIds);
    if (roles.size() != roleIds.size()) {
      throw new ServiceException("指定されたロールが存在しません");
    }
    if (roles.stream().anyMatch(role -> Boolean.TRUE.equals(role.getSystemRole()))) {
      throw new InvalidRoleGrantException("サービスIDにプラットフォーム既定ロールは付与できません");
    }
    return roles.stream().collect(Collectors.toMap(Role::getId, Role::getName));
  }

  /**
   * 保存時の整合性違反を制約名で分類する。表示名の重複は逐次の再送でも並行する競合でも一意索引が判定し、display_name 欄の重複へ写す。店舗 FK 違反（存在しない店舗
   * id）は店舗エラー、ロール FK 違反（requireCustomRoles 通過後の並行ロール削除）はロール不存在エラーへ変換する。それ以外は実装欠陥であり、全域ハンドラの分類に委ねる。
   */
  private User save(User user) {
    return IntegrityViolations.translateOnFailure(
        () -> repository.saveAndFlush(user),
        Map.of(
            DbConstraint.UQ_T_USERS_SERVICE_DISPLAY_NAME,
            () -> new DuplicateValueException("display_name", "この用途名は既に使われています"),
            DbConstraint.FK_T_USER_STORES_STORE,
            () -> new InvalidStoreScopeException("指定された店舗が存在しません"),
            DbConstraint.FK_T_USER_ROLES_ROLE,
            () -> new ServiceException("指定されたロールが存在しません")));
  }

  private static ServiceIdentityViews.Detail toDetail(User user, Map<Long, String> roleNames) {
    return new ServiceIdentityViews.Detail(
        user.getId(),
        user.getDisplayName(),
        user.getEnabled(),
        rolesOf(user, roleNames),
        new HashSet<>(user.getStoreIds()),
        user.getVersion());
  }

  private static List<RoleViews.Ref> rolesOf(User user, Map<Long, String> roleNames) {
    return user.getRoleIds().stream()
        .map(id -> new RoleViews.Ref(id, roleNames.get(id)))
        .sorted(RoleViews.Ref.ORDER)
        .toList();
  }

  private Map<Long, String> roleNamesOf(Set<Long> roleIds) {
    return roleRepository.findAllById(roleIds).stream()
        .collect(Collectors.toMap(Role::getId, Role::getName));
  }
}
