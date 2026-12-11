package com.kizuna.store.api;

import com.kizuna.shared.storescope.StoreScope;
import com.kizuna.shared.storescope.StoreScopeHolder;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import com.kizuna.store.api.dto.AdminStoreCreationResponse;
import com.kizuna.store.api.dto.AdminStoreResponse;
import com.kizuna.store.api.dto.StoreCreateDTO;
import com.kizuna.store.api.dto.StoreUpdateDTO;
import com.kizuna.store.api.dto.StoreVO;
import com.kizuna.store.application.AdminStoreService;
import com.kizuna.store.application.StoreRegistryService;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** グループ級店舗 API。授権店舗一覧と店舗 CRUD を提供する。 */
@RestController
@RequestMapping("/stores")
@RequiredArgsConstructor
public class StoreController {

  private final AdminStoreService adminStoreService;
  private final StoreRegistryService storeRegistryService;
  private final StoreScopeHolder storeScopeHolder;

  // 授権店舗一覧はロールで授権される全員（権限を 1 つ以上持つ者）に開く。店舗切替と各授権フォームの選択肢がここから引くため、
  // 個別の権限では仕切らない。応答は呼出者本人の授権店舗のみ（AdminStoreService.listAuthorizedStores が店舗集合で濾過）。
  @GetMapping("/me")
  @PreAuthorize("@permissionHolder.check(authentication)")
  public ResponseEntity<List<AdminStoreResponse>> listAuthorized() {
    return ResponseEntity.ok(
        adminStoreService.listAuthorizedStores().stream().map(AdminStoreResponse::of).toList());
  }

  // この一覧は副キー id も降順で揃える。補完で付く id は昇順のため、既定の並びに明示している。
  @GetMapping
  @PreAuthorize("hasAuthority('PERM_STORE_MANAGE')")
  public ResponseEntity<Page<StoreVO>> list(
      @RequestParam(required = false) String search,
      @PageableDefault(
              sort = {"createdAt", "id"},
              direction = Sort.Direction.DESC)
          Pageable pageable) {
    return ResponseEntity.ok(storeRegistryService.list(scope(), search, pageable).map(StoreVO::of));
  }

  @GetMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_STORE_MANAGE')")
  public ResponseEntity<StoreVO> getById(@PathVariable String id) {
    return ResponseEntity.ok(StoreVO.of(storeRegistryService.getById(scope(), id)));
  }

  /**
   * 公開ドメイン照会。未認証で呼べ、frontend の middleware が店舗情報を解決するために用いる。
   *
   * @param domain 照会対象の店舗ドメイン
   * @return 該当店舗の {@link StoreVO}、存在しなければ 404
   */
  @GetMapping("/lookup")
  @PermitAll
  public ResponseEntity<StoreVO> getByDomain(@RequestParam String domain) {
    return storeRegistryService
        .getByDomain(domain)
        .map(StoreVO::of)
        .map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @PostMapping
  @PreAuthorize("hasAuthority('PERM_STORE_MANAGE')")
  public ResponseEntity<AdminStoreCreationResponse> create(
      @Valid @RequestBody StoreCreateDTO store, Principal principal) {
    Long id = storeRegistryService.create(JwtClaims.userIdOf(principal), store.command());
    return ResponseEntity.status(HttpStatus.CREATED).body(new AdminStoreCreationResponse(id));
  }

  @PutMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_STORE_MANAGE')")
  public ResponseEntity<Void> update(
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody StoreUpdateDTO store,
      Principal principal) {
    storeRegistryService.update(JwtClaims.userIdOf(principal), scope(), id, version, store.patch());
    return ResponseEntity.noContent().build();
  }

  @DeleteMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_STORE_MANAGE')")
  public ResponseEntity<Void> delete(
      @PathVariable String id, @IfMatchVersion long version, Principal principal) {
    storeRegistryService.delete(JwtClaims.userIdOf(principal), scope(), id, version);
    return ResponseEntity.noContent().build();
  }

  private StoreScope scope() {
    StoreScope scope = storeScopeHolder.current();
    if (scope == null) throw new AccessDeniedException("店舗集合を解決できません");
    return scope;
  }
}
