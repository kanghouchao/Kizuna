package com.kizuna.store.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kizuna.shared.exception.ConflictException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StoreTest {

  @Test
  @DisplayName("新規登録した店舗は準備中から始まること")
  void newStore_startsPreparing() {
    Store store = new Store("新規店舗", "店", "new.kizuna.test");

    assertThat(store.getStatus()).isEqualTo(StoreStatus.PREPARING);
  }

  @Test
  @DisplayName("準備中の店舗を稼働中へ遷移できること")
  void activate_fromPreparing() {
    Store store = new Store("準備中店舗", "店", "preparing.kizuna.test");

    store.activate();

    assertThat(store.getStatus()).isEqualTo(StoreStatus.ACTIVE);
  }

  @Test
  @DisplayName("稼働中の店舗を再度稼働させようとすると 409 で拒むこと（不可逆遷移の繰り返し拒否）")
  void activate_whenAlreadyActive_isRejected() {
    Store store = new Store("稼働中店舗", "店", "active.kizuna.test");
    store.activate();

    assertThatThrownBy(store::activate)
        .isInstanceOf(ConflictException.class)
        .hasMessage("この店舗は既に稼働中です");

    assertThat(store.getStatus()).isEqualTo(StoreStatus.ACTIVE);
  }
}
