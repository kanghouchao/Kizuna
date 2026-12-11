package com.kizuna.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.user.domain.InvalidRoleGrantException;
import com.kizuna.user.domain.Role;
import com.kizuna.user.domain.RoleRepository;
import com.kizuna.user.domain.RoleSummary;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ServiceIdentityServiceTest {

  private static final long CUSTOM_ROLE = 20L;
  private static final long SYSTEM_ROLE = 21L;

  @Mock private BusinessAudit businessAudit;
  @Mock private UserRepository repository;

  @Mock private RoleRepository roleRepository;

  @Spy
  private CredentialOperations credentialOperations =
      new CredentialOperations(
          event -> {},
          mock(RoleManageHolderGuard.class),
          mock(UserRepository.class),
          mock(EntityManager.class));

  @InjectMocks private ServiceIdentityService service;

  @Captor private ArgumentCaptor<User> userCaptor;

  private Role role(long id, String name, boolean systemRole) {
    Role role = Role.builder().name(name).systemRole(systemRole).permissionIds(Set.of(1L)).build();
    role.setId(id);
    return role;
  }

  private User serviceIdentity(long id, Set<Long> roleIds) {
    User user =
        User.builder()
            .displayName("夜間バッチ")
            .enabled(true)
            .userType(UserType.SERVICE)
            .roleIds(roleIds)
            .storeIds(Set.of(1L))
            .build();
    user.setId(id);
    ReflectionTestUtils.setField(user, "version", 0L);
    return user;
  }

  private ServiceIdentityCommand.Create createCommand(Set<Long> roleIds) {
    return new ServiceIdentityCommand.Create("夜間バッチ", roleIds, Set.of(1L));
  }

  private ServiceIdentityCommand.UpdateGrants updateCommand(Set<Long> roleIds) {
    return new ServiceIdentityCommand.UpdateGrants(roleIds, Set.of(2L));
  }

  @Test
  @DisplayName("作成は資格情報なし・本人種別 SERVICE で永続化される")
  void create_persistsCredentialLessServiceIdentity() {
    when(roleRepository.findAllById(Set.of(CUSTOM_ROLE)))
        .thenReturn(List.of(role(CUSTOM_ROLE, "バッチ実行", false)));
    when(repository.saveAndFlush(userCaptor.capture()))
        .thenAnswer(
            invocation -> {
              User saved = invocation.getArgument(0);
              // 永続化で version 列が初期化される実挙動を模す。
              ReflectionTestUtils.setField(saved, "version", 0L);
              ReflectionTestUtils.setField(saved, "id", 100L);
              return saved;
            });

    ServiceIdentityViews.Detail res = service.create(9L, createCommand(Set.of(CUSTOM_ROLE)));

    User saved = userCaptor.getValue();
    var order = inOrder(roleRepository, repository);
    order.verify(roleRepository).lockIdsForGrant(Set.of(CUSTOM_ROLE));
    order.verify(repository).saveAndFlush(saved);
    assertThat(saved.getUserType()).isEqualTo(UserType.SERVICE);
    assertThat(saved.getEmail()).isNull();
    assertThat(saved.getPassword()).isNull();
    assertThat(saved.getEnabled()).isTrue();
    assertThat(saved.getRoleIds()).containsExactly(CUSTOM_ROLE);
    assertThat(res.displayName()).isEqualTo("夜間バッチ");
    assertThat(res.roles()).extracting(RoleViews.Ref::name).containsExactly("バッチ実行");
  }

  @Test
  @DisplayName("作成は用途名の前後の空白を全角もノーブレークスペースも含めて落として保存する")
  void create_dropsSurroundingWhitespaceOfTheDisplayName() {
    when(roleRepository.findAllById(Set.of(CUSTOM_ROLE)))
        .thenReturn(List.of(role(CUSTOM_ROLE, "バッチ実行", false)));
    when(repository.saveAndFlush(userCaptor.capture()))
        .thenAnswer(
            invocation -> {
              User saved = invocation.getArgument(0);
              ReflectionTestUtils.setField(saved, "version", 0L);
              ReflectionTestUtils.setField(saved, "id", 100L);
              return saved;
            });

    service.create(
        9L,
        new ServiceIdentityCommand.Create(
            "\u00A0\u3000夜間バッチ \u00A0", Set.of(CUSTOM_ROLE), Set.of(1L)));

    assertThat(userCaptor.getValue().getDisplayName()).isEqualTo("夜間バッチ");
  }

  @Test
  @DisplayName("空白を落とすと何も残らない用途名の作成は 400 で、details に display_name を載せる")
  void create_rejectsADisplayNameOfOnlyWhitespace() {
    assertThatThrownBy(
            () ->
                service.create(
                    9L,
                    new ServiceIdentityCommand.Create(
                        "\u00A0\u00A0", Set.of(CUSTOM_ROLE), Set.of(1L))))
        .isInstanceOfSatisfying(
            ServiceException.class, e -> assertThat(e.details()).containsOnlyKeys("display_name"));
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("既定ロール（is_system）を載せた作成は 400 で拒絶される")
  void create_rejectsSystemRoleGrant() {
    // 名称でなく is_system フラグの実体で判定していることを固定する — 既定ロールと同名でない行でも拒む。
    when(roleRepository.findAllById(Set.of(CUSTOM_ROLE, SYSTEM_ROLE)))
        .thenReturn(List.of(role(CUSTOM_ROLE, "バッチ実行", false), role(SYSTEM_ROLE, "任意の名称", true)));

    assertThatThrownBy(() -> service.create(9L, createCommand(Set.of(CUSTOM_ROLE, SYSTEM_ROLE))))
        .isInstanceOf(InvalidRoleGrantException.class);
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("実在しないロールを載せた作成は 400 で拒絶される")
  void create_rejectsUnknownRole() {
    when(roleRepository.findAllById(Set.of(CUSTOM_ROLE, 99L)))
        .thenReturn(List.of(role(CUSTOM_ROLE, "バッチ実行", false)));

    assertThatThrownBy(() -> service.create(9L, createCommand(Set.of(CUSTOM_ROLE, 99L))))
        .isInstanceOf(ServiceException.class);
  }

  @Test
  @DisplayName("授権変更はロール×店舗集合を再割当てする")
  void update_reassignsGrants() {
    when(roleRepository.findAllById(Set.of(CUSTOM_ROLE)))
        .thenReturn(List.of(role(CUSTOM_ROLE, "バッチ実行", false)));
    User existing = serviceIdentity(5L, Set.of(CUSTOM_ROLE));
    when(repository.findById(5L)).thenReturn(Optional.of(existing));
    when(repository.saveAndFlush(existing)).thenReturn(existing);

    ServiceIdentityViews.Detail res =
        service.update(9L, 5L, 0L, updateCommand(Set.of(CUSTOM_ROLE)));

    assertThat(existing.getStoreIds()).containsExactly(2L);
    assertThat(res.storeIds()).containsExactly(2L);
    var order = inOrder(roleRepository, repository);
    order.verify(roleRepository).lockIdsForGrant(Set.of(CUSTOM_ROLE));
    order.verify(repository).saveAndFlush(existing);
  }

  @Test
  @DisplayName("既定ロール（is_system）を載せた授権変更は 400 で拒絶される")
  void update_rejectsSystemRoleGrant() {
    when(repository.findById(5L)).thenReturn(Optional.of(serviceIdentity(5L, Set.of(CUSTOM_ROLE))));
    when(roleRepository.findAllById(Set.of(SYSTEM_ROLE)))
        .thenReturn(List.of(role(SYSTEM_ROLE, "任意の名称", true)));

    assertThatThrownBy(() -> service.update(9L, 5L, 0L, updateCommand(Set.of(SYSTEM_ROLE))))
        .isInstanceOf(InvalidRoleGrantException.class);
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("古い版の授権変更はロールの検査より先に 412 で拒絶され、ロールを押さえない")
  void update_staleVersion_isAPreconditionFailureBeforeTheRoleCheck() {
    when(repository.findById(5L)).thenReturn(Optional.of(serviceIdentity(5L, Set.of(CUSTOM_ROLE))));

    assertThatThrownBy(() -> service.update(9L, 5L, 1L, updateCommand(Set.of(SYSTEM_ROLE))))
        .isInstanceOf(PreconditionFailedException.class);
    verifyNoInteractions(roleRepository);
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("本人種別 SERVICE 以外の行は存在しても「見つからない」に倒す")
  void update_nonServiceTarget_isNotFound() {
    User staff =
        User.builder()
            .email("staff@kizuna.test")
            .password("hash")
            .displayName("職員")
            .enabled(true)
            .userType(UserType.STAFF)
            .roleIds(Set.of(CUSTOM_ROLE))
            .storeIds(Set.of())
            .build();
    when(repository.findById(6L)).thenReturn(Optional.of(staff));

    assertThatThrownBy(() -> service.update(9L, 6L, 0L, updateCommand(Set.of(SYSTEM_ROLE))))
        .isInstanceOf(NotFoundException.class);
    verifyNoInteractions(roleRepository);
  }

  // 停止・再開は素の findById でなく行ロック付きの読みを使い、版はその行で照合する。
  // 素の読みへ退行すると下のスタブに当たらず NotFound になり、両テストが赤くなる。
  @Test
  @DisplayName("停止は行を押さえて enabled=false へ落とし、停止済みへの再送は何も書かない（冪等）")
  void suspend_isIdempotent() {
    User existing = serviceIdentity(5L, Set.of(CUSTOM_ROLE));
    when(repository.findByIdForUpdate(5L)).thenReturn(Optional.of(existing));
    when(repository.saveAndFlush(existing)).thenReturn(existing);

    service.suspend(9L, 5L, 0L);
    assertThat(existing.getEnabled()).isFalse();

    service.suspend(9L, 5L, 0L);
    verify(credentialOperations, times(2)).stop(existing);
    verify(repository).saveAndFlush(existing);
  }

  @Test
  @DisplayName("再開は行を押さえて enabled=true へ戻し、有効への再送は何も書かない（冪等）")
  void resume_isIdempotent() {
    User existing = serviceIdentity(5L, Set.of(CUSTOM_ROLE));
    existing.stop();
    when(repository.findByIdForUpdate(5L)).thenReturn(Optional.of(existing));
    when(repository.saveAndFlush(existing)).thenReturn(existing);

    service.resume(9L, 5L, 0L);
    assertThat(existing.getEnabled()).isTrue();

    service.resume(9L, 5L, 0L);
    verify(repository).saveAndFlush(existing);
  }

  @Test
  @DisplayName("停止・再開は押さえた行の版を照合し、古ければ 412 で何も書かない")
  void suspendAndResume_compareTheVersionOfTheLockedRow() {
    User existing = serviceIdentity(5L, Set.of(CUSTOM_ROLE));
    ReflectionTestUtils.setField(existing, "version", 4L);
    when(repository.findByIdForUpdate(5L)).thenReturn(Optional.of(existing));

    assertThatThrownBy(() -> service.suspend(9L, 5L, 3L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.resume(9L, 5L, 3L))
        .isInstanceOf(PreconditionFailedException.class);
    verifyNoInteractions(credentialOperations);
    verify(repository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("付与可能ロールの読み口は既定ロールを含まない")
  void grantableRoles_excludeSystemRoles() {
    when(roleRepository.findAllSummaries())
        .thenReturn(List.of(summary(1L, "HQ管理者", true), summary(2L, "バッチ実行", false)));

    List<RoleViews.Summary> roles = service.grantableRoles();

    assertThat(roles)
        .extracting(RoleViews.Summary::name)
        .containsExactly("バッチ実行")
        .doesNotContain("HQ管理者");
  }

  private static RoleSummary summary(long id, String name, boolean systemRole) {
    return new RoleSummary() {
      @Override
      public Long getId() {
        return id;
      }

      @Override
      public String getName() {
        return name;
      }

      @Override
      public Boolean getSystemRole() {
        return systemRole;
      }

      @Override
      public long getPermissionCount() {
        return 1L;
      }

      @Override
      public Long getVersion() {
        return 0L;
      }
    };
  }
}
