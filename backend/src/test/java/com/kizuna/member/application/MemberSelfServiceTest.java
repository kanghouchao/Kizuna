package com.kizuna.member.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.member.domain.Member;
import com.kizuna.member.domain.MemberRepository;
import com.kizuna.shared.exception.StaleSessionException;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import com.kizuna.user.domain.UserType;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class MemberSelfServiceTest {

  @Mock private UserRepository userRepository;
  @Mock private MemberRepository memberRepository;

  @InjectMocks private MemberSelfService service;

  private User memberUser(long id) {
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
  @DisplayName("home は本人の会員コードと表示名を返す")
  void homeReturnsOwnMemberCodeAndDisplayName() {
    Mockito.when(userRepository.findById(10L)).thenReturn(Optional.of(memberUser(10L)));
    Member member = Member.builder().memberCode("123456789012").userId(10L).build();
    ReflectionTestUtils.setField(member, "version", 0L);
    Mockito.when(memberRepository.findByUserId(10L)).thenReturn(Optional.of(member));

    MemberHome response = service.home(10L);

    assertThat(response.memberCode()).isEqualTo("123456789012");
    assertThat(response.displayName()).isEqualTo("会員 花子");
  }

  @Test
  @DisplayName("home は本人退会の If-Match に送る会員行の版を返す")
  void homeCarriesMemberVersion() {
    Member member = Member.builder().memberCode("123456789012").userId(10L).build();
    ReflectionTestUtils.setField(member, "version", 6L);
    Mockito.when(userRepository.findById(10L)).thenReturn(Optional.of(memberUser(10L)));
    Mockito.when(memberRepository.findByUserId(10L)).thenReturn(Optional.of(member));

    assertThat(service.home(10L).version()).isEqualTo(6L);
  }

  @Test
  @DisplayName("認証主体のユーザーが存在しない場合は 401 系例外")
  void homeThrowsWhenUserMissing() {
    Mockito.when(userRepository.findById(10L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.home(10L)).isInstanceOf(StaleSessionException.class);
  }

  @Test
  @DisplayName("会員行が存在しない場合は 401 系例外（登録と会員作成は原子的で、欠損は主体の破損を意味する）")
  void homeThrowsWhenMemberRowMissing() {
    Mockito.when(userRepository.findById(10L)).thenReturn(Optional.of(memberUser(10L)));
    Mockito.when(memberRepository.findByUserId(10L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.home(10L)).isInstanceOf(StaleSessionException.class);
  }
}
