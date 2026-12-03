package com.kizuna.order.withdrawal;

import com.kizuna.order.domain.OrderApplication;
import com.kizuna.order.domain.OrderApplicationRepository;
import com.kizuna.shared.exception.ResourceLockedException;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 会員退会に伴う予約申請の整理。会員名義の PENDING をすべて WITHDRAWN にし、CONFIRMED 以降には触れない。
 *
 * <p>申請行は待たずに押さえる。確定処理が押さえている申請があれば、退会はロック中（423）として丸ごと巻き戻し、利用者がやり直す。待てない理由は {@link
 * OrderApplicationRepository#lockPendingByRequesterMemberIdWithoutWaiting} に記す。
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class MemberWithdrawalApplications {

  private final OrderApplicationRepository applications;

  /** 取り下げた申請の件数を返す。 */
  public int withdrawPending(long memberId, long actorId, OffsetDateTime at) {
    List<OrderApplication> pending;
    try {
      pending = applications.lockPendingByRequesterMemberIdWithoutWaiting(memberId);
    } catch (PessimisticLockingFailureException ex) {
      throw new ResourceLockedException("予約申請の確定処理と競合しました。しばらくしてからやり直してください");
    }
    for (OrderApplication application : pending) {
      application.withdraw(actorId, at);
      applications.save(application);
    }
    applications.flush();
    return pending.size();
  }
}
