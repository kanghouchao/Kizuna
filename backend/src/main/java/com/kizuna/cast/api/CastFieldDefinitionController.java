package com.kizuna.cast.api;

import com.kizuna.cast.api.dto.CastFieldDefinitionCreateRequest;
import com.kizuna.cast.api.dto.CastFieldDefinitionMapper;
import com.kizuna.cast.api.dto.CastFieldDefinitionResponse;
import com.kizuna.cast.api.dto.CastFieldDefinitionUpdateRequest;
import com.kizuna.cast.application.CastFieldDefinitionService;
import com.kizuna.shared.storescope.CurrentStore;
import com.kizuna.shared.web.IfMatchVersion;
import com.kizuna.shared.web.JwtClaims;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/casts/fields")
@RequiredArgsConstructor
public class CastFieldDefinitionController {

  private final CastFieldDefinitionService service;
  private final CastFieldDefinitionMapper mapper;

  // 一覧(読み取り)は値入力担当（CAST_MANAGE 保持者）がキャスト編集フォームで活きた定義を描画するために必要なので
  // 閲覧能力（CAST_FIELD_DEF_VIEW）で許可する。定義そのものの作成・更新・削除は構造変更のため
  // 管理能力（CAST_FIELD_DEF_MANAGE — 既定束では店長のみ）限定を維持する。
  @GetMapping
  @PreAuthorize("hasAuthority('PERM_CAST_FIELD_DEF_VIEW')")
  public ResponseEntity<List<CastFieldDefinitionResponse>> list(@CurrentStore Long storeId) {
    return ResponseEntity.ok(service.list(storeId).stream().map(mapper::toResponse).toList());
  }

  @PostMapping
  @PreAuthorize("hasAuthority('PERM_CAST_FIELD_DEF_MANAGE')")
  public ResponseEntity<CastFieldDefinitionResponse> create(
      @CurrentStore Long storeId,
      @Valid @RequestBody CastFieldDefinitionCreateRequest request,
      Principal principal) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            mapper.toResponse(
                service.create(storeId, mapper.toCommand(request), JwtClaims.userIdOf(principal))));
  }

  @PutMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_CAST_FIELD_DEF_MANAGE')")
  public ResponseEntity<CastFieldDefinitionResponse> update(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      @Valid @RequestBody CastFieldDefinitionUpdateRequest request,
      Principal principal) {
    return ResponseEntity.ok(
        mapper.toResponse(
            service.update(
                storeId, id, version, mapper.toPatch(request), JwtClaims.userIdOf(principal))));
  }

  @DeleteMapping("/{id}")
  @PreAuthorize("hasAuthority('PERM_CAST_FIELD_DEF_MANAGE')")
  public ResponseEntity<Void> delete(
      @CurrentStore Long storeId,
      @PathVariable String id,
      @IfMatchVersion long version,
      Principal principal) {
    service.delete(storeId, id, version, JwtClaims.userIdOf(principal));
    return ResponseEntity.noContent().build();
  }
}
