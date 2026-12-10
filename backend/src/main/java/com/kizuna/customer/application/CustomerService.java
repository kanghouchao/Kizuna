package com.kizuna.customer.application;

import com.kizuna.customer.application.CustomerCommands.NewCustomer;
import com.kizuna.customer.application.CustomerViews.ComparisonRow;
import com.kizuna.customer.application.CustomerViews.CustomerDetail;
import com.kizuna.customer.application.CustomerViews.CustomerSummary;
import com.kizuna.customer.application.CustomerViews.DuplicateGroup;
import com.kizuna.customer.domain.ContactSummary;
import com.kizuna.customer.domain.ContactType;
import com.kizuna.customer.domain.Customer;
import com.kizuna.customer.domain.CustomerCandidateRepository;
import com.kizuna.customer.domain.CustomerContact;
import com.kizuna.customer.domain.CustomerContactRepository;
import com.kizuna.customer.domain.CustomerContactSearch;
import com.kizuna.customer.domain.CustomerListRepository;
import com.kizuna.customer.domain.CustomerMemberLink;
import com.kizuna.customer.domain.CustomerMemberLinkRepository;
import com.kizuna.customer.domain.CustomerMergeRepository;
import com.kizuna.customer.domain.CustomerOrderCountView;
import com.kizuna.customer.domain.CustomerPatch;
import com.kizuna.customer.domain.CustomerRepository;
import com.kizuna.customer.domain.LinkStatus;
import com.kizuna.shared.exception.ConflictException;
import com.kizuna.shared.exception.DbConstraint;
import com.kizuna.shared.exception.IntegrityViolations;
import com.kizuna.shared.exception.NotFoundException;
import com.kizuna.shared.exception.ServiceException;
import com.kizuna.shared.validation.ContactValues;
import com.kizuna.user.application.BusinessAudit;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.query.EscapeCharacter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CustomerService {

  /** LIKE パターンのエスケープ規則。派生クエリが内部で使うものと同一で、手書きの cb.like にも同じ規則を適用する。 */
  private static final EscapeCharacter LIKE_ESCAPE = EscapeCharacter.DEFAULT;

  /** 初回応答に同梱する顧客数の上限。大きいグループは専用のページ一覧で読む。 */
  private static final int MAX_LISTED_GROUP_SIZE = 20;

  /** 見比べる対象は 2 行。3 行以上を一度に畳む形は持たない（ADR 0010）。 */
  private static final int COMPARISON_SIZE = 2;

  private static final String MERGED_CUSTOMER_UNDELETABLE =
      "統合に関与した顧客は削除できません。統合履歴と旧 ID の解決の根拠になります";

  private static final String ORDERED_CUSTOMER_UNDELETABLE = "受注が紐づいている顧客は削除できません。来店の記録が参照しています";

  /**
   * 墓標そのものを名指した書き換えの案内。更新・削除・ポイント調整・紐づけの 4 経路が同じ文面を返すのは、どれも次の一手が同じ
   * （統合先の行を編集する）だからである。統合先へ黙って向け直してよいのは参照の書き込み先だけで、名指した行への書き換えは撥ねる（ADR 0010）。
   */
  private static final String MERGED_CUSTOMER_NOT_EDITABLE = "統合済みの顧客です。統合先の顧客を編集してください";

  private final CustomerRepository customerRepository;
  private final CustomerListRepository customerListRepository;
  private final CustomerCandidateRepository candidateRepository;
  private final CustomerContactService customerContactService;
  private final CustomerContactRepository customerContactRepository;
  private final CustomerMemberLinkRepository customerMemberLinkRepository;
  private final CustomerMergeRepository customerMergeRepository;
  private final BusinessAudit audit;

  /** 検索結果と一致理由を同じ断面から読み、途中の連絡先変更による不一致を避ける。 */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page<CustomerSummary> list(
      Long storeId, String search, String classification, Pageable pageable) {
    Specification<Customer> spec = searchSpec(search, classification);
    Page<CustomerListRepository.Row> page = customerListRepository.findAll(storeId, spec, pageable);
    List<String> ids = page.getContent().stream().map(row -> row.customer().getId()).toList();
    var preferred = customerContactService.preferred(storeId, ids);
    Map<String, List<ContactSummary>> matched =
        ids.isEmpty() || search == null || search.isBlank()
            ? Map.of()
            : customerContactRepository
                .findAll(
                    (root, query, cb) ->
                        cb.and(
                            cb.equal(root.get("storeId"), storeId),
                            root.get("customerId").in(ids),
                            cb.isFalse(root.get("deleted")),
                            CustomerContactSearch.matches(root, cb, search)),
                    Sort.by(CustomerContact::getId))
                .stream()
                .collect(
                    Collectors.groupingBy(
                        CustomerContact::getCustomerId,
                        Collectors.mapping(ContactSummary::from, Collectors.toList())));
    return page.map(
        entry -> {
          Customer customer = entry.customer();
          return new CustomerSummary(
              customer,
              preferred.getOrDefault(customer.getId(), List.of()),
              matched.getOrDefault(customer.getId(), List.of()),
              entry.memberLinked(),
              entry.lastVisitDate(),
              entry.pointBalance());
        });
  }

  /** グループ件数と判断材料を同じ断面から読み、途中の削除・統合による不一致を避ける。 */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page<DuplicateGroup> listDuplicateCandidates(
      Long storeId, String search, ContactType type, Pageable pageable) {
    var page = candidateRepository.groups(storeId, search, type, pageable);
    var matches =
        candidateRepository.members(
            storeId,
            page.getContent().stream()
                .filter(group -> group.total() <= MAX_LISTED_GROUP_SIZE)
                .toList());
    var rows =
        matches.stream()
            .collect(
                Collectors.groupingBy(
                    match -> new GroupKey(match.type(), match.value()),
                    LinkedHashMap::new,
                    Collectors.mapping(
                        CustomerCandidateRepository.Match::customer, Collectors.toList())));
    var customers =
        matches.stream().map(CustomerCandidateRepository.Match::customer).distinct().toList();
    var material =
        fetchComparisonMaterial(storeId, customers.stream().map(Customer::getId).toList());
    var comparisons =
        toComparisonRows(storeId, customers, material).stream()
            .collect(Collectors.toMap(row -> row.customer().getId(), Function.identity()));
    return page.map(
        group ->
            new DuplicateGroup(
                group.type(),
                group.value(),
                group.total(),
                rows.getOrDefault(new GroupKey(group.type(), group.value()), List.of()).stream()
                    .map(customer -> comparisons.get(customer.getId()))
                    .toList()));
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Page<ComparisonRow> duplicateCustomers(
      Long storeId, ContactType type, String value, Pageable pageable) {
    if (value == null || value.isBlank() || value.length() > 320)
      throw new ServiceException("320文字以内の連絡先を指定してください");
    String normalized =
        switch (type) {
          case PHONE -> ContactValues.phone(value, "value");
          case EMAIL -> ContactValues.email(value, "value");
          case LINE -> value.strip();
        };
    var page = candidateRepository.members(storeId, type, normalized, pageable);
    var rows =
        toComparisonRows(
            storeId,
            page.getContent(),
            fetchComparisonMaterial(
                storeId, page.getContent().stream().map(Customer::getId).toList()));
    return new PageImpl<>(rows, pageable, page.getTotalElements());
  }

  private record GroupKey(ContactType type, String value) {}

  /**
   * 顧客一覧から選んだ任意の 2 行を、統合の前に見比べるための読み口。重複候補に出てこない行どうしでも引ける。
   *
   * <p>顧客詳細では代わりにならない。あちらは旧 ID を統合先へ解決する（{@link #get}）ので、選んだ片方が既に墓標なら同じ 1 行が 2 列に並び、同一人物かを答える画面が
   * 見比べる対象を静かに失う。
   *
   * <p>行・紐づけ・受注件数の 3 段は 1 つの断面で読む（{@code REPEATABLE
   * READ}）。取り消せない操作の判断材料が、片方はもう墓標という別の世界の値で並ばないようにする。
   *
   * @param customerIds 見比べる 2 行。並びはそのまま応答の並びになる
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<ComparisonRow> mergeComparison(Long storeId, List<String> customerIds) {
    if (customerIds.size() != COMPARISON_SIZE) {
      throw new ServiceException("見比べる顧客を 2 件指定してください");
    }
    if (customerIds.get(0).equals(customerIds.get(1))) {
      throw new ServiceException("同じ顧客どうしは見比べられません");
    }
    Map<String, Customer> rows =
        customerRepository.findByIdInAndStoreIdAndMergedIntoIdIsNull(customerIds, storeId).stream()
            .collect(Collectors.toMap(Customer::getId, Function.identity()));
    // 墓標・他店舗・不存在はどれもここに落ちる。区別して案内すると、他店舗の顧客の存在が漏れる
    if (rows.size() != COMPARISON_SIZE) {
      throw new NotFoundException("顧客が見つかりません");
    }
    // 並びは要求のまま返す。左右が入れ替わると、画面で選んだ「残す行」が別人を指しうる
    return toComparisonRows(
        storeId,
        customerIds.stream().map(rows::get).toList(),
        fetchComparisonMaterial(storeId, customerIds));
  }

  private List<ComparisonRow> toComparisonRows(
      Long storeId, List<Customer> customers, ComparisonMaterial material) {
    var preferred =
        customerContactService.preferred(storeId, customers.stream().map(Customer::getId).toList());
    return customers.stream()
        .map(
            customer ->
                new ComparisonRow(
                    customer,
                    preferred.getOrDefault(customer.getId(), List.of()),
                    material.linked(customer.getId()),
                    material.orderCount(customer.getId())))
        .toList();
  }

  /**
   * 見比べる材料（会員紐づけの有無・受注件数）を引く。どちらも顧客行が持たない事実で、候補ぜんたい・見比べる 2 行の どちらでも渡された ID をまとめて 1
   * 回ずつ引く（行ごとの追加問い合わせを作らない）。
   */
  private ComparisonMaterial fetchComparisonMaterial(Long storeId, List<String> customerIds) {
    if (customerIds.isEmpty()) {
      return new ComparisonMaterial(Set.of(), Map.of());
    }
    return new ComparisonMaterial(
        customerMemberLinkRepository
            .findByStoreIdAndCustomerIdInAndStatus(storeId, customerIds, LinkStatus.ACTIVE)
            .stream()
            .map(CustomerMemberLink::getCustomerId)
            .collect(Collectors.toSet()),
        customerMergeRepository.countOrdersByCustomerId(storeId, customerIds).stream()
            .collect(
                Collectors.toMap(
                    CustomerOrderCountView::getCustomerId, CustomerOrderCountView::getOrderCount)));
  }

  /** 受注を 1 件も持たない顧客は受注件数の結果に現れないため、既定は 0 件。 */
  private record ComparisonMaterial(Set<String> linkedIds, Map<String, Long> orderCounts) {

    boolean linked(String customerId) {
      return linkedIds.contains(customerId);
    }

    long orderCount(String customerId) {
      return orderCounts.getOrDefault(customerId, 0L);
    }
  }

  /** 名前と全有効連絡先を検索する。省略された条件は SQL へ渡さず、可変の述語として組み立てる。 */
  private static Specification<Customer> searchSpec(String search, String classification) {
    return (root, query, cb) -> {
      List<Predicate> predicates = new ArrayList<>();
      // 墓標は台帳に並ばない。「統合済みも表示」の切替は設けない — 墓標の存在を知る必要があるのは
      // 旧 ID の解決と統合履歴の閲覧だけである（ADR 0010）。
      predicates.add(cb.isNull(root.get("mergedIntoId")));
      if (search != null) {
        char escape = LIKE_ESCAPE.getEscapeCharacter();
        String pattern = "%" + LIKE_ESCAPE.escape(search.toLowerCase(Locale.ROOT)) + "%";
        var contactQuery = query.subquery(String.class);
        var contact = contactQuery.from(CustomerContact.class);
        contactQuery
            .select(contact.get("customerId"))
            .where(
                cb.equal(contact.get("customerId"), root.get("id")),
                cb.equal(contact.get("storeId"), root.get("storeId")),
                cb.isFalse(contact.get("deleted")),
                CustomerContactSearch.matches(contact, cb, search));
        predicates.add(
            cb.or(cb.like(cb.lower(root.get("name")), pattern, escape), cb.exists(contactQuery)));
      }
      if (classification != null) {
        predicates.add(cb.equal(root.get("classification"), classification));
      }
      return cb.and(predicates.toArray(new Predicate[0]));
    };
  }

  /**
   * 顧客詳細。旧 ID を渡されたら統合先の行を返し、統合済みであることと元の ID を応答に載せる。
   *
   * <p>3xx リダイレクトは採らない — HTTP クライアントが透過的に追随するため、画面が統合の発生そのものを知れなくなる。
   */
  @Transactional(readOnly = true)
  public CustomerDetail get(Long storeId, String id) {
    Customer customer =
        customerRepository
            .findResolvingMerge(storeId, id)
            .orElseThrow(() -> new NotFoundException("顧客が見つかりません"));
    return new CustomerDetail(
        customer,
        customerContactService
            .preferred(storeId, List.of(customer.getId()))
            .getOrDefault(customer.getId(), List.of()),
        activeMemberCodeOf(storeId, customer.getId()),
        id.equals(customer.getId()) ? null : id);
  }

  @Transactional
  public CustomerDetail create(Long storeId, NewCustomer command, long actorId) {
    Customer customer =
        Customer.builder()
            .name(command.name())
            .address(command.address())
            .buildingName(command.buildingName())
            .landmark(command.landmark())
            .classification(command.classification())
            .hasPet(command.hasPet())
            .usageAreas(command.usageAreas())
            .ngType(command.ngType())
            .ngContent(command.ngContent())
            .build();
    customer.setStoreId(storeId);
    customerRepository.saveAndFlush(customer);
    for (var contact : command.contacts())
      customerContactService.create(storeId, customer.getId(), contact, actorId);
    audit.record(
        actorId,
        customer.getStoreId(),
        "CUSTOMER_CREATED",
        "CUSTOMER",
        customer.getId(),
        null,
        null,
        Map.of(),
        CustomerAuditSnapshot.of(customer).after(null));
    return new CustomerDetail(customer, List.of(), null, null);
  }

  /** 版の照合は統合済みの判定より先に行う。統合は墓標の版を進めるので、統合前に読んだ画面の書き込みは 412 で止まる。 */
  @Transactional
  public CustomerDetail update(
      Long storeId, String id, long version, CustomerPatch patch, long actorId) {
    Customer customer =
        customerRepository
            .findByIdAndStoreId(id, storeId)
            .orElseThrow(() -> new NotFoundException("顧客が見つかりません"));
    customer.requireVersion(version);
    if (customerRepository.isMerged(storeId, id)) {
      throw new ConflictException(MERGED_CUSTOMER_NOT_EDITABLE);
    }

    var before = CustomerAuditSnapshot.of(customer);
    customer.apply(patch);
    customerRepository.save(customer);
    customerRepository.flush();
    var after = CustomerAuditSnapshot.of(customer).after(before);
    if (after.containsKey("redacted_fields_changed"))
      audit.record(
          actorId,
          customer.getStoreId(),
          "CUSTOMER_UPDATED",
          "CUSTOMER",
          customer.getId(),
          null,
          null,
          before.values(),
          after);

    return new CustomerDetail(
        customer,
        customerContactService.preferred(storeId, List.of(id)).getOrDefault(id, List.of()),
        activeMemberCodeOf(storeId, id),
        null);
  }

  /**
   * 顧客を削除する。統合に関与した行は存続行・被統合行のいずれも削除できない — 統合履歴が誤統合の唯一の修復根拠であり、旧 ID の解決も
   * 墓標が残っていて初めて届くため、誤削除で消えるほうが重い（ADR 0010）。
   */
  @Transactional
  public void delete(Long storeId, String id, long version, long actorId) {
    var customer =
        customerRepository
            .findByIdAndStoreIdForUpdate(id, storeId)
            .orElseThrow(() -> new NotFoundException("顧客が見つかりません"));
    customer.requireVersion(version);
    // 墓標も「統合に関与した行」なので下の判定でも撥ねられるが、次の一手が違う — 墓標を消したい人が
    // 求めているのは統合先の編集である。先に判定して案内を分ける。
    if (customerRepository.isMerged(storeId, id)) {
      throw new ConflictException(MERGED_CUSTOMER_NOT_EDITABLE);
    }
    if (customerContactRepository.existsReferencing(storeId, id)) {
      throw new ConflictException("連絡先の履歴がある顧客は削除できません");
    }
    if (customerMergeRepository.existsInvolving(storeId, id)) {
      throw new ConflictException(MERGED_CUSTOMER_UNDELETABLE);
    }
    var before = CustomerAuditSnapshot.of(customer);
    try {
      customerRepository.delete(customer);
      // DELETE を今この場へ流す。トランザクション境界の commit まで遅れると、外部キー違反が
      // この catch を素通りして全域ハンドラの兜底（500）へ落ちる。
      customerRepository.flush();
    } catch (DataIntegrityViolationException ex) {
      // 統合の側は事前判定と削除の間に統合が確定した競合の最終防波堤。統合に関与した行は履歴の 2 本と、
      // 存続行なら墓標からの自己参照にも指されており、どれが先に違反として現れるかは DB の検査順に依るので
      // 3 本とも同じ案内へ写す。受注の側は事前判定を持たない — 数えること自体は HQL の中で order を
      // 名指せば可能だが、判定と DELETE の間に受注が生まれれば覆るため、この写像が唯一の分類になる。
      // 写像を持たない整合性違反は実装欠陥として大きく失敗させる。
      Supplier<RuntimeException> undeletable =
          () -> new ConflictException(MERGED_CUSTOMER_UNDELETABLE);
      throw IntegrityViolations.translate(
          ex,
          Map.of(
              DbConstraint.FK_T_CUSTOMER_CONTACTS_CUSTOMER,
                  () -> new ConflictException("連絡先の履歴がある顧客は削除できません"),
              DbConstraint.FK_T_CUSTOMER_CONTACTS_ORIGIN,
                  () -> new ConflictException("連絡先の履歴がある顧客は削除できません"),
              DbConstraint.FK_T_CUSTOMER_CONTACT_HISTORY_ORIGIN,
                  () -> new ConflictException("連絡先の履歴がある顧客は削除できません"),
              DbConstraint.FK_T_CUSTOMER_MERGES_SURVIVING, undeletable,
              DbConstraint.FK_T_CUSTOMER_MERGES_MERGED, undeletable,
              DbConstraint.FK_T_CUSTOMERS_MERGED_INTO, undeletable,
              DbConstraint.FK_T_ORDERS_CUSTOMER_ALIVE,
                  () -> new ConflictException(ORDERED_CUSTOMER_UNDELETABLE)));
    }
    audit.record(
        actorId,
        customer.getStoreId(),
        "CUSTOMER_DELETED",
        "CUSTOMER",
        customer.getId(),
        null,
        null,
        before.values(),
        Map.of("exists", "false"));
  }

  private String activeMemberCodeOf(Long storeId, String customerId) {
    return customerMemberLinkRepository
        .findByStoreIdAndCustomerIdAndStatus(storeId, customerId, LinkStatus.ACTIVE)
        .map(CustomerMemberLink::getMemberCode)
        .orElse(null);
  }
}
