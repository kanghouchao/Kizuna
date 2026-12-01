package com.kizuna.shared.exception;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.query.sqm.PathElementException;
import org.hibernate.query.sqm.UnknownPathException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.util.NamingStrategyImpls;

@Slf4j
@ControllerAdvice
public class CommonExceptionHandler {

  @ExceptionHandler(UploadInputException.class)
  public ResponseEntity<Map<String, Object>> handle(UploadInputException exception) {
    HttpStatus status =
        switch (exception.getReason()) {
          case INVALID -> HttpStatus.BAD_REQUEST;
          case LIMIT -> HttpStatus.CONTENT_TOO_LARGE;
          case TYPE -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        };
    return ResponseEntity.status(status).body(Map.of("error", exception.getMessage()));
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<Map<String, Object>> handle(HttpRequestMethodNotSupportedException ex) {
    return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
        .headers(ex.getHeaders())
        .body(Map.of("error", "この操作は提供されていません"));
  }

  /** 例外の内部 message をワイヤ契約へ漏らさないよう、型ごとに固定文言へ写像する。 */
  @ExceptionHandler(AuthenticationException.class)
  public ResponseEntity<Map<String, Object>> handle(AuthenticationException ex) {
    log.error(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", authErrorMessage(ex));
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(body);
  }

  private String authErrorMessage(AuthenticationException ex) {
    if (ex instanceof DisabledException) {
      return "アカウントが無効化されています";
    }
    if (ex instanceof BadCredentialsException) {
      return "メールアドレスまたはパスワードが正しくありません";
    }
    return "認証に失敗しました";
  }

  /**
   * 検証違反を 400 へ映射する。{@code details} のキーは、同じフィールドを要求で送るときの綴り（snake_case）へ揃える。
   *
   * <p>束縛結果が持つのは Bean のプロパティパス（camelCase）である。Jackson の命名戦略は POJO のプロパティにしか 効かず {@code Map}
   * のキーには設計上効かないため、そのまま載せると同一フィールドが方向によって別名になる。
   *
   * <p>直しはこの組み立て時に閉じる。{@code Map} のキーを一律に変換する形（{@code addKeySerializer}）を採ると、 キー自体が利用者の定義したデータである
   * {@code CastResponse.customFields} が静かに壊れる。
   */
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<Map<String, Object>> handle(MethodArgumentNotValidException ex) {
    // フレームワークの例外文には連絡先・面接内容などの入力値が含まれるため、固定分類だけを記録する。
    log.warn("入力検証エラー");
    Map<String, Object> body = new HashMap<>();
    body.put(
        "error", Objects.requireNonNull(ex.getBindingResult().getFieldError()).getDefaultMessage());
    Map<String, String> fieldErrors = new HashMap<>();
    ex.getBindingResult()
        .getFieldErrors()
        .forEach(fe -> fieldErrors.put(wireNameOf(fe.getField()), fe.getDefaultMessage()));
    body.put("details", fieldErrors);
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
  }

  /**
   * Bean のプロパティパスをワイヤ上の名前へ写す。
   *
   * <p>{@code spring.jackson.property-naming-strategy: SNAKE_CASE} が使うのと同一の実装を呼ぶので、綴りは Jackson
   * が実際に出す名前と一致する。前提は命名戦略が唯一の写像源であること — 個別に {@code @JsonProperty} で 別名を与えた項目があれば、その項目だけ一致しなくなる。
   *
   * <p>入れ子や添字を含むパス（{@code snsLinks[0].url}）も構造を保ったまま変換される。パスは丸ごと変換するので、
   * これが安全なのは束縛パスに利用者の定義したキーが現れないことが前提 — キー自体がデータである {@code Map} の
   * 要素へ制約を足すと、束縛パスの添字にそのキーが載り、書き換わってしまう。
   *
   * <p>他の {@code details} を返すハンドラはここを通さない — それらが持つのはクエリ／パス変数の宣言名や Jackson 適用後の名前で、いずれも既にワイヤ名だからである。
   */
  private static String wireNameOf(String propertyPath) {
    return NamingStrategyImpls.SNAKE_CASE.translate(propertyPath);
  }

  /**
   * 必須クエリ／リクエストパラメータの欠落を、既定の 500 でなくクライアント誤りとして 400 へ映射する。
   *
   * <p>{@code error} は利用者向けの固定文言、{@code details} は開発者向けにどのフィールドが原因かを示す。 フィールド名は API
   * 契約の一部なので露出してよいが、フレームワークの生 message は Java の型名や内部構造を含むため転送しない。
   */
  @ExceptionHandler(MissingServletRequestParameterException.class)
  public ResponseEntity<Map<String, Object>> handle(MissingServletRequestParameterException ex) {
    log.warn("必須パラメータ不足");
    Map<String, Object> body = new HashMap<>();
    body.put("error", "必須パラメータが不足しています");
    Map<String, String> details = new HashMap<>();
    details.put(ex.getParameterName(), "必須です");
    body.put("details", details);
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
  }

  /** パスやクエリの値が宣言された型に変換できない（{@code /roles/abc} 等）ことを、クライアント誤りとして 400 へ映射する。 */
  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<Map<String, Object>> handle(MethodArgumentTypeMismatchException ex) {
    log.warn("パラメータ型変換エラー");
    Map<String, Object> body = new HashMap<>();
    body.put("error", "リクエストの形式が正しくありません");
    Map<String, String> details = new HashMap<>();
    details.put(ex.getName(), "値の形式が正しくありません");
    body.put("details", details);
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
  }

  /**
   * {@code ?sort=} に実在しない属性を名指した要求を 400 にする。派生クエリ・Specification は PropertyReferenceException、
   * {@code @Query} は Hibernate の経路解決の失敗で落ち、どちらも例外翻訳で包まれて届くため原因まで辿る。静的な {@code @Query}
   * の経路は起動時に検証されるので、要求の時点で経路が解決できないのは動的な並びの指定に限られる。
   */
  @ExceptionHandler({PropertyReferenceException.class, InvalidDataAccessApiUsageException.class})
  public ResponseEntity<Map<String, Object>> handleSort(RuntimeException ex) {
    if (!isUnknownSortProperty(ex)) {
      return handle((Exception) ex);
    }
    log.warn("並び替えの属性が不正");
    Map<String, Object> body = new HashMap<>();
    body.put("error", "並び替えの指定を確認してください");
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
  }

  private static boolean isUnknownSortProperty(Throwable ex) {
    for (Throwable t = ex; t != null; t = t.getCause()) {
      if (t instanceof PropertyReferenceException
          || t instanceof UnknownPathException
          || t instanceof PathElementException) {
        return true;
      }
    }
    return false;
  }

  /**
   * 要求本文を解釈できない（壊れた JSON、列挙に無い値など）ことを、クライアント誤りとして 400 へ映射する。
   *
   * <p>原因が特定の項目の値にあればワイヤ上のフィールド名を {@code details} に載せる（値の途中で構文が壊れた場合も含む）。
   * 項目の外で構文が壊れている場合は対象フィールドが無いため {@code details} を省く。
   */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<Map<String, Object>> handle(HttpMessageNotReadableException ex) {
    log.warn("リクエスト本文解析エラー");
    Map<String, Object> body = new HashMap<>();
    body.put("error", "リクエストの形式が正しくありません");
    String field = wireFieldOf(ex);
    if (field != null) {
      Map<String, String> details = new HashMap<>();
      details.put(field, "値の形式が正しくありません");
      body.put("details", details);
    }
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
  }

  /**
   * 解釈失敗の原因からワイヤ上のフィールド名を取り出す。取り出せなければ {@code null}。
   *
   * <p>{@link JacksonException#getPath()} は命名戦略の適用後の名前を返すので、そのまま {@code details}
   * のキーになる。数値の範囲外も経路を持ち、名前の無い配列添字は除く。
   */
  private static String wireFieldOf(HttpMessageNotReadableException ex) {
    if (!(ex.getCause() instanceof JacksonException cause)) {
      return null;
    }
    String path =
        cause.getPath().stream()
            .map(JacksonException.Reference::getPropertyName)
            .filter(Objects::nonNull)
            .collect(Collectors.joining("."));
    return path.isEmpty() ? null : path;
  }

  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<Map<String, Object>> handle(AccessDeniedException ex) {
    // メソッド認可の匿名拒否だけを認証要求へ写す。本人の店舗集合の外の店舗を名乗った拒否など、メソッド認可以外の拒否は 403 を保つ。
    if (ex instanceof AuthorizationDeniedException
        && !new AuthenticationTrustResolverImpl()
            .isAuthenticated(SecurityContextHolder.getContext().getAuthentication())) {
      return handle(new InsufficientAuthenticationException("認証が必要です"));
    }
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", "アクセス権限がありません");
    return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
  }

  @ExceptionHandler(ServiceException.class)
  public ResponseEntity<Map<String, Object>> handle(ServiceException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", ex.getMessage());
    if (!ex.details().isEmpty()) body.put("details", ex.details());
    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
  }

  @ExceptionHandler(ConflictException.class)
  public ResponseEntity<Map<String, Object>> handle(ConflictException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", ex.getMessage());
    if (!ex.details().isEmpty()) body.put("details", ex.details());
    return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
  }

  @ExceptionHandler(NotFoundException.class)
  public ResponseEntity<Map<String, Object>> handle(NotFoundException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", ex.getMessage());
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
  }

  /** 記録は error 級。到達すれば不変量が壊れており、通常のセッション期限切れに紛れて調査されないことを防ぐ。 */
  @ExceptionHandler(StaleSessionException.class)
  public ResponseEntity<Map<String, Object>> handle(StaleSessionException ex) {
    log.error(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", "セッションが無効です。再度ログインしてください");
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(body);
  }

  @ExceptionHandler(TooManyRequestsException.class)
  public ResponseEntity<Map<String, Object>> handle(TooManyRequestsException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", ex.getMessage());
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(body);
  }

  @ExceptionHandler(ResourceLockedException.class)
  public ResponseEntity<Map<String, Object>> handle(ResourceLockedException ex) {
    log.warn(ex.getMessage());
    return ResponseEntity.status(HttpStatus.LOCKED)
        .header("Retry-After", "1")
        .body(Map.of("error", ex.getMessage()));
  }

  @ExceptionHandler(ResourceBusyException.class)
  public ResponseEntity<Map<String, Object>> handle(ResourceBusyException ex) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Retry-After", "1")
        .body(Map.of("error", ex.getMessage()));
  }

  @ExceptionHandler(ServiceUnavailableException.class)
  public ResponseEntity<Map<String, Object>> handle(ServiceUnavailableException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", ex.getMessage());
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
  }

  /**
   * 一意制約違反<b>だけ</b>を 409 の兜底として受ける。検査してから書く経路が競合に敗れた場合の最後の一枚で、 業務上の重複判定そのものをここへ委ねてはならない。
   *
   * <p>他の整合性違反（FK・NOT NULL・CHECK）は利用者が是正できる誤りではなく実装の欠陥なので、 409 に化けさせず catch-all の 500
   * のまま大きく失敗させる。ここで一括して 409 にすると、 呼出側に「やり直せば直る」と誤って伝わり、欠陥が運用に埋もれる。
   *
   * <p>唯一の例外が「参照先は生きた顧客」の複合外部キーで、これは名前を名指して 409 へ写す。ここが受けるのは参照を<b>書いた</b>側の
   * 違反だけで、意味は一つ（指した顧客が墓標になった）— やり直せば統合先へ着く。同じ制約は顧客の削除でも違反しうるが、 その向きは唯一の削除経路が call site
   * で先に写している（{@code CustomerService#delete}）。写しているのが経路ではなく制約名なので、 顧客参照を書く経路が将来増えても、解決を忘れた分がここで拾われる。
   */
  @ExceptionHandler(DataIntegrityViolationException.class)
  public ResponseEntity<Map<String, Object>> handle(DataIntegrityViolationException ex) {
    if (violatesLiveCustomerReference(ex)) {
      log.warn(ex.getMessage());
      Map<String, Object> body = new HashMap<>();
      body.put("error", "統合中の顧客です。統合の完了後にやり直してください");
      return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }
    if (!isUniqueViolation(ex)) {
      return handle((Exception) ex);
    }
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", "既に登録されている値と重複しています");
    return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
  }

  /** 「参照先は生きた顧客」の複合外部キーに当たったか。受注・関連のどちらの側で起きても同じ案内になる。 */
  private static boolean violatesLiveCustomerReference(DataIntegrityViolationException ex) {
    return IntegrityViolations.violates(ex, DbConstraint.FK_T_ORDERS_CUSTOMER_ALIVE)
        || IntegrityViolations.violates(ex, DbConstraint.FK_T_CUSTOMER_MEMBER_LINKS_CUSTOMER_ALIVE);
  }

  /** SQLSTATE 23505（unique_violation）で判定する。制約名の字面照合と違い、命名規約の変更に影響されない。 */
  private static boolean isUniqueViolation(DataIntegrityViolationException ex) {
    return ex.getMostSpecificCause() instanceof SQLException cause
        && "23505".equals(cause.getSQLState());
  }

  /** JPA @Version の楽観ロック競合（並行トランザクションの敗者）を 412 へ写像する。 */
  @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
  public ResponseEntity<Map<String, Object>> handle(ObjectOptimisticLockingFailureException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", "他の操作と競合しました。最新の状態を取得してやり直してください");
    return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED).body(body);
  }

  @ExceptionHandler(PreconditionFailedException.class)
  public ResponseEntity<Map<String, Object>> handle(PreconditionFailedException ex) {
    log.warn(ex.getMessage());
    return ResponseEntity.status(HttpStatus.PRECONDITION_FAILED)
        .body(Map.of("error", ex.getMessage()));
  }

  @ExceptionHandler(PreconditionRequiredException.class)
  public ResponseEntity<Map<String, Object>> handle(PreconditionRequiredException ex) {
    log.warn(ex.getMessage());
    return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED)
        .body(Map.of("error", ex.getMessage()));
  }

  /** JSON 本文を要求する端点へのフォーム・平文の送信（ログインの偽装送信を含む）を、汎用の 500 ではなく 415 で拒否する。 */
  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<Map<String, Object>> handle(HttpMediaTypeNotSupportedException ex) {
    log.warn(ex.getMessage());
    return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
        .body(Map.of("error", "この形式の要求には対応していません"));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<Map<String, Object>> handle(NoResourceFoundException ex) {
    log.warn(ex.getMessage());
    Map<String, Object> body = new HashMap<>();
    body.put("error", ex.getMessage());
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<Map<String, Object>> handle(Exception ex) {
    log.error(ex.getMessage(), ex);
    Map<String, Object> body = new HashMap<>();
    body.put("error", "サーバー内部エラーが発生しました");
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
  }
}
