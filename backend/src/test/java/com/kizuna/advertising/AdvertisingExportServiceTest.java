package com.kizuna.advertising;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kizuna.advertising.application.AdvertisingExportService;
import com.kizuna.advertising.application.AdvertisingMediaRenderer;
import com.kizuna.advertising.application.AdvertisingMediaService;
import com.kizuna.advertising.application.AdvertisingOrderCostRenderer;
import com.kizuna.advertising.application.AdvertisingOrderCostService;
import com.kizuna.advertising.application.AdvertisingRenderer;
import com.kizuna.advertising.application.AdvertisingService;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.ResourceBusyException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.exception.ServiceUnavailableException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AdvertisingExportServiceTest {
  @Test
  void boundsConcurrentExportsAndReleasesTheSlotAfterFailure() throws Exception {
    var records = mock(AdvertisingService.class);
    var renderer = mock(AdvertisingRenderer.class);
    var media = mock(AdvertisingMediaService.class);
    var mediaRenderer = mock(AdvertisingMediaRenderer.class);
    var orderCosts = mock(AdvertisingOrderCostService.class);
    var orderRenderer = mock(AdvertisingOrderCostRenderer.class);
    var service =
        new AdvertisingExportService(
            records,
            renderer,
            new AppProperties(),
            media,
            mediaRenderer,
            orderCosts,
            orderRenderer);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(records.snapshot(1L, "2026-09"))
        .thenAnswer(
            invocation -> {
              entered.countDown();
              if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("待機期限");
              throw new ServiceUnavailableException("読取期限");
            });
    try (var pool = Executors.newSingleThreadExecutor()) {
      var first = pool.submit(() -> service.export(1L, "2026-09", "csv"));
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      assertThatThrownBy(() -> service.export(1L, "2026-09", "csv"))
          .isInstanceOf(ResourceBusyException.class);
      assertThatThrownBy(() -> service.exportMedia(1L, "2026-09", "csv"))
          .isInstanceOf(ResourceBusyException.class);
      assertThatThrownBy(() -> service.exportOrderCost(1L, "2026-09", "csv"))
          .isInstanceOf(ResourceBusyException.class);
      release.countDown();
      assertThatThrownBy(() -> first.get(5, TimeUnit.SECONDS))
          .hasCauseInstanceOf(ServiceUnavailableException.class);
    } finally {
      release.countDown();
    }
    doReturn(null).when(records).snapshot(1L, "2026-09");
    when(renderer.render(eq(null), eq("csv"), any())).thenReturn(new byte[] {1});
    assertThat(service.export(1L, "2026-09", "csv")).containsExactly((byte) 1);
    when(media.snapshot(eq(1L), eq("2026-09"), any())).thenReturn(null);
    when(mediaRenderer.render(eq(null), eq("csv"), any())).thenThrow(new IOException("生成失敗"));
    assertThatThrownBy(() -> service.exportMedia(1L, "2026-09", "csv"))
        .isInstanceOf(UncheckedIOException.class);
    when(mediaRenderer.render(eq(null), eq("csv"), any())).thenReturn(new byte[] {2});
    assertThat(service.exportMedia(1L, "2026-09", "csv")).containsExactly((byte) 2);
    assertThatThrownBy(() -> service.exportMedia(1L, "2026-09", null))
        .isInstanceOf(ServiceException.class);
    when(orderRenderer.render(eq(null), eq("xlsx"), any())).thenThrow(new IOException("生成失敗"));
    assertThatThrownBy(() -> service.exportOrderCost(1L, "2026-09", "xlsx"))
        .isInstanceOf(UncheckedIOException.class);
    when(orderRenderer.render(eq(null), eq("xlsx"), any())).thenReturn(new byte[] {3});
    assertThat(service.exportOrderCost(1L, "2026-09", "xlsx")).containsExactly((byte) 3);
    assertThatThrownBy(() -> service.export(1L, "2026-09", "pdf"))
        .isInstanceOf(ServiceException.class);
  }
}
