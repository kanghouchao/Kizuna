package com.kizuna.article.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kizuna.article.domain.Article;
import com.kizuna.article.domain.ArticleRepository;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.persistence.FluentPageCaptor;
import com.kizuna.shared.publication.Publication;
import com.kizuna.user.application.BusinessAudit;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.data.core.TypedPropertyPath;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

class ArticleServiceTest {
  private static final Long STORE = 7L;
  private final ArticleRepository articles = mock(ArticleRepository.class);
  private final BusinessAudit audit = mock(BusinessAudit.class);
  private final ArticleService service = new ArticleService(articles, audit, Clock.systemUTC());
  private Article article;

  @BeforeEach
  void stored() {
    article = Article.write(STORE, "表題", "秘密の本文", null);
    ReflectionTestUtils.setField(article, "id", "a1");
    ReflectionTestUtils.setField(article, "version", 0L);
    when(articles.findByIdAndStoreId("a1", STORE)).thenReturn(Optional.of(article));
    when(articles.saveAndFlush(any(Article.class)))
        .thenAnswer(
            call -> {
              Article saved = call.getArgument(0);
              if (saved.getId() == null) ReflectionTestUtils.setField(saved, "id", "new");
              if (saved.getVersion() == null) ReflectionTestUtils.setField(saved, "version", 0L);
              return saved;
            });
  }

  @Test
  void publicListEndsInIdAfterPublicationOrder() {
    var pages = new FluentPageCaptor();
    doAnswer(pages.answer())
        .when(articles)
        .findBy(ArgumentMatchers.<Specification<Article>>any(), any());

    TypedPropertyPath<Article, ?> callerKey = Article::getUpdatedAt;
    service.listPublic(1L, PageRequest.of(2, 10, Sort.by(callerKey)));

    var sort = pages.captured().getSort().toList();
    assertThat(sort)
        .first()
        .extracting(Sort.Order::getProperty)
        .isEqualTo("publication.displayOrder");
    assertThat(sort).last().isEqualTo(Sort.Order.asc(Article::getId));
    assertThat(sort).extracting(Sort.Order::getProperty).doesNotContain(callerKey.toDotPath());
    assertThat(pages.captured().getPageNumber()).isEqualTo(2);
  }

  @Test
  void createAuditsWithoutTheBody() {
    var created = service.create(STORE, 9L, "新しい記事", "秘密の本文", null);

    assertThat(created).isEqualTo("new");
    var after = captureAfter("ARTICLE_CREATED", "new");
    assertThat(after).containsEntry("title", "新しい記事").containsEntry("published", "false");
    assertThat(after.values()).noneMatch(v -> v.contains("秘密"));
  }

  @Test
  void editMarksTheBodyAsChangedWithoutCopyingIt() {
    var edited = service.edit(STORE, 9L, "a1", "改題", "差し替えた秘密", null, 0);

    assertThat(edited.getBody()).isEqualTo("差し替えた秘密");
    var after = captureAfter("ARTICLE_UPDATED", "a1");
    assertThat(after).containsEntry("redacted_fields_changed", "body");
    assertThat(after.values()).noneMatch(v -> v.contains("秘密"));
  }

  @Test
  void editKeepingTheBodyDoesNotMarkIt() {
    service.edit(STORE, 9L, "a1", "改題", "秘密の本文", null, 0);

    assertThat(captureAfter("ARTICLE_UPDATED", "a1")).doesNotContainKey("redacted_fields_changed");
  }

  @Test
  void publishReplacesThePublicationAndAuditsIt() {
    var next = new Publication(true, OffsetDateTime.parse("2026-06-01T00:00:00Z"), null, 3);

    var published = service.publish(STORE, 9L, "a1", next, 0);

    assertThat(published.getPublication()).isEqualTo(next);
    assertThat(captureAfter("ARTICLE_PUBLICATION_CHANGED", "a1"))
        .containsEntry("published", "true")
        .containsEntry("display_order", "3");
  }

  @Test
  void deleteRemovesAndAuditsAbsence() {
    service.delete(STORE, 9L, "a1", 0);

    verify(articles).delete(article);
    assertThat(captureAfter("ARTICLE_DELETED", "a1")).containsExactly(Map.entry("exists", "false"));
  }

  @Test
  void staleVersionIsPreconditionFailedAndNothingIsWritten() {
    assertThatThrownBy(() -> service.edit(STORE, 9L, "a1", "t", "b", null, 1))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.publish(STORE, 9L, "a1", Publication.HIDDEN, 1))
        .isInstanceOf(PreconditionFailedException.class);
    assertThatThrownBy(() -> service.delete(STORE, 9L, "a1", 1))
        .isInstanceOf(PreconditionFailedException.class);
    verify(articles, never()).delete(any(Article.class));
    verify(audit, never())
        .record(
            any(), any(), anyString(), anyString(), anyString(), any(), any(), anyMap(), anyMap());
  }

  @Test
  void anotherStoresArticleIsNotFound() {
    when(articles.findByIdAndStoreId("a1", 8L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.get(8L, "a1")).isInstanceOf(NotFoundException.class);
  }

  @SuppressWarnings("unchecked")
  private Map<String, String> captureAfter(String action, String id) {
    ArgumentCaptor<Map<String, String>> after = ArgumentCaptor.forClass(Map.class);
    verify(audit)
        .record(
            eq(9L),
            eq(STORE),
            eq(action),
            eq("ARTICLE"),
            eq(id),
            eq(null),
            eq(null),
            anyMap(),
            after.capture());
    return after.getValue();
  }
}
