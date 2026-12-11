package com.kizuna.store.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.store.domain.Store;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.store.domain.StoreStatus;
import com.kizuna.user.application.BusinessAudit;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StoreActivationServiceTest {

  private static final long STORE_ID = 7L;

  @Mock private StoreRepository storeRepository;
  @Mock private CacheManager cacheManager;
  @Mock private BusinessAudit businessAudit;
  @Mock private Cache cache;
  @InjectMocks private StoreActivationService storeActivationService;

  private Store preparingStore() {
    Store store = new Store("準備中店舗", "準", "preparing.kizuna.test");
    store.setId(STORE_ID);
    ReflectionTestUtils.setField(store, "version", 2L);
    return store;
  }

  @Test
  @DisplayName("準備中の店舗を稼働中へ移し、ドメイン照会のキャッシュを落とすこと")
  void activate_preparingStore_transitionsAndEvictsCache() {
    Store store = preparingStore();
    when(storeRepository.findById(STORE_ID)).thenReturn(Optional.of(store));
    when(cacheManager.getCache(StoreRegistryService.DOMAIN_CACHE)).thenReturn(cache);

    storeActivationService.activate(STORE_ID, 2L, 9L);

    assertThat(store.getStatus()).isEqualTo(StoreStatus.ACTIVE);
    verify(storeRepository).saveAndFlush(store);
    verify(cache).evict("preparing.kizuna.test");
  }

  @Test
  @DisplayName("読み直した版でも既に稼働中の店舗は 409 で拒み、書き込まないこと")
  void activate_activeStore_isRejected() {
    Store store = preparingStore();
    store.activate();
    when(storeRepository.findById(STORE_ID)).thenReturn(Optional.of(store));

    assertThatThrownBy(() -> storeActivationService.activate(STORE_ID, 2L, 9L))
        .isInstanceOf(ConflictException.class)
        .hasMessage("この店舗は既に稼働中です");

    verify(storeRepository, never()).saveAndFlush(any());
  }

  @Test
  @DisplayName("版が古ければ稼働中かどうかより先に 412 で拒み、書き込まないこと")
  void activate_staleVersion_failsThePreconditionFirst() {
    Store preparing = preparingStore();
    when(storeRepository.findById(STORE_ID)).thenReturn(Optional.of(preparing));

    assertThatThrownBy(() -> storeActivationService.activate(STORE_ID, 1L, 9L))
        .isInstanceOf(PreconditionFailedException.class);
    assertThat(preparing.getStatus()).isEqualTo(StoreStatus.PREPARING);

    Store active = preparingStore();
    active.activate();
    when(storeRepository.findById(STORE_ID)).thenReturn(Optional.of(active));

    assertThatThrownBy(() -> storeActivationService.activate(STORE_ID, 1L, 9L))
        .isInstanceOf(PreconditionFailedException.class);

    verify(storeRepository, never()).saveAndFlush(any());
    verify(cache, never()).evict(any());
  }

  @Test
  @DisplayName("存在しない店舗は 404")
  void activate_missingStore_isNotFound() {
    when(storeRepository.findById(STORE_ID)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> storeActivationService.activate(STORE_ID, 0L, 9L))
        .isInstanceOf(NotFoundException.class);
  }
}
