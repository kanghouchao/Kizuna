package com.kizuna.cast.domain;

import com.kizuna.shared.persistence.StoreScopedRepository;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CastProfileRepository extends StoreScopedRepository<CastProfile> {
  Optional<CastProfile> findByEnrollmentIdAndStoreId(String enrollmentId, Long storeId);

  /**
   * 店舗の公開プロフィールを行ロック付きで読む。項目定義の削除のように、URL が指さないプロフィールを書き換える操作が使う。
   * 公開状態の切り替えは店舗の項目ロックを取らないので、版の照合に任せると並行する切り替えに負ける。ここで待ってから読む。
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from CastProfile p where p.storeId = :storeId order by p.id")
  List<CastProfile> findAllByStoreIdForUpdate(@Param("storeId") Long storeId);

  @Query(
      "select new com.kizuna.cast.domain.CastManagementView(e, p) from CastEnrollment e join CastProfile p on p.enrollmentId = e.id and p.storeId = e.storeId where e.storeId = :storeId and lower(p.name) like lower(:pattern) escape '\\'")
  Page<CastManagementView> search(
      @Param("storeId") Long storeId, @Param("pattern") String pattern, Pageable pageable);

  @Query(
      "select p from CastProfile p join CastEnrollment e on e.id = p.enrollmentId and e.storeId = p.storeId where p.storeId = :storeId and p.publicationStatus = com.kizuna.cast.domain.CastPublicationStatus.PUBLISHED and e.status = com.kizuna.cast.domain.CastEnrollmentStatus.ENROLLED order by p.displayOrder")
  List<CastProfile> findPublished(@Param("storeId") Long storeId);

  @Query(
      "select p from CastProfile p join CastEnrollment e on e.id = p.enrollmentId and e.storeId = p.storeId where p.storeId = :storeId and e.status = com.kizuna.cast.domain.CastEnrollmentStatus.ENROLLED and lower(p.name) like lower(:pattern) escape '\\' order by p.displayOrder, p.enrollmentId")
  List<CastProfile> findCandidates(
      @Param("storeId") Long storeId, @Param("pattern") String pattern, Limit limit);
}
