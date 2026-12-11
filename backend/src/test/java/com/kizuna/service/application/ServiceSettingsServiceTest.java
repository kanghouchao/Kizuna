package com.kizuna.service.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.service.domain.ServiceItem;
import com.kizuna.service.domain.ServiceItemRepository;
import com.kizuna.service.domain.ServiceKind;
import com.kizuna.service.domain.ServiceRevisionRepository;
import com.kizuna.service.domain.ServiceTerms;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.store.domain.StoreRepository;
import com.kizuna.user.application.BusinessAudit;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

class ServiceSettingsServiceTest {
  private final ServiceItemRepository items = mock(ServiceItemRepository.class);
  private final ServiceSettingsService settings =
      new ServiceSettingsService(
          items,
          mock(ServiceRevisionRepository.class),
          mock(StoreRepository.class),
          mock(BusinessAudit.class));

  @Test
  void listsNewestServicesFirst() {
    when(items.findAll(ArgumentMatchers.<Specification<ServiceItem>>any(), any(Pageable.class)))
        .thenReturn(Page.empty());

    var newestFirst =
        PageRequest.of(
            0, 20, Sort.by(Sort.Direction.DESC, ServiceItem::getCreatedAt, ServiceItem::getId));
    settings.list(7L, null, false, newestFirst);

    var pageable = ArgumentCaptor.forClass(Pageable.class);
    verify(items).findAll(ArgumentMatchers.<Specification<ServiceItem>>any(), pageable.capture());
    assertThat(pageable.getValue()).isEqualTo(newestFirst);
  }

  @Test
  void deletionComparesEveryVersionWithTheRevisionInsteadOfRejectingZeroAsMalformed() {
    var item =
        ServiceItem.create(7L, new ServiceTerms(ServiceKind.COURSE, "基本", 60, null, 12000, 7000));
    when(items.findByIdAndStoreIdForUpdate("s1", 7L)).thenReturn(Optional.of(item));

    assertThatThrownBy(() -> settings.delete(7L, "s1", 0L, 9L))
        .isInstanceOf(PreconditionFailedException.class);
  }
}
