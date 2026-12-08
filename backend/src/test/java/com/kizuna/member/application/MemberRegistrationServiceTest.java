package com.kizuna.member.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.member.domain.Member;
import com.kizuna.member.domain.MemberRepository;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DuplicateValueException;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class MemberRegistrationServiceTest {
  private static final String DUPLICATE_EMAIL = "このメールアドレスは既に登録されています。ログインしてご利用ください";

  @Mock private UserRepository userRepository;
  @Mock private MemberRepository memberRepository;
  @Mock private PasswordEncoder passwordEncoder;
  @Mock private EmailVerificationMail emailVerificationMail;

  @InjectMocks private MemberRegistrationService service;

  private MemberRegistrationCommand request() {
    return new MemberRegistrationCommand("member@example.com", "password123", "会員 花子");
  }

  private User savedUser(long id) {
    User user =
        User.builder()
            .email("member@example.com")
            .password("encoded")
            .displayName("会員 花子")
            .enabled(true)
            .userType(UserType.MEMBER)
            .storeIds(Set.of())
            .build();
    user.setId(id);
    return user;
  }

  @Test
  @DisplayName("登録は MEMBER 身分（ロールなし・紐づけ店舗なし）と数字 12 桁の会員コード付き会員を作成する")
  void registerCreatesMemberIdentityAndMemberWithCode() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(passwordEncoder.encode("password123")).thenReturn("encoded");
    ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
    when(userRepository.saveAndFlush(userCaptor.capture())).thenReturn(savedUser(10L));
    when(memberRepository.existsByMemberCode(anyString())).thenReturn(false);
    ArgumentCaptor<Member> memberCaptor = ArgumentCaptor.forClass(Member.class);
    when(memberRepository.save(memberCaptor.capture()))
        .thenAnswer(invocation -> invocation.getArgument(0));

    String memberCode = service.register(request());

    User user = userCaptor.getValue();
    assertThat(user.getUserType()).isEqualTo(UserType.MEMBER);
    assertThat(user.getRoleIds()).isEmpty();
    assertThat(user.getStoreIds()).isEmpty();
    assertThat(user.getPassword()).isEqualTo("encoded");
    Member member = memberCaptor.getValue();
    assertThat(member.getUserId()).isEqualTo(10L);
    assertThat(member.getMemberCode()).matches("\\d{12}");
    assertThat(memberCode).isEqualTo(member.getMemberCode());
    verify(emailVerificationMail).issue(argThat(saved -> saved.getId() == 10L));
  }

  @Test
  @DisplayName("既存 email の登録は email 欄の重複で拒否し、身分・会員とも作成しない")
  void registerRejectsADuplicateOfTheEmailField() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.of(savedUser(10L)));

    assertThatThrownBy(() -> service.register(request()))
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("email", DUPLICATE_EMAIL)))
        .hasMessage(DUPLICATE_EMAIL);

    verify(userRepository, never()).saveAndFlush(any());
    verify(memberRepository, never()).save(any());
    verify(emailVerificationMail, never()).issue(any());
  }

  @Test
  @DisplayName("並行登録の一意制約違反（事前チェック通過後）は同じ email 欄の重複に写像する")
  void registerMapsEmailConstraintViolationToTheSameDuplicate() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(passwordEncoder.encode("password123")).thenReturn("encoded");
    when(userRepository.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "save failed",
                new ConstraintViolationException(
                    "save failed",
                    new SQLException("duplicate key value violates unique constraint"),
                    "uq_t_users_email")));

    assertThatThrownBy(() -> service.register(request()))
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("email", DUPLICATE_EMAIL)))
        .hasMessage(DUPLICATE_EMAIL);

    verify(memberRepository, never()).save(any());
  }

  @Test
  @DisplayName("LINE 登録は MEMBER 身分に LINE ユーザー ID を持たせ、推測不能な乱数パスワードで作成する")
  void registerWithLineCreatesMemberIdentityWithLineUserId() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(userRepository.existsByLineUserId("U-line-1")).thenReturn(false);
    when(passwordEncoder.encode(anyString())).thenReturn("encoded-random");
    ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
    when(userRepository.saveAndFlush(userCaptor.capture())).thenReturn(savedUser(10L));
    when(memberRepository.existsByMemberCode(anyString())).thenReturn(false);
    ArgumentCaptor<Member> memberCaptor = ArgumentCaptor.forClass(Member.class);
    when(memberRepository.saveAndFlush(memberCaptor.capture()))
        .thenAnswer(invocation -> invocation.getArgument(0));

    service.registerWithLine("member@example.com", "会員 花子", "U-line-1");

    User user = userCaptor.getValue();
    assertThat(user.getUserType()).isEqualTo(UserType.MEMBER);
    assertThat(user.getLineUserId()).isEqualTo("U-line-1");
    assertThat(user.getStoreIds()).isEmpty();
    assertThat(memberCaptor.getValue().getMemberCode()).matches("\\d{12}");
    // 平文パスワードは利用者が知り得ない乱数（パスワードログイン経路を持たせない）。
    ArgumentCaptor<String> rawPassword = ArgumentCaptor.forClass(String.class);
    verify(passwordEncoder).encode(rawPassword.capture());
    assertThat(rawPassword.getValue()).hasSizeGreaterThanOrEqualTo(32);
    verify(emailVerificationMail).issue(argThat(saved -> saved.getId() == 10L));
  }

  @Test
  @DisplayName("LINE 登録の重複 email は email 欄の重複で拒否する")
  void registerWithLineRejectsADuplicateOfTheEmailField() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.of(savedUser(10L)));

    assertThatThrownBy(() -> service.registerWithLine("member@example.com", "会員 花子", "U-line-1"))
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("email", DUPLICATE_EMAIL)))
        .hasMessage(DUPLICATE_EMAIL);

    verify(userRepository, never()).saveAndFlush(any());
    verify(memberRepository, never()).save(any());
  }

  @Test
  @DisplayName("既に連携済みの LINE ユーザー ID での登録は欄を名指さない 409 で拒否する")
  void registerWithLineRejectsAlreadyLinkedLineUser() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(userRepository.existsByLineUserId("U-line-1")).thenReturn(true);

    assertThatThrownBy(() -> service.registerWithLine("member@example.com", "会員 花子", "U-line-1"))
        .isExactlyInstanceOf(ConflictException.class)
        .satisfies(e -> assertThat(((ConflictException) e).details()).isEmpty());

    verify(userRepository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("並行 LINE 登録の LINE ユーザー ID 一意制約違反は 409 系例外へ写像する（生の 500 にしない）")
  void registerWithLineMapsLineUserConstraintViolationToConflict() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(userRepository.existsByLineUserId("U-line-1")).thenReturn(false);
    when(passwordEncoder.encode(anyString())).thenReturn("encoded-random");
    when(userRepository.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "save failed",
                new ConstraintViolationException(
                    "save failed",
                    new SQLException("duplicate key value violates unique constraint"),
                    "uq_t_users_line_user_id")));

    assertThatThrownBy(() -> service.registerWithLine("member@example.com", "会員 花子", "U-line-1"))
        .isExactlyInstanceOf(ConflictException.class)
        .satisfies(e -> assertThat(((ConflictException) e).details()).isEmpty());

    verify(memberRepository, never()).save(any());
  }

  @Test
  @DisplayName("並行 LINE 登録の email 一意制約違反も同じ email 欄の重複へ写像する")
  void registerWithLineMapsEmailConstraintViolationToTheSameDuplicate() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(userRepository.existsByLineUserId("U-line-1")).thenReturn(false);
    when(passwordEncoder.encode(anyString())).thenReturn("encoded-random");
    when(userRepository.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "save failed",
                new ConstraintViolationException(
                    "save failed",
                    new SQLException("duplicate key value violates unique constraint"),
                    "uq_t_users_email")));

    assertThatThrownBy(() -> service.registerWithLine("member@example.com", "会員 花子", "U-line-1"))
        .isInstanceOfSatisfying(
            DuplicateValueException.class,
            e -> assertThat(e.details()).containsExactly(entry("email", DUPLICATE_EMAIL)))
        .hasMessage(DUPLICATE_EMAIL);
  }

  @Test
  @DisplayName("会員コードが衝突した場合は再生成して未使用のコードを採用する")
  void registerRetriesCodeGenerationOnCollision() {
    when(userRepository.findByEmail("member@example.com")).thenReturn(Optional.empty());
    when(passwordEncoder.encode("password123")).thenReturn("encoded");
    when(userRepository.saveAndFlush(any())).thenReturn(savedUser(10L));
    when(memberRepository.existsByMemberCode(anyString())).thenReturn(true, false);
    when(memberRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

    String memberCode = service.register(request());

    assertThat(memberCode).matches("\\d{12}");
    verify(memberRepository, times(2)).existsByMemberCode(anyString());
  }
}
