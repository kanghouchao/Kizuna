package com.kizuna.advertising.application;

import com.kizuna.advertising.application.AdvertisingViews.ChangeDetail;
import com.kizuna.advertising.application.AdvertisingViews.CopyResult;
import com.kizuna.advertising.application.AdvertisingViews.CostView;
import com.kizuna.advertising.domain.AdvertisingCategory;
import com.kizuna.advertising.domain.AdvertisingChange;
import com.kizuna.advertising.domain.AdvertisingChangeRepository;
import com.kizuna.advertising.domain.AdvertisingCommand;
import com.kizuna.advertising.domain.AdvertisingCost;
import com.kizuna.advertising.domain.AdvertisingMedium;
import com.kizuna.advertising.infrastructure.AdvertisingRecords;
import com.kizuna.medium.lookup.MediumLookup;
import com.kizuna.medium.lookup.MediumReference;
import com.kizuna.receipt.once.Committed;
import com.kizuna.receipt.once.OperationReceipts;
import com.kizuna.receipt.once.Receipt;
import com.kizuna.receipt.once.ReceiptKey;
import com.kizuna.shared.config.AppProperties;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.PreconditionFailedException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.exception.ServiceUnavailableException;
import com.kizuna.user.application.BusinessAudit;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class AdvertisingService {
  private final AdvertisingRecords records;
  private final MediumLookup mediumLookup;
  private final AdvertisingChangeRepository changes;
  private final OperationReceipts receipts;
  private final BusinessAudit audit;
  private final ObjectMapper json;
  private final Clock clock;
  private final AppProperties properties;

  @Transactional(
      readOnly = true,
      isolation = Isolation.REPEATABLE_READ,
      timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public Page<CostView> list(Long storeId, String month, Pageable pageable) {
    var page = records.list(storeId, AdvertisingInput.month(month), pageable);
    var names = media(storeId, page.getContent());
    return page.map(c -> CostView.of(c, MediumLookup.referenced(names, c.getMediumId()).name()));
  }

  @Transactional(readOnly = true)
  public CostView get(Long storeId, String id) {
    return response(storeId, records.cost(storeId, id));
  }

  @Transactional(
      readOnly = true,
      isolation = Isolation.REPEATABLE_READ,
      timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public MonthTotals month(Long storeId, String month) {
    return summary(storeId, AdvertisingInput.month(month));
  }

  private MonthTotals summary(Long storeId, String month) {
    long sales = 0, recruitment = 0, count = 0;
    for (var row : records.totals(storeId, month)) {
      long amount = (Long) row[1];
      if (row[0] == AdvertisingCategory.SALES) sales = amount;
      else recruitment = amount;
      count = Math.addExact(count, (Long) row[2]);
    }
    if (sales < 0 || recruitment < 0 || sales > 9_007_199_254_740_991L - recruitment)
      throw tooLarge();
    return new MonthTotals(
        storeId,
        month,
        revision(storeId, month),
        count,
        sales,
        recruitment,
        sales + recruitment,
        OffsetDateTime.now(clock));
  }

  private long revision(Long storeId, String month) {
    return records.month(storeId, month).map(m -> m.getRevision()).orElse(0L);
  }

  @Transactional(timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public CostView create(Long storeId, AdvertisingCommand.Create command, long actorId) {
    var month = AdvertisingInput.month(command.month());
    var values = command.values();
    return receipts.once(
        key(storeId, actorId, command.requestId()),
        command.fingerprint(),
        () -> {
          var selected = mediumLookup.findAll(storeId, Set.of(values.mediumId()));
          MediumLookup.selectable(selected.get(values.mediumId()), null);
          records.lockMonth(storeId, month);
          var cost = AdvertisingCost.builder().month(month).values(values).build();
          cost.setStoreId(storeId);
          records.persist(cost);
          records.advance(storeId, month);
          MediumLookup.flush(records::flush, DbConstraint.FK_T_ADVERTISING_COSTS_MEDIUM);
          var after =
              CostView.of(cost, MediumLookup.referenced(selected, cost.getMediumId()).name());
          change(storeId, actorId, month, "CREATED", null, after, null, null);
          return committed("CREATED", cost);
        },
        receipt -> recorded(storeId, receipt));
  }

  @Transactional(timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public CostView replace(Long storeId, AdvertisingCommand.Replace command, long actorId) {
    var values = command.values();
    return receipts.once(
        key(storeId, actorId, command.requestId()),
        command.fingerprint(),
        () -> {
          var cost = locked(storeId, command.id());
          cost.requireVersion(command.version());
          var current = cost.getMediumId();
          var selected =
              mediumLookup.findAll(
                  storeId, Stream.of(current, values.mediumId()).collect(Collectors.toSet()));
          MediumLookup.selectable(selected.get(values.mediumId()), current);
          var before = CostView.of(cost, MediumLookup.referenced(selected, current).name());
          cost.replace(values);
          records.advance(storeId, cost.getMonth());
          MediumLookup.flush(records::flush, DbConstraint.FK_T_ADVERTISING_COSTS_MEDIUM);
          var after =
              CostView.of(cost, MediumLookup.referenced(selected, cost.getMediumId()).name());
          change(
              storeId, actorId, cost.getMonth(), "UPDATED", before, after, command.reason(), null);
          return committed("UPDATED", cost);
        },
        receipt -> recorded(storeId, receipt));
  }

  /** 作成と置換の要求キーの一意制約に敗れた要求を、成立済みの受領から解決する。 */
  @Transactional(readOnly = true)
  public CostView replayCost(Long storeId, AdvertisingCommand command, long actorId) {
    return receipts.replayOnly(
        key(storeId, actorId, command.requestId()),
        command.fingerprint(),
        receipt -> recorded(storeId, receipt));
  }

  @Transactional(timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public void delete(Long storeId, AdvertisingCommand.Delete command, long actorId) {
    receipts.once(
        key(storeId, actorId, command.requestId()),
        command.fingerprint(),
        () -> {
          var cost = locked(storeId, command.id());
          cost.requireVersion(command.version());
          var before = response(storeId, cost);
          cost.delete();
          records.advance(storeId, cost.getMonth());
          records.flush();
          change(
              storeId, actorId, cost.getMonth(), "DELETED", before, null, command.reason(), null);
          return committed("DELETED", cost);
        },
        receipt -> null);
  }

  @Transactional(readOnly = true)
  public void replayDelete(Long storeId, AdvertisingCommand.Delete command, long actorId) {
    receipts.replayOnly(
        key(storeId, actorId, command.requestId()), command.fingerprint(), receipt -> null);
  }

  private AdvertisingCost locked(Long storeId, String id) {
    var cost = records.cost(storeId, id);
    records.lockMonth(storeId, cost.getMonth());
    return records.refresh(cost);
  }

  @Transactional(timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public CopyResult copy(Long storeId, AdvertisingCommand.Copy command, long actorId) {
    String target = command.targetMonth();
    String source = source(target);
    return receipts.once(
        key(storeId, actorId, command.requestId()),
        command.fingerprint(),
        () -> {
          records.lockMonth(storeId, source);
          records.lockMonth(storeId, target);
          // 要求の URL が指す対象月の版（If-Match）を先に照合する。前月は前提の版なので食い違いは 409。
          if (revision(storeId, target) != command.targetVersion())
            throw new PreconditionFailedException("対象月の広告費が他の操作で更新されています。最新の状態を取得してやり直してください");
          if (revision(storeId, source) != command.sourceVersion())
            throw new ConflictException(
                "前月の広告費が更新されています。コピー内容を確認し直してください", Map.of("source_version", "前月の広告費を確認し直してください"));
          if (records.count(storeId, target) > 0)
            throw new ConflictException("対象月に広告費があります。空の月にだけコピーできます");
          var originals = bounded(storeId, source);
          if (originals.isEmpty()) throw new ConflictException("前月にコピーできる広告費がありません");
          var names = media(storeId, originals);
          var targetMonth = records.advance(storeId, target);
          for (var original : originals) {
            var cost =
                AdvertisingCost.builder().month(target).values(original.values().copied()).build();
            cost.setStoreId(storeId);
            records.persist(cost);
            records.flush();
            change(
                storeId,
                actorId,
                target,
                "COPIED",
                null,
                CostView.of(cost, MediumLookup.referenced(names, cost.getMediumId()).name()),
                command.reason(),
                original.getId());
          }
          return new Committed(
              "ADVERTISING_COST_COPIED",
              target,
              Map.of(
                  "copy_id",
                  UUID.randomUUID().toString(),
                  "copied_count",
                  originals.size(),
                  "source_version",
                  command.sourceVersion(),
                  "target_version",
                  targetMonth.getRevision(),
                  "created_at",
                  OffsetDateTime.now(clock).toString()));
        },
        receipt -> copied(storeId, receipt));
  }

  @Transactional(readOnly = true)
  public CopyResult replayCopy(Long storeId, AdvertisingCommand.Copy command, long actorId) {
    source(command.targetMonth());
    return receipts.replayOnly(
        key(storeId, actorId, command.requestId()),
        command.fingerprint(),
        receipt -> copied(storeId, receipt));
  }

  private static String source(String target) {
    AdvertisingInput.month(target);
    var parsed = YearMonth.parse(target);
    if (parsed.equals(YearMonth.of(1, 1))) throw new ServiceException("この月には前月がありません");
    return parsed.minusMonths(1).toString();
  }

  // コピーの ID・件数・成立時の各月の版は行や履歴に残らないので、受領の事実だけから組む。
  private static CopyResult copied(Long storeId, Receipt receipt) {
    return new CopyResult(
        receipt.textFact("copy_id"),
        storeId,
        source(receipt.targetId()),
        receipt.targetId(),
        Math.toIntExact(receipt.longFact("copied_count")),
        receipt.longFact("source_version"),
        receipt.longFact("target_version"),
        OffsetDateTime.parse(receipt.textFact("created_at")));
  }

  @Transactional(readOnly = true)
  public Page<AdvertisingChange> changes(Long storeId, String month, Pageable pageable) {
    return changes.findByStoreIdAndMonth(storeId, AdvertisingInput.month(month), pageable);
  }

  @Transactional(readOnly = true)
  public ChangeDetail changeDetail(Long storeId, String month, String id) {
    var c = records.change(storeId, AdvertisingInput.month(month), id);
    return new ChangeDetail(
        c,
        json.readValue(c.getBeforeValue(), CostView.class),
        json.readValue(c.getAfterValue(), CostView.class));
  }

  /** 出力時点の対象月の総計と、有効な広告費の全件。媒体名は現在名。 */
  public record ExportSnapshot(MonthTotals summary, List<ExportedCost> costs) {}

  public record MonthTotals(
      Long storeId,
      String month,
      long version,
      long entryCount,
      long salesAmount,
      long recruitmentAmount,
      long recordedTotalAmount,
      OffsetDateTime generatedAt) {}

  public record ExportedCost(
      String id,
      long version,
      AdvertisingCategory category,
      AdvertisingMedium medium,
      String agencyName,
      String planName,
      Integer inquiryCount,
      int amount) {
    static ExportedCost of(AdvertisingCost c, String mediumName) {
      return new ExportedCost(
          c.getId(),
          c.getVersion(),
          c.getCategory(),
          new AdvertisingMedium(c.getMediumId(), mediumName),
          c.getAgencyName(),
          c.getPlanName(),
          c.getInquiryCount(),
          c.getAmount());
    }
  }

  @Transactional(
      readOnly = true,
      isolation = Isolation.REPEATABLE_READ,
      timeoutString = "#{@appProperties.advertisingCost.readTimeoutSeconds}")
  public ExportSnapshot snapshot(Long storeId, String month) {
    AdvertisingInput.month(month);
    var rows = bounded(storeId, month);
    var names = media(storeId, rows);
    var costs =
        rows.stream()
            .map(c -> ExportedCost.of(c, MediumLookup.referenced(names, c.getMediumId()).name()))
            .toList();
    return new ExportSnapshot(summary(storeId, month), costs);
  }

  private CostView response(Long storeId, AdvertisingCost cost) {
    var names = media(storeId, List.of(cost));
    return CostView.of(cost, MediumLookup.referenced(names, cost.getMediumId()).name());
  }

  private Map<String, MediumReference> media(Long storeId, Collection<AdvertisingCost> costs) {
    return mediumLookup.findAll(
        storeId, costs.stream().map(AdvertisingCost::getMediumId).collect(Collectors.toSet()));
  }

  private List<AdvertisingCost> bounded(Long storeId, String month) {
    int max = properties.getAdvertisingCost().getMaxOrders();
    if (max < 1 || max > 100_000) throw tooLarge();
    var rows = records.all(storeId, month, max);
    if (rows.size() > max) throw tooLarge();
    return rows;
  }

  private ServiceUnavailableException tooLarge() {
    return new ServiceUnavailableException("広告費が処理可能な上限を超えています。対象を確認してください");
  }

  private ReceiptKey key(Long storeId, long actorId, UUID requestId) {
    return new ReceiptKey(storeId, actorId, requestId.toString());
  }

  private static Committed committed(String action, AdvertisingCost cost) {
    return new Committed(
        "ADVERTISING_COST_" + action, cost.getId(), Map.of("committed_version", cost.getVersion()));
  }

  // 受領を持つ広告費は論理削除で終わるので、行が無いのは不変条件の破れであって業務拒否ではない。
  private CostView recorded(Long storeId, Receipt receipt) {
    var cost =
        records
            .recorded(storeId, receipt.targetId())
            .orElseThrow(() -> new IllegalStateException("受領の対象の広告費が見つかりません"));
    return response(storeId, cost);
  }

  private void change(
      Long storeId,
      long actorId,
      String month,
      String action,
      CostView before,
      CostView after,
      String reason,
      String source) {
    String id = after == null ? before.id() : after.id();
    var c =
        AdvertisingChange.builder()
            .month(month)
            .costId(id)
            .actorId(actorId)
            .action(action)
            .reason(reason)
            .sourceCostId(source)
            .versionBefore(before == null ? null : before.version())
            .versionAfter(after == null ? null : after.version())
            .beforeValue(json.writeValueAsString(before))
            .afterValue(json.writeValueAsString(after))
            .build();
    c.setStoreId(storeId);
    records.persist(c);
    records.flush();
    audit.record(
        actorId,
        storeId,
        "ADVERTISING_COST_" + action,
        "ADVERTISING_COST",
        id,
        "ADVERTISING_CHANGE",
        c.getId(),
        auditValues(before),
        auditValues(after));
  }

  private Map<String, String> auditValues(CostView c) {
    return c == null
        ? Map.of()
        : Map.of(
            "month",
            c.month(),
            "version",
            Long.toString(c.version()),
            "category",
            c.category().name(),
            "amount",
            Integer.toString(c.amount()));
  }
}
