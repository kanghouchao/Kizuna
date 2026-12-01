package com.kizuna.shared.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;

import com.kizuna.storeprofile.api.dto.StoreProfileUpdateRequest;
import com.kizuna.storeprofile.domain.SnsLink;
import com.kizuna.user.api.dto.AdminStaffCreateRequest;
import com.kizuna.user.domain.UserType;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.query.sqm.UnknownPathException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.core.PropertyPath;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/** {@link CommonExceptionHandler} の例外型 → status・ワイヤ形の写像を固定する単体テスト。 */
class CommonExceptionHandlerTest {

  private final CommonExceptionHandler handler = new CommonExceptionHandler();

  private static ValidatorFactory factory;
  private static SpringValidatorAdapter validator;

  @BeforeAll
  static void setUpValidator() {
    factory = Validation.buildDefaultValidatorFactory();
    validator = new SpringValidatorAdapter(factory.getValidator());
  }

  @AfterAll
  static void tearDownValidator() {
    factory.close();
  }

  private static PropertyReferenceException unknownSortProperty() {
    try {
      PropertyPath.from("nope", SnsLink.class);
    } catch (PropertyReferenceException ex) {
      return ex;
    }
    throw new AssertionError("実在しない属性が解決された");
  }

  @Test
  @DisplayName("実在しない並び替え属性は、直接でも repository の例外翻訳に包まれても 400 になる")
  void unknownSortPropertyIsBadRequest() {
    var direct = handler.handleSort(unknownSortProperty());
    var wrapped =
        handler.handleSort(
            new InvalidDataAccessApiUsageException("translated", unknownSortProperty()));

    assertThat(direct.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(wrapped.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(wrapped.getBody()).containsEntry("error", "並び替えの指定を確認してください");
  }

  @Test
  @DisplayName("@Query の並びで経路が解決できない例外も、包まれた原因を辿って 400 にする")
  void unknownQueryPathIsBadRequest() {
    var translated =
        new InvalidDataAccessApiUsageException(
            "translated",
            new IllegalArgumentException("wrapped", new UnknownPathException("e.nope")));

    assertThat(handler.handleSort(translated).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  @DisplayName("並び替えに由来しない API 誤用は 500 のまま固定文言で返す")
  void otherApiMisuseStaysInternalError() {
    var response = handler.handleSort(new InvalidDataAccessApiUsageException("bug"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody()).containsEntry("error", "サーバー内部エラーが発生しました");
  }

  @Test
  @DisplayName("DisabledException は 401 かつ固定文言「アカウントが無効化されています」")
  void disabledExceptionReturnsFixedMessage() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new DisabledException("internal detail not for wire"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(response.getBody()).containsEntry("error", "アカウントが無効化されています");
  }

  @Test
  @DisplayName("BadCredentialsException は 401 かつ固定文言「メールアドレスまたはパスワードが正しくありません」")
  void badCredentialsExceptionReturnsFixedMessage() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new BadCredentialsException("internal detail not for wire"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(response.getBody()).containsEntry("error", "メールアドレスまたはパスワードが正しくありません");
  }

  @Test
  @DisplayName("その他の AuthenticationException は 401 かつ汎用固定文言「認証に失敗しました」で内部 message は透過しない")
  void otherAuthenticationExceptionReturnsGenericFixedMessage() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new InsufficientAuthenticationException("internal detail not for wire"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(response.getBody()).containsEntry("error", "認証に失敗しました");
    assertThat(response.getBody()).doesNotContainValue("internal detail not for wire");
  }

  @Test
  @DisplayName("NotFoundException は 404 で、領域が付けた文言をそのまま返す")
  void notFoundReturns404() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new NotFoundException("ロールが見つかりません: 404"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).containsEntry("error", "ロールが見つかりません: 404");
  }

  @Test
  @DisplayName("StaleSessionException は 401 で、内部 message ではなく再ログインを促す固定文言を返す")
  void staleSessionReturns401() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new StaleSessionException("認証セッションの主体が存在しません"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(response.getBody()).containsEntry("error", "セッションが無効です。再度ログインしてください");
    assertThat(response.getBody()).doesNotContainValue("認証セッションの主体が存在しません");
  }

  @Test
  @DisplayName("ServiceUnavailableException は 503")
  void serviceUnavailableReturns503() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new ServiceUnavailableException("しばらくしてから再試行してください"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getBody()).containsEntry("error", "しばらくしてから再試行してください");
  }

  @Test
  @DisplayName("処理枠の満杯は 503 と Retry-After: 1")
  void resourceBusyReturns503WithRetryAfter() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new ResourceBusyException("混み合っています"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
    assertThat(response.getBody()).containsEntry("error", "混み合っています");
  }

  @Test
  @DisplayName("ロックの待ちの打ち切りは 423 と Retry-After: 1")
  void resourceLockedReturns423WithRetryAfter() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new ResourceLockedException("処理中です"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.LOCKED);
    assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
    assertThat(response.getBody()).isEqualTo(Map.of("error", "処理中です"));
  }

  @Test
  @DisplayName("楽観ロックの負けは 412 で、取り直しを案内する")
  void optimisticLockLossReturns412() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(new ObjectOptimisticLockingFailureException(Object.class, "id"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
    assertThat(response.getBody())
        .containsOnlyKeys("error")
        .containsEntry("error", "他の操作と競合しました。最新の状態を取得してやり直してください");
  }

  @Test
  @DisplayName("版の食い違いは 412、版の欠落は 428 で、どちらも文言をそのまま返す")
  void preconditionFailuresReturn412And428() {
    ResponseEntity<Map<String, Object>> failed =
        handler.handle(new PreconditionFailedException("更新されています"));
    ResponseEntity<Map<String, Object>> required =
        handler.handle(new PreconditionRequiredException("版がありません"));

    assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
    assertThat(failed.getBody()).containsOnlyKeys("error").containsEntry("error", "更新されています");
    assertThat(required.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_REQUIRED);
    assertThat(required.getBody()).containsOnlyKeys("error").containsEntry("error", "版がありません");
  }

  @Test
  @DisplayName("一意制約違反（SQLSTATE 23505）だけが 409 になる")
  void uniqueViolationReturns409() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(
            new DataIntegrityViolationException(
                "save failed", new SQLException("duplicate key", "23505")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getBody()).containsEntry("error", "既に登録されている値と重複しています");
  }

  @Test
  @DisplayName("一意制約以外の整合性違反（FK 等）は 409 に化けず 500 のまま、内部 message も漏らさない")
  void otherIntegrityViolationStays500() {
    ResponseEntity<Map<String, Object>> response =
        handler.handle(
            new DataIntegrityViolationException(
                "fk violated", new SQLException("foreign key violation", "23503")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody()).containsEntry("error", "サーバー内部エラーが発生しました");
    assertThat(response.getBody()).doesNotContainValue("foreign key violation");
  }

  /**
   * 「参照先は生きた顧客」の複合外部キーだけは名前で 409 へ写す。解決を通さずに顧客参照を書いた要求が、統合と競合したときに 500
   * でなく「やり直せば届く」と読める応答になることを固定する。
   */
  @Test
  @DisplayName("生きた顧客参照の複合外部キー違反は、やり直しの判る 409 になる")
  void liveCustomerReferenceViolationReturns409() {
    for (DbConstraint constraint :
        List.of(
            DbConstraint.FK_T_ORDERS_CUSTOMER_ALIVE,
            DbConstraint.FK_T_CUSTOMER_MEMBER_LINKS_CUSTOMER_ALIVE)) {
      ResponseEntity<Map<String, Object>> response =
          handler.handle(
              new DataIntegrityViolationException(
                  "insert failed",
                  new ConstraintViolationException(
                      "could not execute statement",
                      new SQLException("foreign key violation", "23503"),
                      constraint.sqlName())));

      assertThat(response.getStatusCode()).as(constraint.name()).isEqualTo(HttpStatus.CONFLICT);
      assertThat(response.getBody()).containsEntry("error", "統合中の顧客です。統合の完了後にやり直してください");
    }
  }

  record Typed(UserType userType) {}

  @Test
  @DisplayName("列挙に無い値は 400 で、details にワイヤ上のフィールド名（snake_case）を載せ、Java の型名は載せない")
  void unreadableBodyExposesWireFieldOnly() {
    HttpMessageNotReadableException ex =
        unreadable("{\"user_type\":\"NOT_A_REAL_TYPE\"}", Typed.class);

    ResponseEntity<Map<String, Object>> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).containsEntry("error", "リクエストの形式が正しくありません");
    assertThat(response.getBody())
        .extracting("details")
        .isEqualTo(Map.of("user_type", "値の形式が正しくありません"));
    assertThat(response.getBody().toString()).doesNotContain("com.kizuna");
  }

  record Counted(Integer count) {}

  @Test
  @DisplayName("数値の範囲外も details にワイヤ上のフィールド名を載せる")
  void numericOverflowExposesWireField() {
    HttpMessageNotReadableException ex = unreadable("{\"count\":2147483648}", Counted.class);

    ResponseEntity<Map<String, Object>> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody())
        .extracting("details")
        .isEqualTo(Map.of("count", "値の形式が正しくありません"));
  }

  @Test
  @DisplayName("構文自体が壊れた JSON は対象フィールドが無いので details を付けない")
  void malformedJsonHasNoDetails() {
    HttpMessageNotReadableException ex = unreadable("{\"email\": ");

    ResponseEntity<Map<String, Object>> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).doesNotContainKey("details");
  }

  @Test
  @DisplayName("必須パラメータ欠落は固定文言 + details で、フレームワークの生 message を透過しない")
  void missingParameterDoesNotLeakRawMessage() {
    MissingServletRequestParameterException ex =
        new MissingServletRequestParameterException("domain", "String");

    ResponseEntity<Map<String, Object>> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).containsEntry("error", "必須パラメータが不足しています");
    assertThat(response.getBody()).extracting("details").isEqualTo(Map.of("domain", "必須です"));
    assertThat(response.getBody().toString()).doesNotContain("java.lang.String");
  }

  @Test
  @DisplayName("検証エラーの details のキーは、要求で送るのと同じ snake_case になる")
  void validationDetailKeysUseWireNames() {
    AdminStaffCreateRequest request = new AdminStaffCreateRequest();
    request.setEmail("staff@kizuna.test");
    request.setPassword("password");
    request.setDisplayName("");

    ResponseEntity<Map<String, Object>> response = handler.handle(invalid(request));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody())
        .extracting("details", MAP)
        .containsKeys("display_name", "role_ids", "store_ids")
        .doesNotContainKeys("displayName", "roleIds", "storeIds");
  }

  @Test
  @DisplayName("入れ子の検証エラーでも、details のキーは要素の添字を保ったまま snake_case になる")
  void nestedValidationDetailKeysUseWireNames() {
    StoreProfileUpdateRequest request = new StoreProfileUpdateRequest();
    request.setSnsLinks(List.of(SnsLink.builder().platform("x").url("").build()));

    ResponseEntity<Map<String, Object>> response = handler.handle(invalid(request));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).extracting("details", MAP).containsKey("sns_links[0].url");
  }

  /**
   * 実際に Bean Validation を走らせて、本番と同じ束縛結果を持つ {@link MethodArgumentNotValidException} を組み立てる。
   *
   * <p>フィールドパスが Bean のプロパティ名（camelCase）で来ることがこの検証の対象そのものなので、束縛結果を手で組まず 実物の検証器に作らせる。
   */
  private MethodArgumentNotValidException invalid(Object request) {
    BeanPropertyBindingResult binding = new BeanPropertyBindingResult(request, "request");
    validator.validate(request, binding);
    try {
      return new MethodArgumentNotValidException(
          new MethodParameter(
              CommonExceptionHandlerTest.class.getDeclaredMethod("requestBody", Object.class), 0),
          binding);
    } catch (NoSuchMethodException e) {
      throw new IllegalStateException(e);
    }
  }

  /** {@link MethodArgumentNotValidException} が要求する {@link MethodParameter} の実体を得るためだけの宣言。 */
  @SuppressWarnings("unused")
  private void requestBody(Object body) {}

  /**
   * 実際に Jackson へ解釈させて、本番と同じ原因例外を持つ {@link HttpMessageNotReadableException} を組み立てる。
   *
   * <p>命名戦略は本番（{@code spring.jackson.property-naming-strategy: SNAKE_CASE}）に揃える — 原因例外の path
   * が返す名前がワイヤ形かどうかが、この検証の対象そのものであるため。
   */
  private HttpMessageNotReadableException unreadable(String json) {
    return unreadable(json, AdminStaffCreateRequest.class);
  }

  private HttpMessageNotReadableException unreadable(String json, Class<?> type) {
    JsonMapper mapper =
        JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
    try {
      mapper.readValue(json, type);
      throw new IllegalStateException("前提: この JSON は解釈に失敗するはず");
    } catch (RuntimeException cause) {
      return new HttpMessageNotReadableException(
          "unreadable", cause, new MockHttpInputMessage(json.getBytes()));
    }
  }
}
