package com.kizuna.member.application;

import com.kizuna.member.domain.Member;
import com.kizuna.member.domain.MemberRepository;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.StaleSessionException;
import com.kizuna.shared.persistence.Timestamps;
import com.kizuna.user.application.CredentialOperations;
import com.kizuna.user.domain.User;
import com.kizuna.user.domain.UserRepository;
import java.time.OffsetDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会員退会のうち会員身分の側（会員行の終端化と利用者の停止・識別子の解放）。
 *
 * <p>ポイント消去・関連解除・予約申請の取り下げは point / customer / order が持ち、それらを一つの取引に束ねる編排は member の上位の
 * モジュールが行う（member はそれらに依存できない）。本サービスは編排の取引へ合流するだけで、自分では取引を始めない。
 *
 * <p>利用者行は会員行の後にロック付きで読む（両方の入口で同じ順）。ついでに書く行なので、本人の並行する変更とは版で争わず待って直列化する。
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class MemberWithdrawal {

  private final UserRepository userRepository;
  private final MemberRepository memberRepository;
  private final CredentialOperations credentialOperations;

  /** 退会した会員と利用者の識別子。編排側がポイント消去・関連解除・申請取り下げの宛先と操作者に使い、版と資格停止の前後は監査の前後像になる。 版は flush 後の実値。 */
  public record WithdrawnMember(
      long memberId,
      long userId,
      OffsetDateTime withdrawnAt,
      long versionBefore,
      long versionAfter,
      boolean userEnabledBefore) {}

  /**
   * 本人による退会。対象は検証済みトークンの利用者 ID で固定する（電子メールは退会で後継へ移りうる）。会員行を先に押さえて
   * 版の照合（412）・二重退会（409）と並行する帰属の物化を直列化し、利用者を停止して退会済みにする。
   *
   * <p>ここで載るのは FOR NO KEY UPDATE で、仕訳や関連の挿入が会員行へ置く KEY SHARE は止めない。それらを止める FOR UPDATE は、続く退会消去が
   * {@code MemberRepository#lockIdForBalanceConfirmation} で載せる。
   */
  public WithdrawnMember withdrawSelf(long userId, long version, String reason) {
    Optional<Member> member = memberRepository.findByUserIdForUpdate(userId);
    User user =
        userRepository
            .findByIdForUpdate(userId)
            .orElseThrow(() -> new StaleSessionException("認証セッションの主体が存在しません"));
    return applyWithdrawal(
        member.orElseThrow(() -> new StaleSessionException("会員情報が存在しません")),
        user,
        version,
        userId,
        reason);
  }

  /**
   * 職員による代行退会。対象は会員 ID で名指しし、操作者は職員の利用者 ID で記録する。効果と直列化は本人退会と同じで、 存在しない会員は 404、版の食い違いは 412、退会済みは
   * 409。
   */
  public WithdrawnMember withdrawByStaff(
      long memberId, long version, long actorUserId, String reason) {
    Member member =
        memberRepository
            .findByIdForUpdate(memberId)
            .orElseThrow(() -> new NotFoundException("会員が見つかりません"));
    User user =
        userRepository
            .findByIdForUpdate(member.getUserId())
            .orElseThrow(() -> new NotFoundException("会員の利用者が見つかりません"));
    return applyWithdrawal(member, user, version, actorUserId, reason);
  }

  private WithdrawnMember applyWithdrawal(
      Member member, User user, long version, long actorUserId, String reason) {
    member.requireVersion(version);
    OffsetDateTime now = Timestamps.now();
    long versionBefore = member.getVersion();
    boolean enabledBefore = user.getEnabled();
    member.withdraw(reason, actorUserId, now);
    credentialOperations.withdraw(user, now);
    Member saved = memberRepository.saveAndFlush(member);
    userRepository.save(user);
    return new WithdrawnMember(
        member.getId(), user.getId(), now, versionBefore, saved.getVersion(), enabledBefore);
  }
}
